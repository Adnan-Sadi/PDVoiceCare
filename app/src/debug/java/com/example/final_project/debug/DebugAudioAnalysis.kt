package com.example.final_project.debug

import com.example.final_project.audio.SpeechDetector
import com.example.final_project.audio.SpeechMeasurement
import com.example.final_project.audio.SpeechReading
import com.example.final_project.audio.SpeechSettings
import java.util.Locale
import kotlin.math.ceil

internal data class DebugFrame(
    val index: Int,
    val dbfs: Double,
    val speech: Boolean,
    // Only frameDbfs + isSpeech: excludes capture, PCM decoding, UI, logging and file I/O.
    val processingNs: Long
)

internal data class DebugAudioReport(
    val name: String,
    val sampleRate: Int,
    val frames: List<DebugFrame>,
    val reading: SpeechReading,
    val allFrameMedian: Double,
    val clippedSamples: Int,
    val omittedSamples: Int,
    val detectorInitNs: Long,
    val scoringNs: Long
) {
    fun percentileMs(fraction: Double): Double {
        val sorted = frames.map { it.processingNs }.sorted()
        return sorted[(ceil(sorted.size * fraction).toInt() - 1).coerceIn(sorted.indices)] / 1e6
    }

    fun describe(): String =
        "$name\nSample rate: $sampleRate Hz · ${frames.size} complete 20 ms frames\n" +
                "Speech level: ${number(reading.levelDbfs)} dBFS · speech: ${reading.retainedMs} ms\n" +
                "All-frame median: ${number(allFrameMedian)} dBFS\n" +
                "Full-scale samples: $clippedSamples · trailing samples omitted: $omittedSamples"
}

// Calls production routines directly. This harness does not duplicate or change their algorithms.
internal object DebugAudioAnalysis {
    fun analyze(name: String, audio: DebugPcm, checkCancelled: () -> Unit = {}): DebugAudioReport {
        val samplesPerFrame = audio.sampleRate * SpeechSettings.frameMs / 1000
        val count = audio.pcm.size / 2 / samplesPerFrame
        require(count > 0) { "At least one complete 20 ms frame is required." }
        val frame = ShortArray(samplesPerFrame)
        val rows = ArrayList<DebugFrame>(count)
        var clipped = 0
        val started = System.nanoTime()
        val detector = SpeechDetector(audio.sampleRate)
        val initialization = System.nanoTime() - started
        detector.use {
            repeat(count) { index ->
                checkCancelled()
                repeat(samplesPerFrame) { sample ->
                    val offset = (index * samplesPerFrame + sample) * 2
                    frame[sample] = ((audio.pcm[offset].toInt() and 255) or
                            (audio.pcm[offset + 1].toInt() shl 8)).toShort()
                    if (frame[sample] == Short.MIN_VALUE || frame[sample] == Short.MAX_VALUE) clipped++
                }
                // Time the same two functions called for each newly filled frame in PcmRecorder.
                val before = System.nanoTime()
                val level = SpeechMeasurement.frameDbfs(frame)
                val speech = detector.isSpeech(frame)
                val duration = System.nanoTime() - before
                rows += DebugFrame(index, level, speech, duration)
            }
        }
        val levels = rows.map { it.dbfs }
        val speech = rows.map { it.speech }
        val beforeScore = System.nanoTime()
        // A local fixed target affects only the "meeting target" count, never the measured level.
        val reading = SpeechMeasurement.scoreSpeech(levels, speech, SpeechSettings.defaultTargetDbfs)
        val scoring = System.nanoTime() - beforeScore
        return DebugAudioReport(name, audio.sampleRate, rows, reading,
            SpeechMeasurement.median(levels), clipped, audio.pcm.size / 2 % samplesPerFrame,
            initialization, scoring)
    }

}

internal fun number(value: Double?, digits: Int = 3): String =
    if (value == null || !value.isFinite()) "No reading"
    else String.format(Locale.US, "%.${digits}f", value)

