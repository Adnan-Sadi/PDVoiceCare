package com.example.final_project.motion

import com.example.final_project.data.model.TremorAnalysis
import com.example.final_project.data.model.TremorWindow
import org.jtransforms.fft.DoubleFFT_1D
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln1p
import kotlin.math.sin

// Values are copied from TYPE_ACCELEROMETER unchanged, in m/s² and the sensor's monotonic clock.
data class AccelerationSample(
    val timestampNs: Long,
    val x: Double,
    val y: Double,
    val z: Double,
    // Explicit pauses split recordings even when the pause lasts less than the gap threshold.
    val segment: Int = 0
)

data class AccelerationRecording(
    val startedNs: Long,
    val endedNs: Long,
    val samples: List<AccelerationSample>,
    val failure: String? = null
)

// Pure signal processing, independent of Android, storage, and the model runtime.
class TremorProcessor(private val settings: TremorSettings) {
    private val fft = DoubleFFT_1D(TremorSettings.frameSamples.toLong())

    fun analyze(
        recording: AccelerationRecording,
        checkCancelled: () -> Unit = {},
        predict: (FloatArray) -> Double
    ): TremorAnalysis {
        val elapsedMs = ((recording.endedNs - recording.startedNs) / 1_000_000L).coerceAtLeast(0)
        recording.failure?.let {
            return TremorAnalysis("unavailable", elapsedMs, reason = it)
        }
        val windows = mutableListOf<TremorWindow>()
        for (segment in segments(recording.samples, recording.startedNs, recording.endedNs)) {
            checkCancelled()
            val resampled = resample(segment, recording.startedNs, checkCancelled)
            val axes = resampled.second
            if (axes[0].size < 2 * TremorSettings.trimSamples + TremorSettings.windowSamples) continue

            // Filter each entire continuous recording once, before trimming or dividing into windows.
            val filtered = Array(3) { axis ->
                centeredFir(axes[axis], settings.highPass, checkCancelled)
            }
            val usableEnd = axes[0].size - TremorSettings.trimSamples
            var start = TremorSettings.trimSamples
            while (start + TremorSettings.windowSamples <= usableEnd) {
                checkCancelled()
                val startMs = (resampled.first - recording.startedNs) / 1_000_000L + start * 10L
                val endMs = startMs + 5_000L
                // The interval is half-open and must stay within this session's elapsed timeline.
                if (endMs <= elapsedMs) {
                    val score = predict(features(filtered, start))
                    windows += TremorWindow(startMs, endMs, score)
                }
                start += TremorSettings.windowSamples
            }
        }
        return if (windows.isEmpty()) {
            TremorAnalysis("insufficient_data", elapsedMs,
                reason = "No complete five-second window remains after excluding recording edges and gaps.")
        } else {
            TremorAnalysis("complete", elapsedMs, windows)
        }
    }

    // Ignore duplicates/backward events, and break continuity at invalid samples, pauses or >100 ms gaps.
    internal fun segments(
        samples: List<AccelerationSample>,
        startedNs: Long,
        endedNs: Long
    ): List<List<AccelerationSample>> {
        val result = mutableListOf<List<AccelerationSample>>()
        var current = mutableListOf<AccelerationSample>()
        var lastTimestamp = Long.MIN_VALUE
        fun finish() {
            if (current.size >= 2) result += current
            current = mutableListOf()
        }
        for (sample in samples) {
            if (sample.timestampNs < startedNs || sample.timestampNs > endedNs) continue
            if (sample.timestampNs <= lastTimestamp) {
                finish()
                continue
            }
            lastTimestamp = sample.timestampNs
            if (!sample.x.isFinite() || !sample.y.isFinite() || !sample.z.isFinite()) {
                finish()
                continue
            }
            current.lastOrNull()?.let { previous ->
                if (sample.segment != previous.segment ||
                    sample.timestampNs - previous.timestampNs > TremorSettings.gapNs) finish()
            }
            current += sample
        }
        finish()
        return result
    }

    private fun resample(
        samples: List<AccelerationSample>,
        sessionStartedNs: Long,
        checkCancelled: () -> Unit
    ): Pair<Long, Array<DoubleArray>> {
        val firstNs = samples.first().timestampNs
        val lastNs = samples.last().timestampNs
        val period = TremorSettings.samplePeriodNs
        // Align every segment to the same exact session-relative 100 Hz grid, without joining gaps.
        val firstGridNs = sessionStartedNs + ((firstNs - sessionStartedNs + period - 1) / period) * period
        val count = ((lastNs - firstGridNs) / period + 1).toInt().coerceAtLeast(0)
        val targetTimes = DoubleArray(count) { (firstGridNs - firstNs + it * period).toDouble() }
        val times = DoubleArray(samples.size) { (samples[it].timestampNs - firstNs).toDouble() }
        val axes = arrayOf(
            DoubleArray(samples.size) { samples[it].x },
            DoubleArray(samples.size) { samples[it].y },
            DoubleArray(samples.size) { samples[it].z }
        )
        val intervals = LongArray(samples.size - 1) {
            samples[it + 1].timestampNs - samples[it].timestampNs
        }.sortedArray()
        val nativePeriod = if (intervals.size % 2 == 0) {
            (intervals[intervals.size / 2 - 1].toDouble() + intervals[intervals.size / 2]) / 2.0
        } else intervals[intervals.size / 2].toDouble()

        if (nativePeriod >= period) {
            return firstGridNs to interpolate(times, axes, targetTimes)
        }

        // First regularize timestamp jitter at the measured native rate, then low-pass BEFORE decimation.
        val nativeCount = floor(times.last() / nativePeriod).toInt() + 1
        val nativeTimes = DoubleArray(nativeCount) { it * nativePeriod }
        val regular = interpolate(times, axes, nativeTimes)
        val lowPass = antiAliasCoefficients(1_000_000_000.0 / nativePeriod)
        val bandLimited = Array(3) { centeredFir(regular[it], lowPass, checkCancelled) }
        return firstGridNs to interpolate(nativeTimes, bandLimited, targetTimes)
    }

    private fun interpolate(
        times: DoubleArray,
        axes: Array<DoubleArray>,
        targets: DoubleArray
    ): Array<DoubleArray> {
        val output = Array(3) { DoubleArray(targets.size) }
        var left = 0
        for (i in targets.indices) {
            while (left + 1 < times.lastIndex && times[left + 1] < targets[i]) left++
            val right = (left + 1).coerceAtMost(times.lastIndex)
            val weight = if (right == left) 0.0
                else ((targets[i] - times[left]) / (times[right] - times[left])).coerceIn(0.0, 1.0)
            for (axis in 0..2) {
                output[axis][i] = axes[axis][left] + weight * (axes[axis][right] - axes[axis][left])
            }
        }
        return output
    }

    // Blackman-windowed low-pass: 45 Hz cutoff with a ~10 Hz transition around the 50 Hz Nyquist limit.
    // Its half-support is ~0.3 s; together with the exported FIR it is inside the five-second edge trim.
    private fun antiAliasCoefficients(rate: Double): DoubleArray {
        val taps = ceil(6.0 * rate / 10.0).toInt().coerceAtLeast(3).let { if (it % 2 == 0) it + 1 else it }
        val middle = taps / 2
        val cutoff = 45.0 / rate
        val coefficients = DoubleArray(taps) { index ->
            val offset = index - middle
            val sinc = if (offset == 0) 2.0 * cutoff else sin(2.0 * PI * cutoff * offset) / (PI * offset)
            val window = 0.42 - 0.5 * cos(2.0 * PI * index / (taps - 1)) +
                    0.08 * cos(4.0 * PI * index / (taps - 1))
            sinc * window
        }
        val total = coefficients.sum()
        return DoubleArray(taps) { coefficients[it] / total }
    }

    internal fun centeredFir(
        input: DoubleArray,
        coefficients: DoubleArray,
        checkCancelled: () -> Unit = {}
    ): DoubleArray {
        val middle = coefficients.size / 2
        return DoubleArray(input.size) { index ->
            if (index % 256 == 0) checkCancelled()
            var sum = 0.0
            for (tap in coefficients.indices) {
                val source = index + middle - tap
                if (source in input.indices) sum += coefficients[tap] * input[source]
            }
            // Edge zero extension never reaches retained windows after the five-second exclusions.
            sum
        }
    }

    // Flatten [1, 9, 5] in frame-major order. There is no pooling across windows.
    internal fun features(axes: Array<DoubleArray>, start: Int): FloatArray {
        require(axes.size == 3 && axes.all { start >= 0 && start + 500 <= it.size })
        return FloatArray(45).also { input ->
            repeat(9) { frame ->
                val values = frameFeatures(axes, start + frame * 50)
                repeat(5) { feature ->
                    input[frame * 5 + feature] =
                        ((values[feature] - settings.featureMean[feature]) / settings.featureStd[feature]).toFloat()
                }
            }
            require(input.all { it.isFinite() })
        }
    }

    internal fun frameFeatures(axes: Array<DoubleArray>, start: Int): DoubleArray {
        val power = DoubleArray(21)
        for (axis in axes) {
            val mean = (start until start + 100).sumOf { axis[it] } / 100.0
            // 200 slots hold 100 COMPLEX outputs; the FFT input length is still exactly 100, not zero-padded.
            val spectrum = DoubleArray(200)
            repeat(100) { spectrum[it] = axis[start + it] - mean }
            fft.realForwardFull(spectrum)
            for (bin in 1..20) {
                val real = spectrum[2 * bin]
                val imaginary = spectrum[2 * bin + 1]
                power[bin] += (2.0 / 10000.0) * (real * real + imaginary * imaginary)
            }
        }
        fun band(first: Int, last: Int) = (first..last).sumOf { power[it] }
        return doubleArrayOf(
            ln1p(band(1, 2)), ln1p(band(3, 7)),
            ln1p(band(8, 12)), ln1p(band(13, 20)),
            (3..7).maxOf { power[it] } / (band(1, 20) + 1e-12)
        )
    }
}
