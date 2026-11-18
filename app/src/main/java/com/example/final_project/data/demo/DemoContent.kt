package com.example.final_project.data.demo

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

// Keep practice data separate from accounts and passwords.
object DemoContent {

    const val today = "2026-11-04"
    const val phraseGoal = 5

    // This arbitrary value is only used by the demonstration.
    // It is not a therapeutic recommendation.
    const val thresholdDbfs = -30

    val phrases: List<String> = listOf(
        "Good morning. It is nice to see you.",
        "I would like a glass of water.",
        "Please give me a moment.",
        "I am ready to start my day.",
        "Thank you for spending time with me."
    )

    // Motion results for demonstration purpose, not actual values
    data class MotionResult(
        val possiblePattern: Boolean,
        val dominantFrequencyHz: Double? = null,
        val holdingContext: String =
            "Phone held in hand during vocal practice."
    )

    data class SessionRecord(
        val date: String,
        val hour: Int,
        val minute: Int,
        val practicedPhrases: Int,
        val durationSeconds: Int,
        val meanVoiceLevelDbfs: Double?,
        val speakingTimeMeetingTargetPercent: Int?,
        val finalTargetsMet: Int? = null,
        val attempts: Int? = null,
        val simulated: Boolean = false,
        val motion: MotionResult? = null,
        val phraseCount: Int = phraseGoal,
        val assignedTargetDbfs: Double? = null,
        val databaseId: String? = null
    ) {
        val goalCompleted: Boolean
            get() = practicedPhrases >= phraseCount

        // This ID stays the same whenever the same fixture is displayed.
        // Session lookup also checks the patient ID.
        val id: String
            get() = databaseId ?: "$date-$hour-$minute"
    }

    data class FeedbackNote(
        val date: String,
        val hour: Int,
        val minute: Int,
        val authorId: String,
        val message: String
    )

    private val historyByPatient: Map<String, List<SessionRecord>> = mapOf(
        "patient_001" to listOf(
            SessionRecord("2026-11-03", 10, 15, 5, 120, -27.0, 80,
                motion = MotionResult(
                    possiblePattern = true,
                    dominantFrequencyHz = 5.0
                )
            ),
            SessionRecord("2026-11-02", 10, 30, 4, 95, -28.0, 65),
            SessionRecord("2026-10-30", 10, 10, 5, 130, -29.0, 60),
            SessionRecord("2026-10-29", 10, 20, 5, 125, -30.0, 50),
            SessionRecord("2026-10-28", 10, 15, 5, 135, -31.0, 45)
        ),
        // This patient has a separate initial state.
        "patient_002" to listOf(
            SessionRecord(
                "2026-11-03", 11, 0, 3, 100, -32.0, 45,
                motion = MotionResult(possiblePattern = false)
            )
        )
    )

    private val notesByPatient: Map<String, List<FeedbackNote>> = mapOf(
        "patient_001" to listOf(
            FeedbackNote(
                "2026-11-03",
                15,
                0,
                "clinician_001",
                "Good work completing all five phrases. " +
                        "Keep taking your time between phrases."
            ),
            FeedbackNote(
                "2026-11-02",
                14,
                0,
                "clinician_001",
                "Thank you for practicing today. " +
                        "You can pause and continue when you feel ready."
            ),
            FeedbackNote(
                "2026-10-30",
                16,
                0,
                "clinician_001",
                "Your plan is five short phrases on each weekday. " +
                        "Use ‘Hear phrase’ whenever it helps."
            )
        ),
        "patient_002" to listOf(
            FeedbackNote(
                "2026-11-03",
                15,
                15,
                "clinician_001",
                "Thank you for practicing. Continue with short phrases " +
                        "and pause whenever you need."
            )
        )
    )

    // Each patient's latest finished run is stored under that patient's ID.
    // These overrides disappear when the app process restarts.
    private val todayByPatient = mutableMapOf<String, SessionRecord>()

    fun history(patientId: String): List<SessionRecord> {
        return historyByPatient[patientId].orEmpty()
    }

    fun feedback(patientId: String): List<FeedbackNote> {
        return notesByPatient[patientId].orEmpty()
    }

    fun todayRecord(patientId: String): SessionRecord? {
        return todayByPatient[patientId]
    }

    fun sessions(patientId: String): List<SessionRecord> {
        return (listOfNotNull(todayRecord(patientId)) + history(patientId))
            .sortedByDescending { it.date }
    }

    fun session(patientId: String, sessionId: String?): SessionRecord? {
        // Older links without a session ID open the latest historical session.
        if (sessionId == null) {
            return history(patientId).firstOrNull()
        }

        // Never search another patient's records or substitute an unrelated session.
        return sessions(patientId).firstOrNull { it.id == sessionId }
    }

    fun completedToday(patientId: String): Int {
        return todayRecord(patientId)?.practicedPhrases ?: 0
    }

    fun completedWeekdays(patientId: String): Int {
        return sessions(patientId).count {
            it.date in "2026-11-02".."2026-11-06" &&
                    it.date <= today &&
                    it.goalCompleted
        }
    }

    fun saveRun(
        patientId: String,
        acceptedLevels: List<Int>,
        attemptLevels: List<Int>
    ) {
        // Each evaluated attempt represents 20 seconds of simulated speaking.
        // Target percentage uses that simulated speaking time, not phrase completion.
        val targetPercent = if (attemptLevels.isEmpty()) {
            null
        } else {
            attemptLevels.count { it >= thresholdDbfs } * 100 /
                    attemptLevels.size
        }

        todayByPatient[patientId] = SessionRecord(
            date = today,
            hour = 11,
            minute = 0,
            practicedPhrases = acceptedLevels.size,
            durationSeconds = attemptLevels.size * 20,
            meanVoiceLevelDbfs = attemptLevels.takeIf { it.isNotEmpty() }
                ?.average(),
            speakingTimeMeetingTargetPercent = targetPercent,
            finalTargetsMet = acceptedLevels.count { it >= thresholdDbfs },
            attempts = attemptLevels.size,
            simulated = true
        )
    }

    fun clearToday(patientId: String) {
        // Restarting one demo does not change another patient or historical data.
        todayByPatient.remove(patientId)
    }

    // Calendar and SimpleDateFormat work on minSdk 24 without another dependency.
    fun millis(date: String): Long {
        val parts = date.split("-").map { it.toInt() }

        return Calendar.getInstance().apply {
            clear()
            // Noon avoids date changes around local daylight-saving transitions.
            set(parts[0], parts[1] - 1, parts[2], 12, 0, 0)
        }.timeInMillis
    }

    fun dateKey(year: Int, month: Int, day: Int): String {
        // CalendarView gives us a zero-based month.
        return String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, day)
    }

    fun dateLabel(date: String, full: Boolean = false): String {
        val pattern = if (full) "EEEE, MMMM d, yyyy" else "MMM d, yyyy"
        return SimpleDateFormat(pattern, Locale.US).format(millis(date))
    }

    fun timeLabel(date: String, hour: Int, minute: Int): String {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = millis(date)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
        }

        return SimpleDateFormat("h:mm a", Locale.US).format(calendar.time)
    }

    fun durationLabel(seconds: Int): String {
        return String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
    }

    fun status(record: SessionRecord): String {
        return when {
            record.goalCompleted -> "Goal completed"
            record.practicedPhrases == 0 -> "Practice ended early"
            else -> "Partially completed"
        }
    }

    fun recordDetails(record: SessionRecord): String {
        val durationTitle = if (record.simulated) {
            "Simulated duration"
        } else {
            "Duration"
        }

        return "${record.practicedPhrases} of ${record.phraseCount} phrases completed\n" +
                "$durationTitle: ${durationLabel(record.durationSeconds)}\n" +
                status(record)
    }

    fun daySummary(patientId: String, date: String): String {
        val details = when {
            date > today -> "Upcoming"
            date == today && todayRecord(patientId) == null ->
                "0 of $phraseGoal phrases completed\nNot started"

            else -> sessions(patientId).firstOrNull { it.date == date }
                ?.let { recordDetails(it) }
                ?: "No practice recorded"
        }

        return "${dateLabel(date)}\n$details"
    }
}