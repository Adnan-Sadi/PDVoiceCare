package com.example.final_project

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.final_project.motion.AccelerationRecording
import com.example.final_project.motion.AccelerationSample
import com.example.final_project.motion.TremorAnalyzer
import com.example.final_project.motion.TremorClassifier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TremorRuntimeTest {
    @Test
    fun bundledCpuModelAcceptsNineByFiveInputAndReusesBuffers() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val worker = Executors.newSingleThreadExecutor()
        try {
            worker.submit {
                // Creation, warm-up, both predictions and closing stay on the same worker.
                TremorClassifier(context).use { classifier ->
                    val input = FloatArray(45) { (it % 5 - 2) / 3f }
                    val first = classifier.predict(input)
                    val second = classifier.predict(input)
                    assertTrue(first.isFinite() && first in 0.0..1.0)
                    assertEquals(first, second, 1e-6)
                    android.util.Log.i("TremorRuntimeTest", "Fixed-input CPU score: $first")
                }
            }.get(60, TimeUnit.SECONDS)
        } finally {
            worker.shutdownNow()
        }
    }

    @Test
    fun exportedPreprocessingAndBundledModelAnalyzeCompleteWindows() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val samples = List(4000) { i ->
            AccelerationSample(i * 5_000_000L,
                sin(2 * PI * 5 * i / 200), 0.0, 9.81)
        }
        TremorAnalyzer(context).use { analyzer ->
            val result = analyzer.analyze(AccelerationRecording(0, 20_000_000_000L, samples))
            assertEquals(result.reason, "complete", result.status)
            assertEquals(listOf(5_000L, 10_000L), result.windows.map { it.startMs })
            assertTrue(result.windows.all { it.score.isFinite() && it.score in 0.0..1.0 })
        }
    }
}
