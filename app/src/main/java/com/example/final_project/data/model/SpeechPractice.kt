package com.example.final_project.data.model

import com.example.final_project.audio.SpeechReading

// Values fetched from practice_plans before starting the microphone check.
data class PracticePlan(
    // Supabase profile UUID of the patient this plan belongs to.
    val patientId: String,
    // Assigned speaking target; calibration does not change it.
    val targetDbfs: Double,
    // Number of different phrases needed for the daily goal.
    val dailyGoal: Int,
    // Ordered phrases from the patient's plan.
    val phrases: List<String>,
    // Used to detect another clinician saving changes while this editor was open.
    val updatedAt: String? = null
) {
    fun validate() {
        require(phrases.size in 1..maximumPhrases) {
            "Choose between 1 and $maximumPhrases phrases."
        }
        require(dailyGoal == phrases.size) {
            "The daily goal must match the phrase count."
        }
        require(phrases.all { it.isNotBlank() && it.length <= maximumPhraseLength }) {
            "Each phrase must contain 1–$maximumPhraseLength characters."
        }
        require(phrases.map { it.trim().lowercase(java.util.Locale.ROOT) }.distinct().size == phrases.size) {
            "Use different text for each phrase."
        }
        require(targetDbfs.isFinite() && targetDbfs in -120.0..0.0) {
            "Enter a target between -120 and 0 dBFS."
        }
    }

    companion object {
        const val maximumPhrases = 20
        const val maximumPhraseLength = 500
    }
}

// One finished microphone measurement, with word-check results added when available.
data class PracticeAttempt(
    // Attempt UUID stays the same when optional recognition updates this result.
    val id: String,
    // Position in the plan, starting at zero. The database uses positions starting at one.
    val phraseIndex: Int,
    // Copy the actual text so later plan edits do not rewrite this attempt.
    val phrase: String,
    // Attempt number starts at one and stops after the configured retry limit.
    val number: Int,
    // UTC time when recording for this attempt starts.
    val recordedAt: String,
    // Measured level, frame counts, and frame history from this attempt.
    val reading: SpeechReading,
    // Target used for this attempt, kept with the result for later comparison.
    val targetDbfs: Double,
    // Recognized text when the installed offline recognizer returns a result.
    val transcript: String?,
    // Null means words were not checked; it does not mean the phrase was wrong.
    val wordsMatch: Boolean?,
    // Explains whether recognition was checked, unavailable, timed out, or not run.
    val recognitionStatus: String,
    // Feedback category based only on the measured speech level.
    val outcome: String
)

// Snapshot sent to Supabase when practice finishes or is ended early.
data class PracticeSession(
    // Session UUID is reused on upload retries to avoid duplicate records.
    val id: String,
    // Owner of the session; uploads must use this same signed-in account.
    val patientId: String,
    // Local calendar date when practice begins, used to group the daily goal.
    val practiceDate: String,
    // Time zone captured at the start so stored timestamps can be displayed consistently.
    val zoneId: String,
    // UTC start time after setup, when Begin practice is tapped.
    val startedAt: String,
    // UTC time when the run finishes or the user chooses End practice.
    val endedAt: String,
    // Time spent in the active practice flow, excluding pauses.
    val durationSeconds: Int,
    // Plan target frozen for this run, even if the care plan changes afterward.
    val targetDbfs: Double,
    // Daily phrase goal copied from the plan used for this run.
    val dailyGoal: Int,
    // Full ordered phrase list used during this run.
    val phrases: List<String>,
    // Median level of the quiet setup frames.
    val backgroundDbfs: Double,
    // Background plus margin; used only for room suitability.
    val cutoffDbfs: Double,
    // JSON describing the phone, recording format, and measurement settings.
    val inputInfo: String,
    // Finished attempts only; cancelled partial recordings are not included.
    val attempts: List<PracticeAttempt>,
    // True when the user reaches the end of the assigned phrase list.
    // The daily goal still depends on how many phrases have usable readings.
    val completed: Boolean,
    // Offline motion classification only; raw acceleration is never part of a saved session.
    val tremorAnalysis: TremorAnalysis? = null
) {
    // Count a phrase once when at least one of its attempts has a usable reading.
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