package com.example.final_project.audio

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

// All tunable measurement and timing settings live here.
object SpeechSettings {
    const val frameMs = 20
    const val quietMs = 2_000
    const val minimumRetainedMs = 200
    const val noiseMarginDb = 6.0
    const val rmsFloor = 0.000001
    const val maximumAttemptMs = 30_000
    const val promptTailMs = 300L
    const val recognitionTimeoutMs = 4_000L
    const val maximumAttempts = 3
    const val defaultTargetDbfs = -30.0

    val sampleRates = listOf(16_000, 48_000, 44_100)

    val phrases = listOf(
        "Good morning. It is nice to see you.",
        "I would like a glass of water.",
        "Please give me a moment.",
        "I am ready to start my day.",
        "Thank you for spending time with me."
    )
}

data class SpeechReading(
    val levelDbfs: Double?,
    val retainedFrames: Int,
    val totalFrames: Int,
    val framesMeetingTarget: Int,
    val retainedLevelSum: Double,
    val frameLevels: List<Double>
) {
    val retainedMs: Int
        get() = retainedFrames * SpeechSettings.frameMs
}

object SpeechMeasurement {

    // PCM16 full scale is 32768. Remove each frame's DC offset before RMS.
    fun frameDbfs(samples: ShortArray): Double {
        require(samples.isNotEmpty())

        val mean = samples.sumOf {
            it.toDouble() / 32768.0
        } / samples.size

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

        val sorted = values.sorted()
        val middle = sorted.size / 2

        return if (sorted.size % 2 == 0) {
            (sorted[middle - 1] + sorted[middle]) / 2.0
        } else {
            sorted[middle]
        }
    }

    fun score(
        levels: List<Double>,
        cutoffDbfs: Double,
        targetDbfs: Double
    ): SpeechReading {
        require(cutoffDbfs.isFinite() && targetDbfs.isFinite())

        val retained = levels.filter {
            it.isFinite() && it >= cutoffDbfs
        }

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
}

// Compare word counts, allowing punctuation, capitalization, and extra words.
// Repeated words in the prompt must occur at least that many times.
object PhraseMatcher {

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
        val actual = words(transcript)

        return expected.isNotEmpty() &&
                expected.all { (word, count) ->
                    (actual[word] ?: 0) >= count
                }
    }
}