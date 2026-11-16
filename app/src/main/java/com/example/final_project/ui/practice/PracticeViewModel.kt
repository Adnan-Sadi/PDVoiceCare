package com.example.final_project.ui.practice

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.final_project.MHealthApplication
import com.example.final_project.audio.OfflinePhraseRecognizer
import com.example.final_project.audio.PcmRecorder
import com.example.final_project.audio.PhraseMatcher
import com.example.final_project.audio.SpeechMeasurement
import com.example.final_project.audio.SpeechSettings
import com.example.final_project.audio.WordReading
import com.example.final_project.data.model.PracticeAttempt
import com.example.final_project.data.model.PracticePlan
import com.example.final_project.data.model.PracticeSession
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The fragment uses these stages to decide which practice controls to show.
enum class PracticePhase {
    LOADING,
    SETUP,
    QUIET,
    CHECK,
    READY,
    ATTEMPT,
    RESULT,
    SUMMARY,
    ERROR
}

// Screen values only. Temporary PCM stays in the recorder/recognizer and is never stored here.
data class PracticeUiState(
    // Current stage, from loading the plan through setup, recording, and summary.
    val phase: PracticePhase = PracticePhase.LOADING,
    // Plan fetched before setup; null until loading succeeds.
    val plan: PracticePlan? = null,
    // A paused run needs an explicit resume before recording continues.
    val paused: Boolean = false,
    // True while the current microphone capture is running.
    val listening: Boolean = false,
    // Optional word checking is still pending, so retry/continue must wait.
    val busy: Boolean = false,
    // Current phrase position in the plan, starting at zero.
    val phraseIndex: Int = 0,
    // Current attempt number for this phrase, starting at one.
    val attempt: Int = 1,
    // Remaining whole seconds shown during the quiet-room check.
    val countdown: Int = 2,
    // Latest frame shown by the meter; this is not the final median score.
    val liveLevel: Double? = null,
    // Unrounded score for the finished attempt, or null for insufficient usable audio.
    val resultLevel: Double? = null,
    // Instruction or feedback shown for the current stage.
    val message: String = "",
    // Finished measurements from this run; optional word results update the same attempt ID.
    val attempts: List<PracticeAttempt> = emptyList(),
    // Patient's phrase-text size, bounded by the Smaller/Larger text controls.
    val textSizeSp: Float = 30f,
    // Whether completed-attempt feedback should also be read aloud.
    val spokenFeedback: Boolean = false,
    // Prevents another save request while the current queue/write/upload is running.
    val saving: Boolean = false,
    // Upload status displayed in the summary.
    val saveMessage: String = ""
)

class PracticeViewModel(
    application: Application
) : AndroidViewModel(application) {

    private val repository =
        (application as MHealthApplication).speechRepository

    private val recorder = PcmRecorder(application)
    private val recognizer = OfflinePhraseRecognizer(application)

    private val mutableState =
        MutableStateFlow(PracticeUiState())

    // Expose a read-only stream; the fragment should request actions instead of changing state itself.
    val state = mutableState.asStateFlow()

    // Bind this retained ViewModel to one account so its results cannot appear under another user.
    var patientId: String = ""
        private set

    // Current room-check or phrase-recording task, including its optional word check.
    private var captureJob: Job? = null
    // Changes whenever capture is cancelled; old callbacks must match this value before updating the UI.
    private var operation = 0
    // Quiet-room median for this run. It sets the retention cutoff, not the speaking target.
    private var backgroundDbfs: Double? = null
    // Recording format and settings captured during setup, saved with the session.
    private var inputInfo = "{}"
    // Created after Begin practice. Reuse it on upload retries.
    private var sessionId: String? = null
    // UTC start time of practice, excluding the microphone setup.
    private var startedAt: String? = null
    // Local date when practice starts; the daily goal uses this date even if the run crosses midnight.
    private var practiceDate = ""
    // Time zone captured with the local date so history can use the original recording context.
    private var zoneId = ""
    // Monotonic start time of the current active stretch, in milliseconds.
    private var activeSince: Long? = null
    // Accumulated active time before the current stretch; pauses are left out.
    private var activeMs = 0L
    // Frozen summary reused by Retry save; do not rebuild it with a different end time.
    private var finalSession: PracticeSession? = null

    fun bind(id: String): Boolean {
        if (patientId.isEmpty()) {
            patientId = id
            loadPlan()
        }

        // A retained run must never be displayed as another patient's run.
        return patientId == id
    }

    // An active run keeps its original plan so later edits cannot change targets midway through it.
    fun loadPlan() {
        if (sessionId != null) return

        mutableState.value = mutableState.value.copy(
            phase = PracticePhase.LOADING
        )

        viewModelScope.launch {
            try {
                try {
                    repository.retryPending(patientId)
                } catch (exception: CancellationException) {
                    throw exception
                } catch (_: Exception) {
                    // Pending saves remain on disk and can be retried after this run.
                }

                val plan = repository.loadPlan(patientId)

                mutableState.value = mutableState.value.copy(
                    phase = PracticePhase.SETUP,
                    plan = plan,
                    message = "",
                    paused = false
                )
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                mutableState.value = mutableState.value.copy(
                    phase = PracticePhase.ERROR,
                    message = "Your practice plan could not be loaded. " +
                            "Check your connection and try again."
                )
            }
        }
    }

    // change is the amount to add to the phrase size, in sp.
    fun resizeText(change: Float) {
        mutableState.value = mutableState.value.copy(
            textSizeSp =
                (mutableState.value.textSizeSp + change)
                    .coerceIn(24f, 40f)
        )
    }

    fun setSpokenFeedback(enabled: Boolean) {
        mutableState.value = mutableState.value.copy(
            spokenFeedback = enabled
        )
    }

    // Start a fresh background estimate and setup phrase. Neither is a practice attempt.
    fun startCheck() {
        val plan = state.value.plan ?: return

        cancelCapture()
        val token = operation
        backgroundDbfs = null

        mutableState.value = state.value.copy(
            phase = PracticePhase.QUIET,
            paused = false,
            listening = true,
            countdown = 2,
            message = "",
            liveLevel = null
        )

        captureJob = viewModelScope.launch {
            try {
                val quiet = recorder.capture(
                    maximumMs = SpeechSettings.quietMs,
                    keepPcm = false
                ) { level, elapsed ->
                    updateMeter(
                        token,
                        level,
                        elapsed,
                        quiet = true
                    )
                }

                if (token != operation) return@launch

                check(
                    quiet.levels.size ==
                            SpeechSettings.quietMs /
                            SpeechSettings.frameMs
                )

                // Use the middle quiet-frame level so a brief noise is less likely to dominate the room estimate.
                val background =
                    SpeechMeasurement.median(quiet.levels)

                if (
                    !SpeechMeasurement.roomIsUsable(
                        background,
                        plan.targetDbfs
                    )
                ) {
                    mutableState.value = state.value.copy(
                        phase = PracticePhase.SETUP,
                        listening = false,
                        message = "The room is too noisy for your assigned target. " +
                                "Find a quieter spot and repeat the room check."
                    )
                    return@launch
                }

                // The speech cutoff must stay below the assigned target or the room check must be repeated.
                backgroundDbfs = background
                inputInfo = quiet.inputInfo

                mutableState.value = state.value.copy(
                    phase = PracticePhase.CHECK,
                    listening = true,
                    liveLevel = null
                )

                val sample = recorder.capture(
                    keepPcm = false
                ) { level, elapsed ->
                    updateMeter(token, level, elapsed)
                }

                if (token != operation) return@launch

                val reading = SpeechMeasurement.scoreSpeech(
                    levels = sample.levels,
                    speechFrames = sample.speechFrames,
                    targetDbfs = plan.targetDbfs
                )

                mutableState.value = state.value.copy(
                    phase = if (reading.levelDbfs != null) {
                        PracticePhase.READY
                    } else {
                        PracticePhase.SETUP
                    },
                    listening = false,
                    liveLevel = null,
                    message = if (reading.levelDbfs != null) {
                        "Microphone ready"
                    } else {
                        "We could not pick up enough of your voice. " +
                                "Keep the phone close and retry the check."
                    }
                )
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                if (token == operation) {
                    mutableState.value = state.value.copy(
                        phase = PracticePhase.SETUP,
                        listening = false,
                        message = "The microphone is unavailable. " +
                                "Check microphone access and try again."
                    )
                }
            }
        }
    }

    // Start the real session only after setup succeeds; the sample phrase stays outside the attempt list.
    fun beginPractice() {
        if (
            state.value.phase != PracticePhase.READY ||
            state.value.paused
        ) return

        sessionId = UUID.randomUUID().toString()
        startedAt = Instant.now().toString()
        zoneId = ZoneId.systemDefault().id

        practiceDate = LocalDate.now(
            ZoneId.of(zoneId)
        ).toString()

        activeMs = 0
        activeSince = SystemClock.elapsedRealtime()

        mutableState.value = state.value.copy(
            phase = PracticePhase.ATTEMPT,
            message = ""
        )

        startAttempt()
    }

    fun startAttempt() {
        if (
            state.value.phase != PracticePhase.ATTEMPT ||
            state.value.paused
        ) return

        val plan = state.value.plan ?: return
        val background = backgroundDbfs ?: return

        cancelCapture()

        val token = operation
        // Timestamp the start of this recording, rather than the later word-check completion.
        val recordedAt = Instant.now().toString()
        val phraseIndex = state.value.phraseIndex
        val number = state.value.attempt

        mutableState.value = state.value.copy(
            listening = true,
            busy = false,
            liveLevel = null,
            resultLevel = null,
            message = "Listening. Say the phrase, then tap I'm done."
        )

        captureJob = viewModelScope.launch {
            try {
                val capture = recorder.capture { level, elapsed ->
                    updateMeter(token, level, elapsed)
                }

                if (token != operation) return@launch

                val reading = SpeechMeasurement.scoreSpeech(
                    levels = capture.levels,
                    speechFrames = capture.speechFrames,
                    targetDbfs = plan.targetDbfs
                )

                val preliminaryOutcome =
                    SpeechMeasurement.outcome(
                        reading.levelDbfs,
                        plan.targetDbfs,
                        null
                    )

                val attempt = PracticeAttempt(
                    id = UUID.randomUUID().toString(),
                    phraseIndex = phraseIndex,
                    phrase = plan.phrases[phraseIndex],
                    number = number,
                    recordedAt = recordedAt,
                    reading = reading,
                    targetDbfs = plan.targetDbfs,
                    transcript = null,
                    wordsMatch = null,
                    recognitionStatus = "not_run",
                    outcome = preliminaryOutcome
                )

                // Keep a finished measurement if optional word checking is cancelled.
                mutableState.value = state.value.copy(
                    phase = PracticePhase.RESULT,
                    listening = false,
                    busy = true,
                    liveLevel = null,
                    resultLevel = reading.levelDbfs,
                    attempts = state.value.attempts + attempt,
                    message = feedback(preliminaryOutcome) +
                            if (reading.levelDbfs != null) {
                                "\nChecking words when available…"
                            } else {
                                ""
                            }
                )

                val words = if (reading.levelDbfs == null) {
                    WordReading(status = "not_run")
                } else {
                    recognizer.transcribe(capture)
                }

                if (token != operation) return@launch

                val match = words.transcript?.let {
                    PhraseMatcher.matches(
                        plan.phrases[phraseIndex],
                        it
                    )
                }

                val outcome = SpeechMeasurement.outcome(
                    reading.levelDbfs,
                    plan.targetDbfs,
                    match
                )

                val checkedAttempt = attempt.copy(
                    transcript = words.transcript,
                    wordsMatch = match,
                    recognitionStatus = words.status,
                    outcome = outcome
                )

                mutableState.value = state.value.copy(
                    busy = false,
                    attempts = state.value.attempts.map {
                        if (it.id == attempt.id) {
                            checkedAttempt
                        } else {
                            it
                        }
                    },
                    message = feedback(outcome)
                )
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                if (token == operation) {
                    mutableState.value =
                        if (
                            state.value.phase ==
                            PracticePhase.RESULT
                        ) {
                            state.value.copy(
                                busy = false,
                                message = feedback(
                                    state.value.attempts.last().outcome
                                )
                            )
                        } else {
                            state.value.copy(
                                phase = PracticePhase.ATTEMPT,
                                listening = false,
                                busy = false,
                                message = "Microphone access was interrupted. " +
                                        "Tap Record phrase to try again."
                            )
                        }
                }
            }
        }
    }

    // token identifies the current capture, level is dBFS, and elapsed is captured audio time in ms.
    private suspend fun updateMeter(
        token: Int,
        level: Double,
        elapsed: Int,
        quiet: Boolean = false
    ) {
        // Limit meter updates to about ten per second instead of rebuilding UI for every 20 ms frame.
        if (elapsed % 100 != 0) return

        withContext(Dispatchers.Main.immediate) {
            if (token == operation) {
                mutableState.value = state.value.copy(
                    liveLevel = level,
                    countdown = if (quiet) {
                        (
                                (SpeechSettings.quietMs - elapsed + 999) /
                                        1000
                                ).coerceAtLeast(0)
                    } else {
                        state.value.countdown
                    }
                )
            }
        }
    }

    fun finishRecording() {
        if (
            state.value.listening &&
            state.value.liveLevel != null &&
            state.value.phase in listOf(
                PracticePhase.CHECK,
                PracticePhase.ATTEMPT
            )
        ) {
            recorder.finish()
        }
    }

    // Called before TTS: discard the current partial recording.
    fun beforePrompt(): Boolean {
        if (state.value.phase != PracticePhase.ATTEMPT) return false

        cancelCapture()

        // Leave the paused flag unchanged. Listening to a phrase does not resume practice.
        mutableState.value = state.value.copy(
            listening = false,
            message = if (state.value.paused) {
                "Paused. Listen to the phrase, then tap Resume when ready."
            } else {
                "Listen to the phrase."
            }
        )

        return true
    }

    // Keep completed attempts, but cancel the unfinished recording or pending word-check work.
    fun pause() {
        if (
            state.value.phase in listOf(
                PracticePhase.LOADING,
                PracticePhase.SUMMARY,
                PracticePhase.ERROR
            )
        ) return

        cancelCapture()
        stopClock()

        val phase = when {
            state.value.phase in listOf(
                PracticePhase.QUIET,
                PracticePhase.CHECK
            ) -> PracticePhase.SETUP

            else -> state.value.phase
        }

        mutableState.value = state.value.copy(
            phase = phase,
            paused = true,
            listening = false,
            busy = false,
            liveLevel = null,
            message = "Paused. Any unfinished recording was discarded."
        )
    }

    fun resume() {
        if (!state.value.paused) return

        mutableState.value = state.value.copy(
            paused = false,
            message = if (
                state.value.phase == PracticePhase.RESULT
            ) {
                state.value.attempts.lastOrNull()?.let {
                    feedback(it.outcome)
                }.orEmpty()
            } else {
                ""
            }
        )

        if (sessionId != null) {
            activeSince = SystemClock.elapsedRealtime()
        }

        if (state.value.phase == PracticePhase.ATTEMPT) {
            startAttempt()
        }
    }

    // Retry the same phrase with the next attempt number; earlier results remain in the history.
    fun retry() {
        if (
            state.value.paused ||
            state.value.busy ||
            state.value.phase != PracticePhase.RESULT ||
            state.value.attempt >= SpeechSettings.maximumAttempts
        ) return

        mutableState.value = state.value.copy(
            phase = PracticePhase.ATTEMPT,
            attempt = state.value.attempt + 1
        )

        startAttempt()
    }

    // Continue is allowed even after a below-target or missing reading; summary counts use usable attempts.
    fun next() {
        if (
            state.value.paused ||
            state.value.busy ||
            state.value.phase != PracticePhase.RESULT
        ) return

        if (state.value.phraseIndex == 4) {
            end(completed = true)
        } else {
            mutableState.value = state.value.copy(
                phase = PracticePhase.ATTEMPT,
                phraseIndex = state.value.phraseIndex + 1,
                attempt = 1
            )

            startAttempt()
        }
    }

    // completed means the five-phrase flow was finished, not that every phrase reached its target.
    fun end(completed: Boolean = false) {
        if (state.value.phase == PracticePhase.SUMMARY) return

        cancelCapture()
        stopClock()

        val plan = state.value.plan ?: return

        if (sessionId != null) {
            finalSession = PracticeSession(
                id = requireNotNull(sessionId),
                patientId = patientId,
                practiceDate = practiceDate,
                zoneId = zoneId,
                startedAt = requireNotNull(startedAt),
                endedAt = Instant.now().toString(),
                durationSeconds = (activeMs / 1000).toInt(),
                targetDbfs = plan.targetDbfs,
                dailyGoal = plan.dailyGoal,
                phrases = plan.phrases,
                backgroundDbfs = requireNotNull(backgroundDbfs),
                cutoffDbfs = requireNotNull(backgroundDbfs) +
                        SpeechSettings.noiseMarginDb,
                inputInfo = inputInfo,
                attempts = state.value.attempts.toList(),
                completed = completed
            )
        }

        mutableState.value = state.value.copy(
            phase = PracticePhase.SUMMARY,
            paused = false,
            listening = false,
            busy = false,
            message = if (completed) {
                "Practice completed"
            } else {
                "Practice ended early"
            }
        )

        save()
    }

    fun save() {
        val session = finalSession ?: return
        if (state.value.saving) return

        mutableState.value = state.value.copy(
            saving = true,
            saveMessage = "Saving practice…"
        )

        viewModelScope.launch {
            try {
                repository.save(session)

                mutableState.value = state.value.copy(
                    saving = false,
                    saveMessage = "Practice saved."
                )
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                mutableState.value = state.value.copy(
                    saving = false,
                    saveMessage = "Practice has not reached the server. " +
                            "Tap Retry save. Pending saves on this phone are " +
                            "retried next time you open practice."
                )
            }
        }
    }

    // A new run needs another room check and a fresh plan; keep only the reading/narration preferences.
    fun restart() {
        if (state.value.saving) return

        cancelCapture()

        sessionId = null
        startedAt = null
        finalSession = null
        backgroundDbfs = null
        activeMs = 0L
        activeSince = null

        mutableState.value = PracticeUiState(
            textSizeSp = state.value.textSizeSp,
            spokenFeedback = state.value.spokenFeedback
        )

        loadPlan()
    }

    fun summary(): PracticeSession? = finalSession

    // Use elapsed device time for duration so changes to the wall clock do not distort it.
    private fun stopClock() {
        activeSince?.let {
            activeMs += SystemClock.elapsedRealtime() - it
        }

        activeSince = null
    }

    // Invalidate callbacks before cancelling the job, then stop the native microphone immediately.
    private fun cancelCapture() {
        operation += 1
        captureJob?.cancel()
        captureJob = null
        recorder.cancel()
    }

    private fun feedback(outcome: String): String = when (outcome) {
        "no_reading" ->
            "We could not measure enough of your voice. " +
                    "Take your time and try again."

        "below_target" ->
            "Good effort. Try speaking a little louder, if comfortable."

        "words_missing" ->
            "Good effort. Try saying the whole phrase a little more clearly."

        else ->
            "You reached your speaking target. Well done!"
    }

    override fun onCleared() {
        recorder.cancel()
    }
}