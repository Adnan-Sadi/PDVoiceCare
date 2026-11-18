package com.example.final_project.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import android.util.Log

data class PcmCapture(
    // Temporary mono PCM16 bytes in little-endian order, for optional word checking.
    val pcm: ByteArray,
    // Samples per second actually selected for the microphone.
    val sampleRate: Int,
    // Measured dBFS values for complete frames, in recording order.
    val levels: List<Double>,
    // Recording settings as JSON; save these alongside the results.
    val inputInfo: String,
    // Same order and length as levels; true means the detector identified speech.
    val speechFrames: List<Boolean>
)

// Owns one microphone at a time. Raw PCM exists only while this attempt is evaluated.
class PcmRecorder(private val context: Context) {

    // Wait for the previous recorder to release before opening another one.
    private val captureMutex = Mutex()
    // Lets the UI request an immediate stop while the recording loop runs on IO.
    private val active = AtomicReference<AudioRecord?>()
    // Changes on cancellation so an old capture cannot return data for a new attempt.
    private val generation = AtomicInteger()
    // A normal I'm done request returns the completed frames instead of discarding them.
    private val finishRequested = AtomicBoolean()

    // Reuse the chosen sample rate for the room check and phrase recordings.
    private var selectedRate: Int? = null
    // Reuse the same audio source so setup and practice stay comparable.
    private var selectedSource: Int? = null

    fun finish() {
        finishRequested.set(true)
    }

    // Cancel discards the capture. This is different from finishing a valid attempt.
    fun cancel() {
        generation.incrementAndGet()
        runCatching { active.get()?.stop() }
    }

    suspend fun capture(
        // Maximum captured duration in milliseconds, including quiet frames.
        maximumMs: Int = SpeechSettings.maximumAttemptMs,
        // Setup needs levels only; practice also keeps temporary PCM for recognition.
        keepPcm: Boolean = true,
        // Receives the frame level, speech decision, and captured milliseconds.
        onFrame: suspend (Double, Boolean, Int) -> Unit
    ): PcmCapture = withContext(Dispatchers.IO) {
        captureMutex.withLock {
            currentCoroutineContext().ensureActive()

            check(
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                "Microphone permission is required."
            }

            // Remember which capture this loop belongs to before waiting for audio.
            val token = generation.get()
            finishRequested.set(false)

            val recorder = createRecorder()
            val effects = mutableListOf<AudioEffect>()
            val levels = mutableListOf<Double>()
            val speechFrames = mutableListOf<Boolean>()
            var detector: SpeechDetector? = null
            // Collect raw bytes only in memory; these are not part of the upload payload.
            val pcm = ByteArrayOutputStream()

            try {
                active.set(recorder)
                detector = SpeechDetector(recorder.sampleRate)
                disableEffects(recorder, effects)

                val manager = context.getSystemService(
                    Context.AUDIO_SERVICE
                ) as AudioManager

                manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                    .firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
                    }
                    ?.let {
                        recorder.setPreferredDevice(it)
                    }

                // SecurityException (including permission revocation) propagates to the UI.
                recorder.startRecording()

                check(
                    recorder.recordingState ==
                            AudioRecord.RECORDSTATE_RECORDING
                ) {
                    "The microphone could not start."
                }

                // Check which recording settings and input device the phone is using.
                Log.d(
                    "PracticeAudio",
                    "source=$selectedSource, " +
                            "sampleRate=${recorder.sampleRate}, " +
                            "inputType=${recorder.routedDevice?.type}"
                )

                // Convert the frame duration into the number of PCM samples at this sample rate.
                val samplesPerFrame =
                    recorder.sampleRate * SpeechSettings.frameMs / 1000

                val frame = ShortArray(samplesPerFrame)
                // A read may return part of a frame; keep filling it before measuring.
                var filled = 0

                val maximumFrames =
                    maximumMs / SpeechSettings.frameMs

                while (
                    !finishRequested.get() &&
                    levels.size < maximumFrames
                ) {
                    currentCoroutineContext().ensureActive()

                    if (generation.get() != token) {
                        throw CancellationException()
                    }

                    // Non-blocking reads let the coroutine check pause/cancel requests regularly.
                    val count = recorder.read(
                        frame,
                        filled,
                        frame.size - filled,
                        AudioRecord.READ_NON_BLOCKING
                    )

                    check(count >= 0) {
                        "The microphone became unavailable. Please retry."
                    }

                    if (count == 0) {
                        delay(5)
                        continue
                    }

                    filled += count

                    if (filled == frame.size) {
                        val level =
                            SpeechMeasurement.frameDbfs(frame)

                        levels.add(level)

                        // Keep the decision alongside the level, while leaving the PCM untouched.
                        val isSpeech = detector.isSpeech(frame)
                        speechFrames.add(isSpeech)

                        if (keepPcm) {
                            frame.forEach { sample ->
                                val value = sample.toInt()
                                // Write the low byte first, matching the PCM format passed to the recognizer.
                                pcm.write(value and 255)
                                pcm.write((value shr 8) and 255)
                            }
                        }

                        onFrame(
                            level,
                            isSpeech,
                            levels.size * SpeechSettings.frameMs
                        )

                        filled = 0
                    }
                }

                currentCoroutineContext().ensureActive()

                if (generation.get() != token) {
                    throw CancellationException()
                }

                // Keep the settings used here so saved results can be interpreted later.
                val info = JSONObject()
                    .put("sample_rate_hz", recorder.sampleRate)
                    .put("audio_source", selectedSource)
                    .put("pcm_bits", 16)
                    .put("channels", 1)
                    .put("frame_ms", SpeechSettings.frameMs)
                    .put(
                        "minimum_retained_ms",
                        SpeechSettings.minimumRetainedMs
                    )
                    .put(
                        "noise_margin_db",
                        SpeechSettings.noiseMarginDb
                    )
                    .put("rms_floor", SpeechSettings.rmsFloor)
                    .put("detector", "webrtc_vad_2.0.10")
                    .put("vad_mode", SpeechSettings.vadMode)
                    .put("vad_speech_duration_ms", SpeechSettings.vadSpeechDurationMs)
                    .put("vad_silence_duration_ms", SpeechSettings.vadSilenceDurationMs)
                    .put("speech_level_gate_used", false)
                    .put("cutoff_role", "room_suitability_only")
                    .put("scoring", "median_vad_speech_frame_dbfs_v1")
                    .put("normalization", false)
                    .put("attached_effects_disabled", true)
                    .put(
                        "device",
                        android.os.Build.MANUFACTURER + " " +
                                android.os.Build.MODEL
                    )
                    .toString()

                PcmCapture(
                    pcm = pcm.toByteArray(),
                    sampleRate = recorder.sampleRate,
                    levels = levels.toList(),
                    inputInfo = info,
                    speechFrames = speechFrames.toList()
                )
            } finally {
                // A partial frame and any cancelled attempt are never returned or saved.
                active.compareAndSet(recorder, null)

                runCatching { recorder.stop() }

                effects.forEach {
                    runCatching { it.release() }
                }

                // Release native VAD resources on success, pause, cancellation, or failure.
                runCatching { detector?.close() }
                recorder.release()
                pcm.reset()
            }
        }
    }

    // capture() checks the permission immediately before calling this helper.
    @SuppressLint("MissingPermission")
    private fun createRecorder(): AudioRecord {
        val manager = context.getSystemService(
            Context.AUDIO_SERVICE
        ) as AudioManager

        // Use UNPROCESSED only when the phone advertises support for it.
        val source = selectedSource ?: if (
            manager.getProperty(
                AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED
            ) == "true"
        ) {
            MediaRecorder.AudioSource.UNPROCESSED
        } else {
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        }

        val sources = if (selectedSource != null) {
            listOf(source)
        } else {
            listOf(
                source,
                MediaRecorder.AudioSource.VOICE_RECOGNITION
            ).distinct()
        }

        for (candidateSource in sources) {
            val rates = selectedRate?.let { listOf(it) }
                ?: SpeechSettings.sampleRates

            for (rate in rates) {
                // Skip rates the device rejects before allocating a recorder.
                val minimum = AudioRecord.getMinBufferSize(
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )

                if (minimum <= 0) continue

                val recorder = try {
                    AudioRecord.Builder()
                        .setAudioSource(candidateSource)
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setSampleRate(rate)
                                .setChannelMask(
                                    AudioFormat.CHANNEL_IN_MONO
                                )
                                .setEncoding(
                                    AudioFormat.ENCODING_PCM_16BIT
                                )
                                .build()
                        )
                        .setBufferSizeInBytes(
                            maxOf(minimum, rate * 2 / 5)
                        )
                        .build()
                } catch (exception: SecurityException) {
                    throw exception
                } catch (_: IllegalArgumentException) {
                    continue
                } catch (_: UnsupportedOperationException) {
                    continue
                }

                if (
                    recorder.state ==
                    AudioRecord.STATE_INITIALIZED
                ) {
                    selectedRate = recorder.sampleRate
                    selectedSource = candidateSource
                    return recorder
                }

                recorder.release()
            }
        }

        error("No supported microphone format was found.")
    }

    private fun disableEffects(
        recorder: AudioRecord,
        effects: MutableList<AudioEffect>
    ) {
        // Android's audio session handle, not the UUID of a saved practice session.
        val session = recorder.audioSessionId

        if (AutomaticGainControl.isAvailable()) {
            AutomaticGainControl.create(session)
                ?.let(effects::add)
        }

        if (NoiseSuppressor.isAvailable()) {
            NoiseSuppressor.create(session)
                ?.let(effects::add)
        }

        if (AcousticEchoCanceler.isAvailable()) {
            AcousticEchoCanceler.create(session)
                ?.let(effects::add)
        }

        effects.forEach {
            check(
                it.setEnabled(false) == AudioEffect.SUCCESS &&
                        !it.enabled
            ) {
                "Audio processing could not be disabled on this device."
            }
        }
    }
}