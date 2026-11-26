package com.example.final_project.debug

import com.example.final_project.motion.AccelerationRecording
import com.example.final_project.motion.AccelerationSample
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class DebugLabTest {
    private fun recording(rate: Int, seconds: Int = 60): AccelerationRecording =
        AccelerationRecording(1_000_000_000, (seconds + 1) * 1_000_000_000L,
            List(rate * seconds) { i ->
                AccelerationSample(1_000_000_000 + i * 1_000_000_000L / rate, 0.0, 1.0, 9.81)
            })

    @Test fun rawHundredHzPassesWithoutResampling() {
        val report = SensorRateReport.from(recording(100), true)
        assertEquals(6000, report.sampleCount)
        assertEquals(100.0, report.observedHz!!, 1e-9)
        assertEquals(100.0, report.coverageHz, 1e-9)
        assertTrue(report.perSecond.all { it == 100 })
        assertTrue(report.passes)
    }

    @Test fun eightyHzFailsTheUpdatedRequirement() {
        val report = SensorRateReport.from(recording(80), true)
        assertEquals(80.0, report.observedHz!!, 1e-9)
        assertFalse(report.passes)
    }

    @Test fun missingSamplesExposeGapsAndPerSecondCounts() {
        val original = recording(200)
        val capture = original.copy(samples = original.samples.filterIndexed { i, _ -> i !in 6000..6040 })
        val report = SensorRateReport.from(capture, true)
        assertTrue(report.observedHz!! > 100)
        assertEquals(1, report.gapsOver100Ms)
        assertEquals(159, report.perSecond[30])
        assertFalse(report.passes)
    }

    @Test fun aFastBurstCannotHideMissingCoverageAtEitherEnd() {
        val burst = recording(2000, 6).copy(endedNs = 61_000_000_000L)
        val report = SensorRateReport.from(burst, true)
        assertTrue(report.coverageHz >= 100)
        assertTrue(report.observedHz!! >= 100)
        assertTrue(report.trailingGapMs > 50_000)
        assertFalse(report.passes)
        val late = burst.copy(samples = burst.samples.map { it.copy(timestampNs = it.timestampNs + 54_000_000_000L) })
        assertFalse(SensorRateReport.from(late, true).passes)
    }

    @Test fun partialMinuteDoesNotPassEvenAtHighRate() {
        assertFalse(SensorRateReport.from(recording(200, 30), true).passes)
        assertFalse(SensorRateReport.from(recording(200), false).passes)
    }

    @Test fun duplicateAndNonFiniteSamplesAreCountedSeparately() {
        val source = recording(100)
        val samples = source.samples.toMutableList()
        samples[100] = samples[99]
        samples[300] = samples[300].copy(x = Double.NaN)
        val report = SensorRateReport.from(source.copy(samples = samples), true)
        assertEquals(1, report.outOfOrderSamples)
        assertEquals(1, report.invalidSamples)
        assertFalse(report.passes)
    }

    @Test fun exportedHeaderDescribesTheOriginalPcmExactly() {
        val pcm = byteArrayOf(0, -128, -1, 127)
        val output = ByteArrayOutputStream()
        DebugWav.write(output, DebugPcm(48000, pcm))
        val bytes = output.toByteArray()
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(bytes, 0, 4))
        assertEquals(40, header.getInt(4))
        assertEquals(48000, header.getInt(24))
        assertEquals(96000, header.getInt(28))
        assertEquals(4, header.getInt(40))
        assertArrayEquals(pcm, bytes.copyOfRange(44, bytes.size))
    }

}
