package com.example.final_project.data.model

import com.example.final_project.audio.SpeechReading

data class PracticePlan(
    val patientId: String,
    val targetDbfs: Double,
    val dailyGoal: Int,
    val phrases: List<String>
)

data class PracticeAttempt(
    val id: String,
    val phraseIndex: Int,
    val phrase: String,
    val number: Int,
    val recordedAt: String,
    val reading: SpeechReading,
    val targetDbfs: Double,
    val transcript: String?,
    val wordsMatch: Boolean?,
    val recognitionStatus: String,
    val outcome: String
)

data class PracticeSession(
    val id: String,
    val patientId: String,
    val practiceDate: String,
    val zoneId: String,
    val startedAt: String,
    val endedAt: String,
    val durationSeconds: Int,
    val targetDbfs: Double,
    val dailyGoal: Int,
    val phrases: List<String>,
    val backgroundDbfs: Double,
    val cutoffDbfs: Double,
    val inputInfo: String,
    val attempts: List<PracticeAttempt>,
    val completed: Boolean
) {
    val practicedPhrases: Int
        get() = attempts
            .filter { it.reading.levelDbfs != null }
            .map { it.phraseIndex }
            .distinct()
            .size

    // Each phrase counts at most once, even if it was retried.
    val targetsMet: Int
        get() = attempts
            .filter { attempt ->
                attempt.reading.levelDbfs?.let { level ->
                    level >= attempt.targetDbfs
                } == true
            }
            .map { it.phraseIndex }
            .distinct()
            .size
}