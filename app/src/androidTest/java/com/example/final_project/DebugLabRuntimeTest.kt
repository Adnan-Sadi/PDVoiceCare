package com.example.final_project

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.final_project.debug.DebugAudioAnalysis
import com.example.final_project.debug.DebugLabActivity
import com.example.final_project.debug.DebugPcm
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DebugLabRuntimeTest {
    @Test fun nativeVadAndProductionDbfsReturnFrameTimings() {
        val bytes = ByteBuffer.allocate(32000).order(ByteOrder.LITTLE_ENDIAN)
        repeat(16000) { bytes.putShort((8000 * sin(2 * PI * 200 * it / 16000)).toInt().toShort()) }
        val report = DebugAudioAnalysis.analyze("microphone processing test", DebugPcm(16000, bytes.array()))
        assertEquals(50, report.frames.size)
        assertTrue(report.frames.all { it.processingNs >= 0 && it.dbfs.isFinite() })
        assertEquals(50, report.reading.speechFrames.size)
        // Synthetic tones validate timing/runtime wiring, not speech-detection accuracy.
    }

    @Test fun debugLauncherOpensWithoutAnAccount() {
        ActivityScenario.launch(DebugLabActivity::class.java).use { scenario ->
            scenario.onActivity { assertFalse(it.isFinishing) }
        }
    }
}
