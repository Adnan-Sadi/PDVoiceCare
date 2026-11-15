package com.example.final_project.audio

import com.example.final_project.data.model.PracticeAttempt
import com.example.final_project.data.model.PracticeSession
import org.junit.Assert.*
import org.junit.Test

class PracticeSessionTest {

    private fun attempt(
        // Zero-based phrase position used by the app model.
        index: Int,
        // One-based attempt number for this phrase.
        number: Int,
        // Null builds a missing reading; a number builds enough retained frames for a usable score.
        level: Double?
    ): PracticeAttempt {
        val reading = if (level == null) {
            SpeechMeasurement.score(
                List(20) { -70.0 },
                -64.0,
                -30.0
            )
        } else {
            SpeechMeasurement.score(
                List(10) { level },
                -64.0,
                -30.0
            )
        }

        return PracticeAttempt(
            id = index.toString() + "-" + number,
            phraseIndex = index,
            phrase = "Phrase " + index,
            number = number,
            recordedAt = "2026-11-14T12:00:00Z",
            reading = reading,
            targetDbfs = -30.0,
            transcript = null,
            wordsMatch = null,
            recognitionStatus = "unavailable",
            outcome = if (level == null) {
                "no_reading"
            } else if (level < -30.0) {
                "below_target"
            } else {
                "target_reached"
            }
        )
    }

    private fun session(
        // Finished attempt records used to test summary counts without opening a microphone.
        attempts: List<PracticeAttempt>
    ) = PracticeSession(
        id = "id",
        patientId = "patient",
        practiceDate = "2026-11-14",
        zoneId = "America/Chicago",
        startedAt = "2026-11-14T12:00:00Z",
        endedAt = "2026-11-14T12:01:00Z",
        durationSeconds = 60,
        targetDbfs = -30.0,
        dailyGoal = 5,
        phrases = SpeechSettings.phrases,
        backgroundDbfs = -70.0,
        cutoffDbfs = -64.0,
        inputInfo = "{}",
        attempts = attempts,
        completed = true
    )

    @Test
    fun retriesCountOnePhraseAndSuccessfulRetryCountsOneTarget() {
        val result = session(
            listOf(
                attempt(0, 1, -35.0),
                attempt(0, 2, -28.0)
            )
        )

        assertEquals(1, result.practicedPhrases)
        assertEquals(1, result.targetsMet)
    }

    @Test
    fun silenceDoesNotCompleteADailyPhraseGoal() {
        val result = session(
            listOf(
                attempt(0, 1, null),
                attempt(0, 2, null)
            )
        )

        assertEquals(0, result.practicedPhrases)
        assertEquals(0, result.targetsMet)
    }

    @Test
    fun belowTargetReadingStillCountsAsPracticeWithoutRoundingUp() {
        val result = session(
            listOf(
                attempt(0, 1, -30.04),
                attempt(1, 1, -31.0)
            )
        )

        assertEquals(2, result.practicedPhrases)
        assertEquals(0, result.targetsMet)
    }

    @Test
    // Quiet audio takes priority over missing words, while unavailable word checking is not a failure.
    fun feedbackPrioritizesLevelOverWordFailure() {
        assertEquals(
            "below_target",
            SpeechMeasurement.outcome(
                -35.0,
                -30.0,
                false
            )
        )

        assertEquals(
            "words_missing",
            SpeechMeasurement.outcome(
                -28.0,
                -30.0,
                false
            )
        )

        assertEquals(
            "target_reached",
            SpeechMeasurement.outcome(
                -28.0,
                -30.0,
                null
            )
        )

        assertEquals(
            "no_reading",
            SpeechMeasurement.outcome(
                null,
                -30.0,
                false
            )
        )
    }

    @Test
    fun everydayContractionsAreAccepted() {
        assertTrue(
            PhraseMatcher.matches(
                "I am ready to start my day.",
                "I'm ready to start my day"
            )
        )

        assertTrue(
            PhraseMatcher.matches(
                "I would like a glass of water.",
                "I'd like a glass of water"
            )
        )
    }
}