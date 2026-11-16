package com.example.final_project.audio

import com.konovalov.vad.webrtc.VadWebRTC
import com.konovalov.vad.webrtc.config.FrameSize
import com.konovalov.vad.webrtc.config.Mode
import com.konovalov.vad.webrtc.config.SampleRate
import java.io.Closeable

// Each recording gets its own detector, so detection history is not shared between attempts.
class SpeechDetector(sampleRate: Int) : Closeable {

    private val detector = VadWebRTC(
        sampleRate = when (sampleRate) {
            16_000 -> SampleRate.SAMPLE_RATE_16K
            48_000 -> SampleRate.SAMPLE_RATE_48K
            else -> error("Unsupported VAD sample rate: $sampleRate")
        },
        frameSize = when (sampleRate) {
            16_000 -> FrameSize.FRAME_SIZE_320
            48_000 -> FrameSize.FRAME_SIZE_960
            else -> error("Unsupported VAD sample rate: $sampleRate")
        },
        mode = Mode.valueOf(SpeechSettings.vadMode),
        speechDurationMs = SpeechSettings.vadSpeechDurationMs,
        silenceDurationMs = SpeechSettings.vadSilenceDurationMs
    )

    fun isSpeech(frame: ShortArray): Boolean {
        // The detector examines the original samples without changing their amplitude.
        return detector.isSpeech(frame)
    }

    override fun close() {
        detector.close()
    }
}