package com.example.final_project

import com.example.final_project.data.model.TremorAnalysis
import com.example.final_project.data.model.TremorAnalysisJson
import com.example.final_project.data.model.TremorWindow
import com.example.final_project.motion.AccelerationRecording
import com.example.final_project.motion.AccelerationSample
import com.example.final_project.motion.TremorProcessor
import com.example.final_project.motion.TremorSettings
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln1p
import kotlin.math.sin
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TremorProcessorTest {
    private fun identitySettings() = TremorSettings(
        DoubleArray(513).apply { this[256] = 1.0 }, DoubleArray(5), DoubleArray(5) { 1.0 }
    )

    private fun recording(seconds: Int, rate: Int = 100, frequency: Double = 5.0) =
        AccelerationRecording(0, seconds * 1_000_000_000L, List(seconds * rate) { i ->
            val timestamp = i * 1_000_000_000L / rate
            AccelerationSample(timestamp, sin(2 * PI * frequency * i / rate), 0.0, 9.81)
        })

    @Test
    fun trimsFiveSecondsAtEachEndAndUsesCompleteNonoverlappingWindows() {
        val result = TremorProcessor(identitySettings()).analyze(recording(22)) {
            assertEquals(45, it.size)
            0.4
        }
        assertEquals(listOf(5_000L, 10_000L), result.windows.map { it.startMs })
        assertEquals(listOf(10_000L, 15_000L), result.windows.map { it.endMs })
        assertEquals("No tremor detected in analyzed data.", result.summary)
    }

    @Test
    fun minimumLengthIsFifteenSecondsOfSamples() {
        val processor = TremorProcessor(identitySettings())
        val full = recording(15)
        assertEquals(1, processor.analyze(full) { 0.2 }.windows.size)
        val short = full.copy(samples = full.samples.dropLast(1))
        assertEquals("insufficient_data", processor.analyze(short) { error("Must not infer") }.status)
    }

    @Test
    fun gapsKeepTheirElapsedPositionsAndAreNeverBridged() {
        val first = recording(20).samples
        val second = first.map { it.copy(timestampNs = it.timestampNs + 30_000_000_000L) }
        val result = TremorProcessor(identitySettings()).analyze(
            AccelerationRecording(0, 50_000_000_000L, first + second)
        ) { 0.7 }
        assertEquals(listOf(5_000L, 10_000L, 35_000L, 40_000L), result.windows.map { it.startMs })
        assertEquals(4, result.positiveWindows)
    }

    @Test
    fun splitOnlyAbovePointOneSecondAndAlwaysAtExplicitPauses() {
        val processor = TremorProcessor(identitySettings())
        val samples = listOf(0L, 100_000_000L, 200_000_001L, 210_000_001L)
            .map { AccelerationSample(it, 0.0, 0.0, 0.0) }
        assertEquals(2, processor.segments(samples, 0, 300_000_000L).size)
        val paused = recording(20).let { capture ->
            capture.copy(samples = capture.samples.mapIndexed { i, sample ->
                sample.copy(segment = if (i < 1000) 0 else 1)
            })
        }
        assertEquals("insufficient_data", processor.analyze(paused) { error("Must not bridge pause") }.status)
    }

    @Test
    fun invalidSamplesAndOutOfOrderTimestampsBreakContinuity() {
        val source = recording(20)
        val invalid = source.samples.toMutableList()
        invalid[1000] = invalid[1000].copy(x = Double.NaN)
        assertTrue(TremorProcessor(identitySettings()).analyze(source.copy(samples = invalid)) { 0.5 }.windows.isEmpty())
        invalid[1000] = source.samples[1000].copy(timestampNs = source.samples[999].timestampNs)
        assertTrue(TremorProcessor(identitySettings()).analyze(source.copy(samples = invalid)) { 0.5 }.windows.isEmpty())
    }

    @Test
    fun axisPowersAndDcRemovalMatchAnalyticSinusoids() {
        val axes = arrayOf(
            DoubleArray(100) { 99.0 + 2.0 * sin(2 * PI * 5 * it / 100) },
            DoubleArray(100) { 20.0 + 3.0 * sin(2 * PI * it / 100) },
            DoubleArray(100) { 9.81 + 4.0 * sin(2 * PI * 10 * it / 100) }
        )
        val features = TremorProcessor(identitySettings()).frameFeatures(axes, 0)
        assertArrayEquals(doubleArrayOf(ln1p(4.5), ln1p(2.0), ln1p(8.0), 0.0, 2.0 / (14.5 + 1e-12)),
            features, 1e-10)
    }

    @Test
    fun everyBandIncludesBothEndpoints() {
        val frequencies = listOf(1, 2, 3, 7, 8, 12, 13, 20)
        val axes = arrayOf(
            DoubleArray(100) { sample -> frequencies.sumOf { sin(2 * PI * it * sample / 100) } },
            DoubleArray(100), DoubleArray(100)
        )
        val features = TremorProcessor(identitySettings()).frameFeatures(axes, 0)
        assertArrayEquals(doubleArrayOf(ln1p(1.0), ln1p(1.0), ln1p(1.0), ln1p(1.0), 0.5 / (4.0 + 1e-12)),
            features, 1e-10)
    }

    @Test
    fun nineOverlappingFramesAndStandardizationMatchIndependentDft() {
        val means = doubleArrayOf(0.2, 0.3, 0.4, 0.5, 0.6)
        val std = doubleArrayOf(0.7, 0.8, 0.9, 1.1, 1.2)
        val settings = identitySettings().let { TremorSettings(it.highPass, means, std) }
        val axes = Array(3) { axis -> DoubleArray(500) { i ->
            (1.0 + i / 500.0) * sin(2 * PI * (axis + 3) * i / 100.0) + axis * 9.81
        } }
        val actual = TremorProcessor(settings).features(axes, 0)
        repeat(9) { frame ->
            val power = DoubleArray(21)
            for (axis in axes) {
                val values = axis.copyOfRange(frame * 50, frame * 50 + 100)
                val mean = values.average()
                for (bin in 1..20) {
                    val real = values.indices.sumOf { (values[it] - mean) * cos(2 * PI * bin * it / 100) }
                    val imaginary = values.indices.sumOf { -(values[it] - mean) * sin(2 * PI * bin * it / 100) }
                    power[bin] += 2.0 / 10000 * (real * real + imaginary * imaginary)
                }
            }
            val expected = doubleArrayOf(
                ln1p((1..2).sumOf { power[it] }), ln1p((3..7).sumOf { power[it] }),
                ln1p((8..12).sumOf { power[it] }), ln1p((13..20).sumOf { power[it] }),
                (3..7).maxOf { power[it] } / ((1..20).sumOf { power[it] } + 1e-12)
            )
            repeat(5) { f -> assertEquals((expected[f] - means[f]) / std[f], actual[frame * 5 + f].toDouble(), 1e-6) }
        }
    }

    @Test
    fun downsamplingSuppressesEightyHzBeforeItCanAliasIntoTwentyHz() {
        val processor = TremorProcessor(identitySettings())
        var aliasedPower = 0.0
        processor.analyze(recording(20, 200, 80.0)) { input ->
            aliasedPower = maxOf(aliasedPower, input[3].toDouble())
            0.2
        }
        assertTrue("Aliased band power: $aliasedPower", aliasedPower < 1e-5)
        processor.analyze(recording(20, 200, 20.0)) { input ->
            assertEquals(ln1p(0.5), input[3].toDouble(), 0.001)
            0.2
        }
    }

    @Test
    fun timestampJitterAndOffsetStillProduceTheExactSessionGrid() {
        // Leave enough trailing coverage after aligning the first sample up to the exact grid.
        val source = recording(21, 200)
        val shifted = source.copy(endedNs = source.endedNs + 2_000_000L,
            samples = source.samples.mapIndexed { i, sample ->
                val timestamp = sample.timestampNs + 1_200_000L + if (i % 2 == 0) 150_000L else -150_000L
                sample.copy(timestampNs = timestamp, x = sin(2 * PI * 5 * timestamp / 1e9))
            })
        val result = TremorProcessor(identitySettings()).analyze(shifted) { input ->
            assertEquals(ln1p(0.5), input[1].toDouble(), 0.01)
            0.4
        }
        assertEquals(listOf(5_010L, 10_010L), result.windows.map { it.startMs })
    }

    @Test
    fun exportedFirIsCenteredAndAppliedOnce() {
        val settings = TremorSettings.parse(
            JSONObject(File("src/main/assets/tremor_preprocessing.json").readText()),
            JSONObject(File("src/main/assets/phone_preprocessing_settings.json").readText())
        )
        val impulse = DoubleArray(2000).apply { this[1000] = 1.0 }
        val output = TremorProcessor(settings).centeredFir(impulse, settings.highPass)
        assertArrayEquals(settings.highPass, output.copyOfRange(744, 1257), 1e-15)
    }

    @Test
    fun thresholdAndJsonPreserveIndependentWindowScores() {
        var call = 0
        val result = TremorProcessor(identitySettings()).analyze(recording(20)) {
            if (call++ == 0) 0.4999 else 0.5
        }
        assertEquals(1, result.positiveWindows)
        assertEquals("Possible tremor detected", result.summary)
        assertEquals(result, TremorAnalysisJson.decode(TremorAnalysisJson.encode(result)))
        assertEquals(0.4999, result.windows.first().score, 0.0)
    }

    @Test
    fun missingSensorNeverBecomesANegativeClassification() {
        val result = TremorProcessor(identitySettings()).analyze(recording(20).copy(failure = "No sensor")) {
            error("No inference for unavailable hardware")
        }
        assertEquals("unavailable", result.status)
        assertEquals("Insufficient data", result.summary)
    }

    @Test(expected = IllegalArgumentException::class)
    fun inconsistentClassificationIsRejected() {
        TremorWindow(5000, 10000, 0.9, false)
    }

    @Test(expected = IllegalArgumentException::class)
    fun overlappingSavedWindowsAreRejected() {
        TremorAnalysis("complete", 20000,
            listOf(TremorWindow(5000, 10000, 0.9), TremorWindow(9000, 14000, 0.2)))
    }
}
