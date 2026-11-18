package com.example.final_project

import com.example.final_project.data.model.PracticePlan
import com.example.final_project.data.model.PracticeStatistics
import com.example.final_project.data.model.SavedPracticeSession
import org.junit.Assert.*
import org.junit.Test

class PracticePlanTest {
    private fun plan(count: Int) = PracticePlan(
        patientId = "patient", targetDbfs = -35.0,
        dailyGoal = count, phrases = List(count) { "Phrase $it" }
    )

    @Test
    fun singlePhraseAndMaximumPlansAreAccepted() {
        plan(1).validate()
        plan(PracticePlan.maximumPhrases).validate()
    }

    @Test
    fun invalidPlanCountsAndTargetsAreRejected() {
        listOf(
            plan(0), plan(PracticePlan.maximumPhrases + 1),
            plan(3).copy(dailyGoal = 5),
            plan(3).copy(targetDbfs = Double.NaN),
            plan(3).copy(targetDbfs = 0.1)
        ).forEach { candidate ->
            assertThrows(IllegalArgumentException::class.java) { candidate.validate() }
        }
    }

    @Test
    fun blankLongAndDuplicatePhrasesAreRejected() {
        listOf(
            listOf(" "),
            listOf("a".repeat(PracticePlan.maximumPhraseLength + 1)),
            listOf("Good morning", "  GOOD MORNING  ")
        ).forEach { phrases ->
            assertThrows(IllegalArgumentException::class.java) {
                plan(phrases.size).copy(phrases = phrases).validate()
            }
        }
    }

    private fun session(day: Int, level: Double?) = SavedPracticeSession(
        id = day.toString(), patientId = "patient",
        startedAt = "2026-11-${day.toString().padStart(2, '0')}T12:00:00Z",
        practiceDate = "2026-11-${day.toString().padStart(2, '0')}", zoneId = "UTC",
        durationSeconds = 60, practicedPhrases = 3, phraseCount = 3,
        targetDbfs = -35.0, meanVoiceLevelDbfs = level,
        speakingTimeMeetingTargetPercent = null, targetsMet = null, status = "completed"
    )

    @Test
    fun averageUsesLatestSevenValidSessionsInTimestampOrder() {
        val sessions = listOf(session(12, null), session(11, Double.NaN)) +
                (1..10).map { session(it, -it.toDouble()) }
        // Valid days 4–10 have levels -4 through -10.
        assertEquals(-7.0, requireNotNull(PracticeStatistics.recentSessionMean(sessions.shuffled())), 0.0)
    }

    @Test
    fun averageOrdersDifferentOffsetsByInstantRatherThanLocalClock() {
        val older = (1..6).map { session(it, -10.0) }
        val earlier = session(15, -70.0).copy(
            startedAt = "2026-11-15T18:49:29.909+02:00"
        )
        val later = session(15, -20.0).copy(
            startedAt = "2026-11-15T16:49:30.909+00:00"
        )
        // The oldest -10 reading is excluded; the two different offsets are retained.
        assertEquals(-20.0, requireNotNull(
            PracticeStatistics.recentSessionMean(older + earlier + later)
        ), 0.0)
    }

    @Test
    fun missingReadingsNeverBecomeFullScaleAudio() {
        assertNull(PracticeStatistics.recentSessionMean(emptyList()))
        assertNull(PracticeStatistics.recentSessionMean(listOf(session(1, null))))
        assertEquals(-34.0, requireNotNull(
            PracticeStatistics.recentSessionMean(listOf(session(1, null), session(2, -34.0)))
        ), 0.0)
    }
}
