package com.example.final_project

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.final_project.data.model.PracticeStatistics
import com.example.final_project.data.model.PracticeTimestamps
import com.example.final_project.data.model.SavedPracticeSession
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

// Run on Android: desktop java.time can accept timestamps that the desugared
// Android Instant.parse implementation rejects.
@RunWith(AndroidJUnit4::class)
class SupabaseTimestampTest {
    @Test
    fun databaseTimestampsAcceptExplicitOffsetsOnAndroid() {
        val expected = 1_794_761_369_909L
        listOf(
            "2026-11-15T16:49:29.909+00:00",
            "2026-11-15T16:49:29.909Z",
            "2026-11-15T18:49:29.909+02:00",
            "2026-11-15T11:19:29.909-05:30",
            "2026-11-15T16:49:29.909000+00:00"
        ).forEach { timestamp ->
            assertEquals(timestamp, expected, PracticeTimestamps.instant(timestamp).toEpochMilli())
        }
    }

    @Test
    fun recentAverageAcceptsTheDatabaseTimestampFormatOnAndroid() {
        val sessions = (1..8).map { day ->
            SavedPracticeSession(
                id = day.toString(),
                patientId = "patient",
                startedAt = "2026-11-${day.toString().padStart(2, '0')}T16:49:29.909+00:00",
                practiceDate = "2026-11-${day.toString().padStart(2, '0')}",
                zoneId = "UTC",
                durationSeconds = 60,
                practicedPhrases = 3,
                phraseCount = 3,
                targetDbfs = -35.0,
                meanVoiceLevelDbfs = -day * 10.0,
                speakingTimeMeetingTargetPercent = null,
                targetsMet = null,
                status = "completed"
            )
        }
        assertEquals(-50.0, requireNotNull(PracticeStatistics.recentSessionMean(sessions)), 0.0)
    }
}
