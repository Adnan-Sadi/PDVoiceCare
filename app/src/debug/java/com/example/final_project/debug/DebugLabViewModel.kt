package com.example.final_project.debug

import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.final_project.audio.PcmCapture
import com.example.final_project.audio.PcmRecorder
import com.example.final_project.motion.AccelerationRecording
import com.example.final_project.motion.AccelerometerRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class DebugOperation { IDLE, MICROPHONE, BENCHMARK, SENSOR, EXPORT }
internal enum class DebugExport { WAV, SENSOR_CSV, TIMING_CSV }

internal data class DebugLabState(
    val operation: DebugOperation = DebugOperation.IDLE,
    val status: String = "Ready. No account or network is needed.",
    val microphoneResult: String = "",
    val sensorResult: String = "",
    val hasAudio: Boolean = false,
    val hasMotion: Boolean = false,
    val hasTimings: Boolean = false
)

// This ViewModel never obtains the application's repositories or Supabase client.
class DebugLabViewModel(application: Application) : AndroidViewModel(application) {
    private val context = application.applicationContext
    private val mutableState = MutableStateFlow(DebugLabState())
    internal val state = mutableState.asStateFlow()
    private val microphone = PcmRecorder(context)
    private val accelerometer = AccelerometerRecorder(context)
    private var sensorJob: Job? = null
    private var sensorStartedNs = 0L
    private var audio: PcmCapture? = null
    private var motion: AccelerationRecording? = null
    private var timings: DebugAudioReport? = null

    // Form values survive rotation, but raw recordings intentionally do not survive process death.
    internal var budgetText = "20"
    internal fun message(value: String) {
        mutableState.value = state.value.copy(status = value)
    }

    internal fun recordMicrophone(budgetMs: Double) {
        if (state.value.operation != DebugOperation.IDLE) return
        if (!budgetMs.isFinite() || budgetMs <= 0) return message("Enter a positive processing budget.")
        audio = null
        timings = null
        mutableState.value = state.value.copy(operation = DebugOperation.MICROPHONE,
            hasAudio = false, hasTimings = false, microphoneResult = "",
            status = "Recording microphone. Speak a few phrases; tap Stop when finished (30 s maximum).")
        viewModelScope.launch {
            try {
                val capture = microphone.capture(keepPcm = true) { level, speech, elapsed ->
                    if (elapsed % 200 == 0) withContext(Dispatchers.Main.immediate) {
                        message("Microphone: ${elapsed / 1000.0} s · ${number(level)} dBFS · ${if (speech) "speech" else "non-speech"}")
                    }
                }
                audio = capture.takeIf { it.pcm.isNotEmpty() }
                mutableState.value = state.value.copy(operation = DebugOperation.BENCHMARK,
                    hasAudio = audio != null, status = "Benchmarking the recorded 20 ms frames…")
                val report = withContext(Dispatchers.Default) {
                    val job = currentCoroutineContext()
                    DebugAudioAnalysis.analyze("Microphone capture", DebugPcm(capture.sampleRate, capture.pcm)) { job.ensureActive() }
                }
                timings = report
                val overBudget = report.frames.count { it.processingNs / 1e6 > budgetMs }
                val summary = report.describe() + "\n\nDSP replay time per 20 ms frame (dBFS + VAD):\n" +
                        "Median: ${number(report.percentileMs(0.5))} ms\n" +
                        "95th percentile: ${number(report.percentileMs(0.95))} ms\n" +
                        "Maximum: ${number(report.percentileMs(1.0))} ms\n" +
                        "Frames over ${number(budgetMs)} ms budget: $overBudget / ${report.frames.size}\n" +
                        "VAD initialization: ${number(report.detectorInitNs / 1e6)} ms\n" +
                        "Final speech scoring: ${number(report.scoringNs / 1e6)} ms\n\n" +
                        "Measured after capture, including the first processed frame. Excludes microphone waiting, " +
                        "PCM decoding, UI updates, and export. This is not end-to-end feedback latency. " +
                        "Export timing CSV for every frame.\n\nCapture settings:\n${capture.inputInfo}"
                android.util.Log.i("DebugLabTiming", summary)
                mutableState.value = state.value.copy(microphoneResult = summary,
                    hasTimings = true, status = "Microphone capture and benchmark finished.")
            } catch (exception: Exception) { failure(exception) }
            finally { idle() }
        }
    }

    internal fun recordSensor() {
        if (state.value.operation != DebugOperation.IDLE) return
        val manager = context.getSystemService(SensorManager::class.java)
        if (manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) == null) return message("No accelerometer on this device.")
        motion = null
        sensorStartedNs = SystemClock.elapsedRealtimeNanos()
        accelerometer.begin(sensorStartedNs)
        mutableState.value = state.value.copy(operation = DebugOperation.SENSOR,
            hasMotion = false, sensorResult = "", status = "Recording raw acceleration for 60 seconds…")
        sensorJob = viewModelScope.launch {
            val deadline = sensorStartedNs + 60_000_000_000L
            while (SystemClock.elapsedRealtimeNanos() < deadline) {
                val remaining = (deadline - SystemClock.elapsedRealtimeNanos()).coerceAtLeast(0)
                message("Accelerometer: ${number(remaining / 1e9, 1)} s remaining · requesting 100 Hz; checking ≥100 Hz.")
                delay(minOf(250L, (remaining / 1_000_000L).coerceAtLeast(1)))
            }
            finishSensor(deadline, complete = true)
        }
    }

    internal fun stopCapture() {
        when (state.value.operation) {
            DebugOperation.MICROPHONE -> microphone.finish()
            DebugOperation.SENSOR -> {
                sensorJob?.cancel()
                finishSensor(SystemClock.elapsedRealtimeNanos(), complete = false)
            }
            else -> Unit
        }
    }

    private fun finishSensor(endedNs: Long, complete: Boolean) {
        val captured = accelerometer.finish(endedNs)
        mutableState.value = state.value.copy(operation = DebugOperation.BENCHMARK)
        viewModelScope.launch {
            try {
                val (recording, report) = withContext(Dispatchers.Default) {
                    // Discard events arriving after the exact 60-second deadline.
                    val bounded = captured.copy(samples = captured.samples.filter {
                        it.timestampNs >= captured.startedNs && it.timestampNs < endedNs
                    })
                    bounded to SensorRateReport.from(bounded, complete)
                }
                motion = recording
                val result = buildString {
                    appendLine(if (!report.complete) "INCOMPLETE — stopped before the 60-second test finished."
                        else if (report.passes) "PASS — mean rate and coverage ≥100 Hz; continuity checks passed."
                        else "CHECK FAILED — inspect the raw rate and continuity below.")
                    report.failure?.let { appendLine(it) }
                    appendLine("Requested: 100 Hz (same recorder as practice) · required: ≥100 Hz")
                    appendLine("Measured first-to-last rate: ${number(report.observedHz, 4)} Hz")
                    appendLine("Samples / capture duration: ${number(report.coverageHz, 4)} Hz")
                    appendLine("Valid samples: ${report.sampleCount} · duration: ${number(report.durationSeconds)} s")
                    appendLine("Interval median / p95 / max: ${number(report.intervalMedianMs)} / ${number(report.intervalP95Ms)} / ${number(report.largestGapMs)} ms")
                    appendLine("Startup / trailing gap: ${number(report.startupDelayMs)} / ${number(report.trailingGapMs)} ms")
                    appendLine("Gaps >100 ms (including edges): ${report.gapsOver100Ms} · invalid: ${report.invalidSamples} · out of order: ${report.outOfOrderSamples}")
                    appendLine("\nRaw samples per elapsed one-second interval (edge bins include startup/stop):")
                    report.perSecond.forEachIndexed { second, count -> appendLine("$second–${second + 1} s: $count") }
                    appendLine("\nNo resampling or model inference is used in this hardware-rate check.")
                }
                mutableState.value = state.value.copy(sensorResult = result,
                    hasMotion = recording.samples.isNotEmpty(), status = "Accelerometer recording finished.")
            } catch (exception: Exception) { failure(exception) }
            finally { idle() }
        }
    }

    internal fun export(kind: DebugExport, uri: Uri) {
        if (state.value.operation != DebugOperation.IDLE) return
        mutableState.value = state.value.copy(operation = DebugOperation.EXPORT, status = "Writing selected file…")
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt").use { stream ->
                        val output = requireNotNull(stream) { "The selected destination could not be opened." }
                        when (kind) {
                            DebugExport.WAV -> {
                                val capture = requireNotNull(audio) { "Record microphone audio first." }
                                DebugWav.write(output, DebugPcm(capture.sampleRate, capture.pcm))
                            }
                            DebugExport.SENSOR_CSV -> output.bufferedWriter().use { writer ->
                                val capture = requireNotNull(motion) { "Record acceleration first." }
                                writer.appendLine("sensor_timestamp_ns,elapsed_seconds,x_m_s2,y_m_s2,z_m_s2,segment")
                                capture.samples.forEach {
                                    writer.appendLine("${it.timestampNs},${(it.timestampNs - capture.startedNs) / 1e9},${it.x},${it.y},${it.z},${it.segment}")
                                }
                            }
                            DebugExport.TIMING_CSV -> output.bufferedWriter().use { writer ->
                                val report = requireNotNull(timings) { "Run the audio benchmark first." }
                                writer.appendLine("frame,start_ms,end_ms,dbfs,is_speech,dsp_ns,dsp_ms")
                                report.frames.forEach {
                                    writer.appendLine("${it.index},${it.index * 20},${(it.index + 1) * 20},${it.dbfs},${it.speech},${it.processingNs},${it.processingNs / 1e6}")
                                }
                            }
                        }
                    }
                }
                message("Export saved to the location you selected.")
            } catch (exception: Exception) { failure(exception) }
            finally { idle() }
        }
    }

    internal fun clearRecordings() {
        if (state.value.operation != DebugOperation.IDLE) return
        audio = null
        motion = null
        timings = null
        mutableState.value = state.value.copy(hasAudio = false, hasMotion = false,
            hasTimings = false,
            microphoneResult = "", sensorResult = "", status = "In-memory recordings cleared. Previously exported files remain where you saved them.")
    }

    private fun failure(exception: Exception) {
        if (exception is CancellationException) throw exception
        message(exception.message ?: "Debug operation failed. Try again.")
    }

    private fun idle() {
        mutableState.value = state.value.copy(operation = DebugOperation.IDLE)
    }

    override fun onCleared() {
        microphone.cancel()
        accelerometer.close()
        audio = null
        motion = null
    }
}
