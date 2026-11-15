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

data class PcmCapture(
    val pcm: ByteArray,
    val sampleRate: Int,
    val levels: List<Double>,
    val inputInfo: String
)

// Owns one microphone at a time. Raw PCM exists only while this attempt is evaluated.
class PcmRecorder(private val context: Context) {

    private val captureMutex = Mutex()
    private val active = AtomicReference<AudioRecord?>()
    private val generation = AtomicInteger()
    private val finishRequested = AtomicBoolean()

    private var selectedRate: Int? = null
    private var selectedSource: Int? = null

    fun finish() {
        finishRequested.set(true)
    }

    fun cancel() {
        generation.incrementAndGet()
        runCatching { active.get()?.stop() }
    }

    suspend fun capture(
        maximumMs: Int = SpeechSettings.maximumAttemptMs,
        keepPcm: Boolean = true,
        onFrame: suspend (Double, Int) -> Unit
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

            val token = generation.get()
            finishRequested.set(false)

            val recorder = createRecorder()
            val effects = mutableListOf<AudioEffect>()
            val levels = mutableListOf<Double>()
            val pcm = ByteArrayOutputStream()

            try {
                active.set(recorder)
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

                val samplesPerFrame =
                    recorder.sampleRate * SpeechSettings.frameMs / 1000

                val frame = ShortArray(samplesPerFrame)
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

                        if (keepPcm) {
                            frame.forEach { sample ->
                                val value = sample.toInt()
                                pcm.write(value and 255)
                                pcm.write((value shr 8) and 255)
                            }
                        }

                        onFrame(
                            level,
                            levels.size * SpeechSettings.frameMs
                        )

                        filled = 0
                    }
                }

                currentCoroutineContext().ensureActive()

                if (generation.get() != token) {
                    throw CancellationException()
                }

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
                    .put("detector", "quiet_room_level_gate")
                    .put(
                        "scoring",
                        "median_retained_frame_dbfs_v1"
                    )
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
                    inputInfo = info
                )
            } finally {
                // A partial frame and any cancelled attempt are never returned or saved.
                active.compareAndSet(recorder, null)

                runCatching { recorder.stop() }

                effects.forEach {
                    runCatching { it.release() }
                }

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