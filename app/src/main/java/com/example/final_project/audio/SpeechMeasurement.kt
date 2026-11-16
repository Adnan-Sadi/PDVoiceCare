package com.example.final_project.audio

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

// All tunable measurement and timing settings live here.
object SpeechSettings {
    // Length of one analysis frame in milliseconds; setup and practice use the same size.
    const val frameMs = 20
    // Capture this much quiet audio before asking for the setup phrase.
    const val quietMs = 2_000
    // Need this much audio above the room cutoff before reporting a level.
    const val minimumRetainedMs = 200
    // Room suitability margin only. this check still reject a background level too close to the silence noise level.
    // VAD chooses which speech frames are scored.
    const val noiseMarginDb = 10.0
    // Keep silence finite when taking log10; this gives a floor of -120 dBFS.
    const val rmsFloor = 0.000001
    // Stop an attempt after 30 seconds if the user has not tapped I'm done.
    const val maximumAttemptMs = 30_000
    // Leave a short gap after TTS so the speaker's last sound is not measured.
    const val promptTailMs = 300L
    // Allow time for the recorded audio and its segment results to be processed.
    const val recognitionTimeoutMs = 10_000L
    // One first attempt plus two retries for each phrase.
    const val maximumAttempts = 3
    // Reference starting value. The running app reads the patient's target from Supabase.
    const val defaultTargetDbfs = -30.0

    // Try 16 kHz first, then common alternatives supported by the handset.
    val sampleRates = listOf(16_000, 48_000)

    // Start with a less aggressive mode so soft speech has a chance to be detected.
    const val vadMode = "NORMAL"

    // Do not add extra smoothing that labels long pauses as speech.
    // The separate minimumRetainedMs requirement still applies.
    const val vadSpeechDurationMs = 0
    const val vadSilenceDurationMs = 0

    // Reference phrases for tests; practice displays the phrases fetched in the patient plan.
    val phrases = listOf(
        "Good morning. It is nice to see you.",
        "I would like a glass of water.",
        "Please give me a moment.",
        "I am ready to start my day.",
        "Thank you for spending time with me."
    )
}

data class SpeechReading(
    // Unrounded median of retained frames. Null means there was not enough usable audio.
    val levelDbfs: Double?,
    // Number of complete frames at or above the room cutoff.
    val retainedFrames: Int,
    // All complete frames, including background and silence.
    val totalFrames: Int,
    // Retained frames that also meet the patient's speaking target.
    val framesMeetingTarget: Int,
    // Sum of retained frame levels; used for the session's mean frame level.
    val retainedLevelSum: Double,
    // Frame levels in capture order, saved for later inspection.
    val frameLevels: List<Double>,
    // One decision per recorded frame. Empty for older level-gate readings.
    val speechFrames: List<Boolean> = emptyList()
) {
    // Convert the retained frame count into milliseconds.
    val retainedMs: Int
        get() = retainedFrames * SpeechSettings.frameMs
}

object SpeechMeasurement {

    // PCM16 full scale is 32768. Remove each frame's DC offset before RMS.
    // samples holds one complete PCM16 frame, before any per-recording scaling.
    fun frameDbfs(samples: ShortArray): Double {
        require(samples.isNotEmpty())

        // Divide by the fixed PCM16 full scale, then find the frame's constant offset.
        val mean = samples.sumOf {
            it.toDouble() / 32768.0
        } / samples.size

        // Average the squared distance from that offset to calculate RMS.
        val power = samples.sumOf {
            val centered = it.toDouble() / 32768.0 - mean
            centered * centered
        } / samples.size

        return 20.0 * log10(
            max(sqrt(power), SpeechSettings.rmsFloor)
        )
    }

    fun median(values: List<Double>): Double {
        require(values.isNotEmpty())

        // Sort a copy so the original frame order stays available for saving.
        val sorted = values.sorted()
        val middle = sorted.size / 2

        return if (sorted.size % 2 == 0) {
            (sorted[middle - 1] + sorted[middle]) / 2.0
        } else {
            sorted[middle]
        }
    }

    fun score(
        // One dBFS value per complete frame from this recording.
        levels: List<Double>,
        // Room background plus the configured margin; frames below it are ignored.
        cutoffDbfs: Double,
        targetDbfs: Double
    ): SpeechReading {
        require(cutoffDbfs.isFinite() && targetDbfs.isFinite())

        // This is a quiet-room level gate, not a speech classifier; other loud sounds can pass it.
        val retained = levels.filter {
            it.isFinite() && it >= cutoffDbfs
        }

        // A very short sound should produce a missing reading rather than a misleading score.
        val usable =
            retained.size * SpeechSettings.frameMs >=
                    SpeechSettings.minimumRetainedMs

        return SpeechReading(
            levelDbfs = if (usable) median(retained) else null,
            retainedFrames = retained.size,
            totalFrames = levels.size,
            framesMeetingTarget = retained.count {
                it >= targetDbfs
            },
            retainedLevelSum = retained.sum(),
            frameLevels = levels.toList()
        )
    }

    // Check missing or quiet audio before word matching so feedback uses that priority.
    fun outcome(
        levelDbfs: Double?,
        targetDbfs: Double,
        wordsMatch: Boolean?
    ): String = when {
        levelDbfs == null -> "no_reading"
        levelDbfs < targetDbfs -> "below_target"
        wordsMatch == false -> "words_missing"
        else -> "target_reached"
    }

    fun roomIsUsable(
        backgroundDbfs: Double,
        targetDbfs: Double
    ): Boolean {
        return backgroundDbfs + SpeechSettings.noiseMarginDb <
                targetDbfs
    }

    fun scoreSpeech(
        levels: List<Double>,
        speechFrames: List<Boolean>,
        targetDbfs: Double
    ): SpeechReading {
        require(levels.size == speechFrames.size)
        require(targetDbfs.isFinite())

        // Select speech independently of the patient's target or the room margin.
        val retained = levels.filterIndexed { index, level ->
            speechFrames[index] && level.isFinite()
        }

        val usable =
            retained.size * SpeechSettings.frameMs >=
                    SpeechSettings.minimumRetainedMs

        return SpeechReading(
            levelDbfs = if (usable) median(retained) else null,
            retainedFrames = retained.size,
            totalFrames = levels.size,
            framesMeetingTarget = retained.count { it >= targetDbfs },
            retainedLevelSum = retained.sum(),
            frameLevels = levels.toList(),
            speechFrames = speechFrames.toList()
        )
    }
}

// Compare word counts, allowing punctuation, capitalization, and extra words.
// Repeated words in the prompt must occur at least that many times.
object PhraseMatcher {

    // Expand common contractions, then count each word without punctuation or case differences.
    private fun words(text: String): Map<String, Int> {
        val normalized = text.lowercase(java.util.Locale.US)
            .replace(Regex("\\bi['’]m\\b"), "i am")
            .replace(Regex("\\bit['’]s\\b"), "it is")
            .replace(Regex("\\bi['’]d\\b"), "i would")

        return Regex("[a-z0-9]+")
            .findAll(normalized)
            .map { it.value }
            .groupingBy { it }
            .eachCount()
    }

    fun matches(
        phrase: String,
        transcript: String
    ): Boolean {
        val expected = words(phrase)
        // Extra words are allowed, but repeated prompt words still need enough occurrences.
        val actual = words(transcript)

        return expected.isNotEmpty() &&
                expected.all { (word, count) ->
                    (actual[word] ?: 0) >= count
                }
    }
}