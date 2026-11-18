package com.example.final_project.motion

import android.content.Context
import android.util.Log
import com.example.final_project.data.model.TremorAnalysis
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

// One background thread owns preprocessing plus model creation, buffer writes, inference and closing.
class TremorAnalyzer(context: Context) : AutoCloseable {
    private val context = context.applicationContext
    private val dispatcher = Executors.newSingleThreadExecutor { task ->
        Thread(task, "tremor-analysis")
    }.asCoroutineDispatcher()

    suspend fun analyze(recording: AccelerationRecording): TremorAnalysis = withContext(dispatcher) {
        val jobContext = currentCoroutineContext()
        var classifier: TremorClassifier? = null
        try {
            fun asset(name: String) = context.assets.open(name).bufferedReader().use {
                JSONObject(it.readText())
            }
            val settings = TremorSettings.parse(
                asset("tremor_preprocessing.json"),
                asset("phone_preprocessing_settings.json")
            )
            TremorProcessor(settings).analyze(recording, { jobContext.ensureActive() }) { input ->
                // Do not load native inference at all when no complete usable window exists.
                val active = classifier ?: TremorClassifier(context).also { classifier = it }
                active.predict(input)
            }
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            Log.e("TremorAnalysis", "Offline analysis failed", exception)
            failed(recording)
        } catch (error: LinkageError) {
            Log.e("TremorAnalysis", "Offline runtime could not be loaded", error)
            failed(recording)
        } finally {
            classifier?.close()
        }
    }

    private fun failed(recording: AccelerationRecording) = TremorAnalysis(
        "failed",
        ((recording.endedNs - recording.startedNs) / 1_000_000L).coerceAtLeast(0),
        reason = "Motion analysis could not be completed on this device."
    )

    override fun close() {
        // Shutdown lets in-flight work unwind its finally block on the owning thread.
        dispatcher.close()
    }
}

// The input/output contract is also checked against the bundled FlatBuffer in TremorAssetTest.
internal class TremorClassifier(context: Context) : AutoCloseable {
    private val model = CompiledModel.create(
        context.assets, "tremor_gru.tflite", CompiledModel.Options(Accelerator.CPU), environment
    )
    private val inputs = mutableListOf<TensorBuffer>()
    private val outputs = mutableListOf<TensorBuffer>()

    init {
        try {
            inputs += model.createInputBuffers()
            outputs += model.createOutputBuffers()
            require(inputs.size == 1 && outputs.size == 1)
            // Warm up once. Reuse these same buffers for every independent five-second window.
            predict(FloatArray(45))
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    fun predict(input: FloatArray): Double {
        require(input.size == 45 && input.all { it.isFinite() })
        inputs.single().writeFloat(input)
        model.run(inputs, outputs)
        val result = outputs.single().readFloat()
        require(result.size == 1 && result[0].isFinite() && result[0] in 0f..1f)
        // The model already includes sigmoid: return its score without applying another activation.
        return result[0].toDouble()
    }

    override fun close() {
        try {
            (inputs + outputs).forEach { it.close() }
        } finally {
            model.close()
        }
    }

    companion object {
        private val environment by lazy { Environment.create() }
    }
}
