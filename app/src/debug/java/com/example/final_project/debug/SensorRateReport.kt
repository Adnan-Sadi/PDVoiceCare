package com.example.final_project.debug

import com.example.final_project.motion.AccelerationRecording
import kotlin.math.ceil

// Measure RAW sensor timestamps, never the resampled 100 Hz model input.
internal data class SensorRateReport(
    val sampleCount: Int,
    val durationSeconds: Double,
    val observedHz: Double?,
    val coverageHz: Double,
    val intervalMedianMs: Double?,
    val intervalP95Ms: Double?,
    val largestGapMs: Double?,
    val startupDelayMs: Double,
    val trailingGapMs: Double,
    val gapsOver100Ms: Int,
    val invalidSamples: Int,
    val outOfOrderSamples: Int,
    val perSecond: List<Int>,
    val complete: Boolean,
    val failure: String?
) {
    // Average rate and continuity are separate checks; the UI also exposes every one-second count.
    val passes: Boolean get() = complete && failure == null && (observedHz ?: 0.0) >= 100.0 &&
            coverageHz >= 100.0 && gapsOver100Ms == 0 && invalidSamples == 0 && outOfOrderSamples == 0

    companion object {
        fun from(recording: AccelerationRecording, complete: Boolean): SensorRateReport {
            val duration = (recording.endedNs - recording.startedNs).coerceAtLeast(0) / 1e9
            val counts = IntArray(ceil(duration).toInt().coerceIn(1, 60))
            var invalid = 0
            var unordered = 0
            var previous: Long? = null
            var first: Long? = null
            val intervals = mutableListOf<Double>()
            var total = 0
            recording.samples.forEach { sample ->
                if (sample.timestampNs < recording.startedNs || sample.timestampNs >= recording.endedNs) return@forEach
                if (!sample.x.isFinite() || !sample.y.isFinite() || !sample.z.isFinite()) {
                    invalid++
                    return@forEach
                }
                val last = previous
                if (last != null && sample.timestampNs <= last) {
                    unordered++
                    return@forEach
                }
                if (last != null) intervals += (sample.timestampNs - last) / 1e6
                if (first == null) first = sample.timestampNs
                previous = sample.timestampNs
                total++
                val second = ((sample.timestampNs - recording.startedNs) / 1_000_000_000L).toInt()
                if (second in counts.indices) counts[second]++
            }
            val sorted = intervals.sorted()
            val span = if (first != null && previous != null) (previous - first) / 1e9 else 0.0
            val startup = first?.let { (it - recording.startedNs) / 1e6 } ?: duration * 1000
            val trailing = previous?.let { (recording.endedNs - it) / 1e6 } ?: duration * 1000
            // Include boundary stalls: a short burst followed by silence must not pass a minute-long test.
            val allGaps = intervals + listOf(startup, trailing)
            return SensorRateReport(
                total, duration, if (span > 0.0) (total - 1) / span else null,
                if (duration > 0.0) total / duration else 0.0,
                percentile(sorted, 0.5), percentile(sorted, 0.95), allGaps.maxOrNull(), startup, trailing,
                allGaps.count { it > 100.0 }, invalid, unordered, counts.toList(),
                complete && duration >= 60.0, recording.failure
            )
        }

        private fun percentile(sorted: List<Double>, fraction: Double): Double? =
            if (sorted.isEmpty()) null else sorted[(ceil(sorted.size * fraction).toInt() - 1).coerceAtLeast(0)]
    }
}
