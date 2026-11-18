package com.example.final_project.data.model

import java.time.Instant
import java.time.OffsetDateTime

// These values come from saved session snapshots, not today's editable plan.
data class SavedPracticeSession(
    val id: String,
    val patientId: String,
    val startedAt: String,
    val practiceDate: String,
    val zoneId: String,
    val durationSeconds: Int,
    val practicedPhrases: Int,
    val phraseCount: Int,
    val targetDbfs: Double?,
    val meanVoiceLevelDbfs: Double?,
    val speakingTimeMeetingTargetPercent: Int?,
    val targetsMet: Int?,
    val status: String
)

data class SavedPracticeAttempt(
    val id: String,
    val phraseIndex: Int,
    val phrase: String,
    val number: Int,
    val levelDbfs: Double?,
    val targetDbfs: Double,
    val retainedMs: Int,
    val outcome: String,
    val transcript: String?,
    val recognitionStatus: String
)

data class DailyPracticeProgress(
    val date: String,
    val goal: Int,
    val practicedPhrases: Int,
    val targetsMet: Int
)

// Supabase returns explicit offsets such as +00:00. Parse the offset first:
// Android's desugared Instant.parse does not accept all of these representations.
object PracticeTimestamps {
    fun instant(value: String): Instant = OffsetDateTime.parse(value).toInstant()
}

object PracticeStatistics {
    // Equal weight per valid session; this is not a pooled mean of audio frames.
    fun recentSessionMean(sessions: List<SavedPracticeSession>): Double? {
        val levels = sessions.sortedByDescending { PracticeTimestamps.instant(it.startedAt) }
            .mapNotNull { it.meanVoiceLevelDbfs?.takeIf(Double::isFinite) }
            .take(7)
        return if (levels.isEmpty()) null else levels.average()
    }
}
