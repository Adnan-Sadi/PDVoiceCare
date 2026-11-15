package com.example.final_project.ui.practice

import androidx.lifecycle.ViewModel
import com.example.final_project.data.demo.DemoContent

class PracticeViewModel : ViewModel() {

    enum class Phase {
        ATTEMPT,
        RETRY,
        ACCEPTED,
        SUMMARY
    }

    var patientId: String = ""
        private set

    var phase = Phase.ATTEMPT
        private set

    var phraseIndex = 0
        private set

    var attempt = 1
        private set

    var paused = false
        private set

    var textSizeSp = 30f
        private set

    var spokenFeedback = false

    // Accepted levels describe each phrase's final accepted attempt.
    var acceptedLevels: List<Int> = emptyList()
        private set

    // This list includes unsuccessful attempts as well as accepted ones.
    var attemptLevels: List<Int> = emptyList()
        private set

    val levelDbfs: Int
        get() = when {
            phraseIndex == 0 && attempt == 1 -> -36
            phraseIndex == 0 && attempt == 2 -> -33
            else -> -27
        }

    val targetReached: Boolean
        get() = levelDbfs >= DemoContent.thresholdDbfs

    val finalTargetsMet: Int
        get() = acceptedLevels.count { it >= DemoContent.thresholdDbfs }

    fun bind(patientId: String): Boolean {
        if (this.patientId.isEmpty()) {
            this.patientId = patientId
        }

        // A retained run must never be displayed as another patient's run.
        return this.patientId == patientId
    }

    fun resizeText(change: Float) {
        textSizeSp = (textSizeSp + change).coerceIn(24f, 40f)
    }

    fun togglePause() {
        if (phase != Phase.SUMMARY) {
            paused = !paused
        }
    }

    fun evaluate(): Boolean {
        if (paused || phase != Phase.ATTEMPT) return false

        // Changing phase immediately prevents a second evaluation of this attempt.
        attemptLevels = attemptLevels + levelDbfs

        if (targetReached) {
            acceptCurrentPhrase()
        } else {
            phase = Phase.RETRY
        }

        return true
    }

    fun tryAgain(): Boolean {
        if (paused || phase != Phase.RETRY) return false

        attempt += 1
        phase = Phase.ATTEMPT
        return true
    }

    fun continueAnyway(): Boolean {
        if (paused || phase != Phase.RETRY) return false

        // Accept the phrase while keeping its below-target result.
        acceptCurrentPhrase()
        return true
    }

    private fun acceptCurrentPhrase() {
        acceptedLevels = acceptedLevels + levelDbfs
        phase = Phase.ACCEPTED
    }

    fun next(): Boolean {
        if (paused || phase != Phase.ACCEPTED) return false

        if (acceptedLevels.size == DemoContent.phraseGoal) {
            finish()
        } else {
            phraseIndex += 1
            attempt = 1
            phase = Phase.ATTEMPT
        }

        return true
    }

    fun end(): Boolean {
        if (phase == Phase.SUMMARY) return false

        // Once all five phrases are accepted, use Finish practice instead.
        if (acceptedLevels.size == DemoContent.phraseGoal) return false

        finish()
        return true
    }

    private fun finish() {
        DemoContent.saveRun(patientId, acceptedLevels, attemptLevels)
        paused = false
        phase = Phase.SUMMARY
    }

    fun restart() {
        DemoContent.clearToday(patientId)
        phraseIndex = 0
        attempt = 1
        paused = false
        acceptedLevels = emptyList()
        attemptLevels = emptyList()
        phase = Phase.ATTEMPT

        // Keep the user's reading-size and narration preferences.
    }
}