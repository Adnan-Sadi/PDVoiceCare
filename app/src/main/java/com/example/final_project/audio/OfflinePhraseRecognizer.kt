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

data class WordReading(
    val transcript: String? = null,
    val status: String = "unavailable"
)

// The recognizer receives the SAME PCM after AudioRecord releases the microphone.
// No cloud recognizer, live-microphone fallback, or model download is started.
class OfflinePhraseRecognizer(
    private val context: Context
) {

    suspend fun transcribe(
        capture: PcmCapture
    ): WordReading = withContext(Dispatchers.Main.immediate) {
        if (
            Build.VERSION.SDK_INT < 33 ||
            !SpeechRecognizer.isOnDeviceRecognitionAvailable(context) ||
            capture.pcm.isEmpty()
        ) {
            return@withContext WordReading()
        }

        var recognizer: SpeechRecognizer? = null
        var pipe: Array<ParcelFileDescriptor>? = null

        val writerScope = CoroutineScope(
            SupervisorJob() + Dispatchers.IO
        )

        try {
            val engine =
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)

            recognizer = engine

            val descriptors = ParcelFileDescriptor.createPipe()
            pipe = descriptors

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
            }

            withTimeoutOrNull(
                SpeechSettings.recognitionTimeoutMs
            ) {
                suspendCancellableCoroutine { continuation ->

                    fun finish(value: WordReading) {
                        if (continuation.isActive) {
                            continuation.resume(value)
                        }
                    }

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
                                val transcript = results
                                    ?.getStringArrayList(
                                        SpeechRecognizer.RESULTS_RECOGNITION
                                    )
                                    ?.firstOrNull()
                                    ?.takeIf { it.isNotBlank() }

                                finish(
                                    if (transcript == null) {
                                        WordReading(
                                            status = "unavailable"
                                        )
                                    } else {
                                        WordReading(
                                            transcript,
                                            "checked"
                                        )
                                    }
                                )
                            }
                        }
                    )

                    engine.checkRecognitionSupport(
                        intent,
                        context.mainExecutor,
                        object : RecognitionSupportCallback {
                            override fun onError(error: Int) {
                                finish(WordReading())
                            }

                            override fun onSupportResult(
                                recognitionSupport: RecognitionSupport
                            ) {
                                if (!continuation.isActive) return

                                val installed =
                                    recognitionSupport
                                        .installedOnDeviceLanguages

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
                                                .AutoCloseOutputStream(
                                                    descriptors[1]
                                                )
                                                .use {
                                                    it.write(capture.pcm)
                                                }
                                        }
                                    }
                                } catch (_: Exception) {
                                    finish(WordReading())
                                }
                            }
                        }
                    )
                }
            } ?: WordReading(status = "timeout")
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            WordReading()
        } finally {
            runCatching { recognizer?.cancel() }
            runCatching { recognizer?.destroy() }

            pipe?.forEach {
                runCatching { it.close() }
            }

            writerScope.cancel()
        }
    }
}