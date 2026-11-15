package com.example.final_project.audio

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import android.util.Log
import kotlin.time.Duration.Companion.milliseconds

data class WordReading(
    // Text returned by the recognizer. Null means there is no transcript to compare.
    val transcript: String? = null,
    // Keep the reason separate from phrase correctness so missing recognition is not a failure.
    val status: String = "unavailable"
)

// The recognizer receives the SAME PCM after AudioRecord releases the microphone.
// No cloud recognizer, live-microphone fallback, or model download is started.
class OfflinePhraseRecognizer(
    private val context: Context
) {

    suspend fun transcribe(
        // Use the same completed recording that was scored for speaking level.
        capture: PcmCapture
    ): WordReading = withContext(Dispatchers.Main.immediate) {
        if (Build.VERSION.SDK_INT < 33) {
            Log.w("PracticeASR", "Recorded-audio recognition requires Android 13 or newer")
            return@withContext WordReading()
        }

        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            Log.w("PracticeASR", "No on-device recognition service is available")
            return@withContext WordReading()
        }

        if (capture.pcm.isEmpty()) {
            Log.w("PracticeASR", "The recording contains no PCM audio")
            return@withContext WordReading()
        }

        // Keep a handle for cleanup even if setup or recognition fails halfway through.
        var recognizer: SpeechRecognizer? = null
        // These descriptors carry PCM to the service and must close on timeout or cancellation.
        var pipe: Array<ParcelFileDescriptor>? = null

        // Write PCM on IO; SpeechRecognizer itself is created and controlled on the main thread.
        val writerScope = CoroutineScope(
            SupervisorJob() + Dispatchers.IO
        )

        try {
            val engine =
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)

            recognizer = engine

            // End 0 is read by the recognizer. End 1 is where this app writes the recorded bytes.
            val descriptors = ParcelFileDescriptor.createPipe()
            pipe = descriptors

            // Pass the recording format explicitly so the service does not assume the wrong sample rate.
            val intent = Intent(
                RecognizerIntent.ACTION_RECOGNIZE_SPEECH
            ).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE,
                    Locale.US.toLanguageTag()
                )
                putExtra(
                    RecognizerIntent.EXTRA_PREFER_OFFLINE,
                    true
                )
                putExtra(
                    RecognizerIntent.EXTRA_PARTIAL_RESULTS,
                    false
                )
                putExtra(
                    RecognizerIntent.EXTRA_AUDIO_SOURCE,
                    descriptors[0]
                )
                putExtra(
                    RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT,
                    1
                )
                putExtra(
                    RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                putExtra(
                    RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE,
                    capture.sampleRate
                )
                // The complete recording comes through the pipe.
                // Closing its writer tells a compatible recognizer that the audio has ended.
                putExtra(
                    RecognizerIntent.EXTRA_SEGMENTED_SESSION,
                    RecognizerIntent.EXTRA_AUDIO_SOURCE
                )
            }

            withTimeoutOrNull(
                timeout = SpeechSettings.recognitionTimeoutMs.milliseconds
            ) {
                suspendCancellableCoroutine { continuation ->

                    // Late callbacks can arrive after timeout; only resume a request that is still waiting.
                    fun finish(value: WordReading) {
                        if (continuation.isActive) {
                            // Log whether a transcript arrived without writing its contents to Logcat.
                            Log.d(
                                "PracticeASR",
                                "Finished: status=${value.status}, " +
                                        "transcriptCharacters=${value.transcript?.length ?: 0}"
                            )

                            continuation.resume(value)
                        }
                    }

                    // A recorded phrase may arrive as several recognized segments.
                    val segments = mutableListOf<String>()

                    engine.setRecognitionListener(
                        object : RecognitionListener {
                            override fun onReadyForSpeech(
                                params: Bundle?
                            ) = Unit

                            override fun onBeginningOfSpeech() = Unit

                            override fun onRmsChanged(
                                rmsdB: Float
                            ) = Unit

                            override fun onBufferReceived(
                                buffer: ByteArray?
                            ) = Unit

                            override fun onEndOfSpeech() = Unit

                            override fun onPartialResults(
                                partialResults: Bundle?
                            ) = Unit

                            override fun onEvent(
                                eventType: Int,
                                params: Bundle?
                            ) = Unit

                            override fun onError(error: Int) {
                                Log.w("PracticeASR", "Recognition failed: code=$error")
                                // A provider error is not evidence that the patient said the wrong words.
                                finish(
                                    WordReading(
                                        status = "unavailable"
                                    )
                                )
                            }

                            override fun onResults(
                                results: Bundle?
                            ) {
                                // Use the provider's first complete result; do not substitute the expected phrase.
                                val transcript = results
                                    ?.getStringArrayList(
                                        SpeechRecognizer.RESULTS_RECOGNITION
                                    )
                                    ?.firstOrNull()
                                    ?.takeIf { it.isNotBlank() }

                                Log.d(
                                    "PracticeASR",
                                    "onResults: alternatives=" +
                                            (results?.getStringArrayList(
                                                SpeechRecognizer.RESULTS_RECOGNITION
                                            )?.size ?: 0)
                                )

                                // An empty ordinary result must not finish the request before segment callbacks arrive.
                                // The existing timeout still bounds the wait if the provider never completes.
                                if (transcript == null) return

                                finish(
                                    WordReading(
                                        transcript,
                                        "checked"
                                    )
                                )
                            }
                            override fun onSegmentResults(segmentResults: Bundle) {
                                val text = segmentResults
                                    .getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                    ?.firstOrNull()
                                    ?.takeIf { it.isNotBlank() }

                                if (text != null) {
                                    segments.add(text)
                                }

                                Log.d(
                                    "PracticeASR",
                                    "Segment received: hasText=${text != null}"
                                )
                            }

                            override fun onEndOfSegmentedSession() {
                                val transcript = segments
                                    .joinToString(" ")
                                    .takeIf { it.isNotBlank() }

                                Log.d(
                                    "PracticeASR",
                                    "Segmented session ended: segments=${segments.size}"
                                )

                                finish(
                                    if (transcript == null) {
                                        WordReading(status = "unavailable")
                                    } else {
                                        WordReading(
                                            transcript = transcript,
                                            status = "checked"
                                        )
                                    }
                                )
                            }
                        }
                    )

                    // Ask the installed service about this request before sending the recording.
                    engine.checkRecognitionSupport(
                        intent,
                        context.mainExecutor,
                        object : RecognitionSupportCallback {
                            override fun onError(error: Int) {
                                Log.w("PracticeASR", "Support check failed: code=$error")
                                finish(WordReading())
                            }

                            override fun onSupportResult(
                                recognitionSupport: RecognitionSupport
                            ) {
                                if (!continuation.isActive) return

                                // Only use an already installed English model; this flow does not request downloads.
                                val installed =
                                    recognitionSupport
                                        .installedOnDeviceLanguages

                                Log.d("PracticeASR", "Installed on-device languages: $installed")

                                if (
                                    installed.none {
                                        Locale.forLanguageTag(
                                            it.replace('_', '-')
                                        ).language == "en"
                                    }
                                ) {
                                    finish(WordReading())
                                    return
                                }

                                try {
                                    engine.startListening(intent)

                                    writerScope.launch {
                                        runCatching {
                                            ParcelFileDescriptor
                                                .AutoCloseOutputStream(descriptors[1])
                                                .use {
                                                    it.write(capture.pcm)
                                                }
                                        }.onSuccess {
                                            Log.d(
                                                "PracticeASR",
                                                "PCM pipe written and closed: bytes=${capture.pcm.size}"
                                            )
                                        }.onFailure { exception ->
                                            Log.e(
                                                "PracticeASR",
                                                "Could not send recorded PCM",
                                                exception
                                            )
                                        }
                                    }
                                } catch (exception: Exception) {
                                    Log.e("PracticeASR", "Could not start recognition", exception)
                                    finish(WordReading())
                                }
                            }
                        }
                    )
                }
            // A slow word check should not hold up the level result indefinitely.
            } ?: run {
                Log.w("PracticeASR", "Word checking timed out")
                WordReading(status = "timeout")
            }
        } catch (exception: CancellationException) {
            Log.d("PracticeASR", "Word checking was cancelled")
            throw exception
        } catch (exception: Exception) {
            Log.e("PracticeASR", "Word checking failed", exception)
            WordReading()
        } finally {
            runCatching { recognizer?.cancel() }
            runCatching { recognizer?.destroy() }

            pipe?.forEach {
                runCatching { it.close() }
            }

            // Closing the pipe above also lets a blocked writer stop using the PCM buffer.
            writerScope.cancel()
        }
    }
}