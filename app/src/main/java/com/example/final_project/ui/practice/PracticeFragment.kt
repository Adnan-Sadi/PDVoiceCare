package com.example.final_project.ui.practice

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.View
import android.view.Gravity
import android.graphics.Typeface
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.final_project.R
import com.example.final_project.audio.SpeechSettings
import com.example.final_project.session.DemoSession
import com.example.final_project.ui.common.DemoViews
import com.example.final_project.ui.common.UiTone
import com.example.final_project.ui.home.HomeActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.navigation.fragment.findNavController
import androidx.navigation.navOptions

class PracticeFragment : Fragment(R.layout.fragment_page) {

    // Keeps the run's results and current phrase when this view is recreated.
    private val model: PracticeViewModel by viewModels()

    // Container for the current stage's controls; clear this reference when the view is destroyed.
    private var content: LinearLayout? = null
    // The end-practice confirmation, dismissed when leaving the screen.
    private var dialog: AlertDialog? = null
    // Device read-aloud engine; it is separate from speech-to-text recognition.
    private var tts: TextToSpeech? = null
    // True only after an installed offline English voice has been selected.
    private var speechReady = false
    // Reject initialization callbacks from a TTS engine attached to an older view.
    private var speechGeneration = 0
    // Gives each read-aloud request a different ID.
    private var utteranceNumber = 0
    // Only this utterance's completion callback may restart recording.
    private var currentUtterance: String? = null
    // Read-aloud of a phrase resumes capture; spoken result feedback does not.
    private var promptResumesRecording = false
    // Pending delay after TTS, cancelled if another action or a pause replaces it.
    private var promptJob: Job? = null
    // Remembers the user's requested check while permission returns; permission itself is checked again.
    private var pendingRoomCheck = false
    // Compare non-meter values so new audio frames do not recreate the buttons.
    private var lastRendered: PracticeUiState? = null
    // Avoid speaking the same result again on repeated state updates.
    private var lastSpokenAttempt: String? = null
    // Keep view references so live level/countdown updates can change just these controls.
    private var meter: LinearProgressIndicator? = null
    private var meterLabel: TextView? = null
    private var countdownLabel: TextView? = null
    // Enable I'm done only once the recorder has delivered its first meter update.
    private var recordButton: MaterialButton? = null

    // The callback may arrive before onResume, so defer starting until the screen is active.
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            pendingRoomCheck = true
            startPendingCheck()
        } else {
            pendingRoomCheck = false

            if (view != null) {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle("Microphone access")
                    .setMessage(
                        "Microphone access is needed to measure your voice. " +
                                "You can allow it in app settings."
                    )
                    .setPositiveButton("App settings") { _, _ ->
                        startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                            ).apply {
                                data = Uri.fromParts(
                                    "package",
                                    requireContext().packageName,
                                    null
                                )
                            }
                        )
                    }
                    .setNegativeButton("Go back") { _, _ ->
                        goHome()
                    }
                    .show()
            }
        }
    }

    override fun onViewCreated(
        view: View,
        savedInstanceState: Bundle?
    ) {
        super.onViewCreated(view, savedInstanceState)

        val host = requireActivity() as HomeActivity

        if (
            !host.canOpen(
                R.id.patient_practice,
                arguments
            )
        ) return

        val user = DemoSession.user ?: return
        if (!model.bind(user.id)) return

        content = view.findViewById(R.id.page_content)

        // The toolbar already supplies the Practice title.
        view.findViewById<TextView>(
            R.id.page_title
        ).visibility = View.GONE

        initializeSpeech()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(
                Lifecycle.State.STARTED
            ) {
                model.state.collect { state ->
                    val previous = lastRendered

                    if (
                        previous?.copy(
                            liveLevel = null,
                            countdown = 0
                        ) != state.copy(
                            liveLevel = null,
                            countdown = 0
                        )
                    ) {
                        render(state)
                    }

                    lastRendered = state
                    updateMeter(state)

                    val attempt = state.attempts.lastOrNull()

                    if (
                        state.phase == PracticePhase.RESULT &&
                        !state.busy &&
                        !state.paused &&
                        state.spokenFeedback &&
                        attempt != null &&
                        lastSpokenAttempt != attempt.id
                    ) {
                        lastSpokenAttempt = attempt.id

                        speak(
                            state.message,
                            resumeRecording = false
                        )
                    }
                }
            }
        }
    }

    // Use this before user actions and delayed callbacks so an old screen cannot start recording.
    private fun allowed(): Boolean {
        val host = activity as? HomeActivity ?: return false

        return isResumed &&
                DemoSession.user?.id == model.patientId &&
                host.canOpen(
                    R.id.patient_practice,
                    arguments
                )
    }

    // state is the latest screen snapshot. Rendering builds views; the ViewModel owns recording work.
    private fun render(state: PracticeUiState) {
        val content = content ?: return
        content.removeAllViews()

        meter = null
        meterLabel = null
        countdownLabel = null
        recordButton = null

        val ui = DemoViews(this, content, gap = 8)

        val title = if (state.paused) {
            "Practice paused"
        } else {
            when (state.phase) {
                PracticePhase.LOADING ->
                    "Loading practice plan"

                PracticePhase.SETUP,
                PracticePhase.QUIET,
                PracticePhase.READY ->
                    "Room check"

                PracticePhase.SUMMARY ->
                    state.message

                PracticePhase.ERROR ->
                    "Practice unavailable"

                else ->
                    "Phrase " + (state.phraseIndex + 1) + " of " + (state.plan?.phrases?.size ?: 0)
            }
        }

        ui.text(
            title,
            size = 26f,
            heading = true
        )

        when (state.phase) {
            PracticePhase.LOADING -> {
                ui.text("Please wait…")
            }

            PracticePhase.ERROR -> {
                ui.notice(state.message, UiTone.ERROR)

                ui.action("Retry", primary = true) {
                    if (allowed()) model.loadPlan()
                }
            }

            PracticePhase.SETUP -> {
                ui.text(
                    "Choose a quiet room. Hold the phone near your mouth, " +
                            "as you would on a speakerphone call, and keep " +
                            "it in the same position while you speak."
                )

                if (state.message.isNotEmpty()) {
                    ui.notice(state.message, UiTone.ATTENTION)
                }

                ui.action(
                    "Check room and microphone",
                    primary = true
                ) {
                    requestMicrophone()
                }
            }

            PracticePhase.QUIET -> {
                ui.text("Stay quiet for two seconds", size = 22f)
                countdownLabel = ui.notice(
                    "${state.countdown} s",
                    UiTone.ATTENTION,
                    size = 48f
                ).apply {
                    gravity = Gravity.CENTER
                }

                ui.text(
                    "We are estimating the room background."
                )

                addMeter(ui)
            }

            PracticePhase.READY -> {
                ui.notice(
                    "Room check complete",
                    UiTone.SUCCESS,
                    size = 26f
                )

                ui.text(
                    "Your assigned speaking target stays unchanged. " +
                            "Keep the phone at the same distance during practice."
                )

                ui.action(
                    "Begin practice",
                    primary = true
                ) {
                    afterPrompt {
                        model.beginPractice()
                    }
                }.isEnabled = !state.paused
            }

            PracticePhase.ATTEMPT,
            PracticePhase.RESULT -> {
                renderPhrase(ui, state)
            }

            PracticePhase.SUMMARY -> {
                val summary = model.summary()

                ui.card(
                    "Phrases practiced: " +
                            (summary?.practicedPhrases ?: 0) +
                            " of " + (summary?.phrases?.size ?: 0) + "\n" +
                            "Phrases reaching the speaking target: " +
                            (summary?.targetsMet ?: 0) +
                            "\nAttempts: " + state.attempts.size,
                    tone = UiTone.INFO,
                    metric = "${summary?.targetsMet ?: 0} phrases reached target"
                )

                if (state.saveMessage.isNotEmpty()) {
                    ui.notice(
                        state.saveMessage,
                        when {
                            state.saveMessage == "Practice saved." -> UiTone.SUCCESS
                            state.saving -> UiTone.INFO
                            else -> UiTone.ATTENTION
                        }
                    )
                }

                if (
                    summary != null &&
                    state.saveMessage != "Practice saved."
                ) {
                    ui.action(
                        "Retry save",
                        primary = true
                    ) {
                        if (allowed()) model.save()
                    }.isEnabled = !state.saving
                }

                ui.action(
                    "Back to Home",
                    primary = summary == null || !state.saving
                ) {
                    goHome()
                }.isEnabled = !state.saving

                ui.action("New practice") {
                    if (allowed()) model.restart()
                }.isEnabled =
                    !state.saving &&
                            (
                                    summary == null ||
                                            state.saveMessage ==
                                            "Practice saved."
                                    )
            }
        }

        if (
            state.phase !in listOf(
                PracticePhase.LOADING,
                PracticePhase.ERROR,
                PracticePhase.SUMMARY
            )
        ) {
            val controls = ui.row()

            ui.action(
                if (state.paused) "Resume" else "Pause",
                compact = true,
                parent = controls,
                tone = if (state.paused) UiTone.SUCCESS else UiTone.ATTENTION
            ) {
                if (allowed()) {
                    stopSpeech()

                    if (model.state.value.paused) {
                        afterPrompt {
                            model.resume()
                        }
                    } else {
                        model.pause()
                    }
                }
            }

            ui.action(
                "End practice",
                compact = true,
                parent = controls,
                tone = UiTone.ERROR
            ) {
                showEndDialog()
            }
        }

        updateMeter(state)
    }

    // ui adds controls to the page; state supplies the current phrase, retry count, and result.
    private fun renderPhrase(
        ui: DemoViews,
        state: PracticeUiState
    ) {
        val plan = state.plan ?: return

        ui.progress(state.phraseIndex, goal = plan.phrases.size)

        ui.text(
            "Attempt " + state.attempt +
                    " of " + SpeechSettings.maximumAttempts,
            size = 16f
        )

        ui.card(
            plan.phrases[state.phraseIndex],
            tone = UiTone.INFO
        ).findViewById<TextView>(
            R.id.card_text
        ).apply {
            // Only the reading phrase changes size.
            textSize = state.textSizeSp
        }

        val textControls = ui.row()

        ui.action(
            "Smaller text",
            compact = true,
            parent = textControls
        ) {
            if (allowed()) {
                model.resizeText(-2f)
            }
        }.isEnabled = state.textSizeSp > 24f

        ui.action(
            "Larger text",
            compact = true,
            parent = textControls
        ) {
            if (allowed()) {
                model.resizeText(2f)
            }
        }.isEnabled = state.textSizeSp < 40f

        ui.action("Hear phrase", tone = UiTone.NOTE) {
            if (allowed()) {
                val current = model.state.value

                if (current.busy) return@action

                // Only an active recording needs to be cancelled before narration.
                if (
                    current.phase == PracticePhase.ATTEMPT &&
                    !model.beforePrompt()
                ) {
                    return@action
                }

                speak(
                    plan.phrases[current.phraseIndex],
                    // Paused practice and completed results must keep the microphone stopped.
                    resumeRecording =
                        current.phase == PracticePhase.ATTEMPT &&
                                !current.paused
                )
            }
        }.isEnabled = speechReady && !state.busy

        if (!speechReady) {
            ui.text(
                "Read-aloud is unavailable. ",
                size = 14f
            )
        }

        val feedback = MaterialSwitch(
            requireContext()
        ).apply {
            text = "Spoken feedback"
            textSize = 16f
            minHeight = ui.dp(48)
            isChecked = state.spokenFeedback

            // Attach after setting isChecked so rendering does not trigger speech.
            setOnCheckedChangeListener { _, checked ->
                model.setSpokenFeedback(checked)

                if (!checked) {
                    stopSpeech()
                }
            }
        }

        ui.put(feedback)

        ui.notice(
            "Speaking target: " +
                    format(plan.targetDbfs) + " dBFS",
            UiTone.ATTENTION,
            size = 18f
        )

        addMeter(ui)

        if (state.message.isNotEmpty()) {
            ui.notice(
                state.message,
                when {
                    state.phase != PracticePhase.RESULT || state.busy -> UiTone.INFO
                    state.attempts.lastOrNull()?.outcome == "target_reached" -> UiTone.SUCCESS
                    else -> UiTone.ATTENTION
                }
            )
        }

        if (state.phase == PracticePhase.ATTEMPT) {
            recordButton = ui.action(
                if (state.listening) {
                    "I'm done"
                } else {
                    "Record phrase"
                },
                primary = true,
                tone = if (state.listening) UiTone.SUCCESS else null
            ) {
                if (allowed() && !state.paused) {
                    if (model.state.value.listening) {
                        model.finishRecording()
                    } else {
                        afterPrompt {
                            model.startAttempt()
                        }
                    }
                }
            }
        } else {
            ui.card(
                "Attempt level: " +
                        (
                                state.resultLevel?.let {
                                    format(it) + " dBFS"
                                } ?: "No usable reading"
                                ) +
                        "\nSpeaking target: " +
                        format(plan.targetDbfs) + " dBFS",
                tone = if (state.attempts.lastOrNull()?.outcome == "target_reached") {
                    UiTone.SUCCESS
                } else {
                    UiTone.ATTENTION
                }
            )

            val attempt = state.attempts.lastOrNull()

            if (!state.busy && attempt != null) {
                if (
                    attempt.outcome != "target_reached" &&
                    state.attempt <
                    SpeechSettings.maximumAttempts
                ) {
                    ui.action("Try again", tone = UiTone.ATTENTION) {
                        afterPrompt {
                            model.retry()
                        }
                    }.isEnabled = !state.paused
                }
            }

            ui.action(
                if (state.phraseIndex == plan.phrases.lastIndex) {
                    "Finish practice"
                } else {
                    "Continue"
                },
                primary = true
            ) {
                afterPrompt {
                    model.next()
                }
            }.isEnabled = !state.paused && !state.busy
        }
    }

    private fun addMeter(ui: DemoViews) {
        meterLabel = ui.text(
            "Voice level",
            size = 24f,
            color = R.color.app_primary
        ).apply {
            setTypeface(typeface, Typeface.BOLD)
        }

        meter = LinearProgressIndicator(
            requireContext()
        ).apply {
            max = 1200
            isIndeterminate = false
            trackThickness = ui.dp(16)
            trackCornerRadius = ui.dp(8)
            trackColor = ContextCompat.getColor(requireContext(), R.color.app_meter_track)
            setIndicatorColor(ContextCompat.getColor(requireContext(), R.color.app_primary))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            ui.put(this)
        }
    }

    // Update existing views for live frames instead of rebuilding the entire page.
    private fun updateMeter(state: PracticeUiState) {
        val level = state.liveLevel

        recordButton?.isEnabled =
            !state.paused &&
                    !state.busy &&
                    currentUtterance == null &&
                    promptJob?.isActive != true &&
                    (!state.listening || state.microphoneReady)

        meter?.setProgressCompat(
            (
                    ((level ?: -120.0) + 120.0) * 10
                    ).toInt().coerceIn(0, 1200),
            false
        )

        meterLabel?.text = when {
            !state.listening ->
                "Voice level: —"

            !state.microphoneReady ->
                "Starting microphone…"

            level == null ->
                "No speech detected"

            state.phase == PracticePhase.QUIET ->
                "Background level: " + format(level) + " dBFS"

            else ->
                "Recent speech level: " + format(level) + " dBFS"
        }

        // These colors describe only the displayed live level; scoring remains in the ViewModel.
        val levelColor = when {
            !state.listening || !state.microphoneReady || level == null -> R.color.app_text_secondary
            state.phase == PracticePhase.QUIET -> R.color.app_primary
            state.plan?.targetDbfs?.let { level >= it } == true -> R.color.app_success
            else -> R.color.app_attention
        }
        meterLabel?.setTextColor(ContextCompat.getColor(requireContext(), levelColor))
        meter?.setIndicatorColor(ContextCompat.getColor(requireContext(), levelColor))

        if (state.phase == PracticePhase.QUIET) {
            countdownLabel?.text = "${state.countdown} s"
            countdownLabel?.contentDescription =
                "${state.countdown} seconds remaining. Stay quiet."
        }
    }

    // Check the current permission each time; Android can revoke a previous or one-time grant.
    private fun requestMicrophone() {
        if (!allowed()) return

        val permission = Manifest.permission.RECORD_AUDIO

        when {
            ContextCompat.checkSelfPermission(
                requireContext(),
                permission
            ) == PackageManager.PERMISSION_GRANTED -> {
                model.startCheck()
            }

            shouldShowRequestPermissionRationale(permission) -> {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle("Microphone access")
                    .setMessage(
                        "Practice measures your voice on this phone. " +
                                "Allow microphone access to check the " +
                                "room and record each phrase."
                    )
                    .setPositiveButton("Continue") { _, _ ->
                        permissionLauncher.launch(permission)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }

            else -> {
                permissionLauncher.launch(permission)
            }
        }
    }

    private fun startPendingCheck() {
        if (
            pendingRoomCheck &&
            allowed() &&
            ContextCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            pendingRoomCheck = false
            model.startCheck()
        }
    }

    // Run action after stopping earlier narration and leaving a short gap for the speaker to settle.
    private fun afterPrompt(action: () -> Unit) {
        if (!allowed()) return

        stopSpeech()

        promptJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(SpeechSettings.promptTailMs)

            if (allowed()) {
                action()
            }
        }
    }

    // Choose an already installed offline voice so practice never depends on TTS downloads.
    private fun initializeSpeech() {
        val generation = ++speechGeneration
        val context = requireContext().applicationContext

        tts = TextToSpeech(context) { status ->
            activity?.runOnUiThread {
                if (
                    view == null ||
                    generation != speechGeneration
                ) {
                    return@runOnUiThread
                }

                val engine = tts ?: return@runOnUiThread

                speechReady = runCatching {
                    val voice = engine.voices
                        .orEmpty()
                        .sortedBy { it.name }
                        .firstOrNull {
                            it.locale.language ==
                                    Locale.ENGLISH.language &&
                                    !it.isNetworkConnectionRequired &&
                                    TextToSpeech.Engine
                                        .KEY_FEATURE_NOT_INSTALLED !in
                                    it.features.orEmpty()
                        }

                    status == TextToSpeech.SUCCESS &&
                            voice != null &&
                            engine.setVoice(voice) ==
                            TextToSpeech.SUCCESS
                }.getOrDefault(false)

                engine.setOnUtteranceProgressListener(
                    object : UtteranceProgressListener() {
                        override fun onStart(
                            utteranceId: String?
                        ) = Unit

                        override fun onDone(
                            utteranceId: String?
                        ) {
                            promptFinished(utteranceId)
                        }

                        override fun onError(
                            utteranceId: String?
                        ) {
                            promptFinished(utteranceId)
                        }

                        override fun onError(
                            utteranceId: String?,
                            errorCode: Int
                        ) {
                            promptFinished(utteranceId)
                        }
                    }
                )

                lastRendered = null
                render(model.state.value)
            }
        }
    }

    private fun speak(
        message: String,
        // True for Hear phrase; false when reading a completed attempt's feedback.
        resumeRecording: Boolean
    ) {
        if (!allowed()) return

        stopSpeech()

        if (!speechReady || tts == null) {
            Toast.makeText(
                requireContext(),
                "Read-aloud is unavailable. You can keep practicing.",
                Toast.LENGTH_LONG
            ).show()

            if (resumeRecording) {
                afterPrompt {
                    model.startAttempt()
                }
            }

            return
        }

        promptResumesRecording = resumeRecording

        val id = "practice-" + (++utteranceNumber)
        currentUtterance = id

        if (
            tts?.speak(
                message,
                TextToSpeech.QUEUE_FLUSH,
                null,
                id
            ) == TextToSpeech.ERROR
        ) {
            promptFinished(id)
        }
    }

    // Ignore completion/error callbacks that belong to narration we already stopped.
    private fun promptFinished(id: String?) {
        activity?.runOnUiThread {
            if (
                id != currentUtterance ||
                view == null
            ) {
                return@runOnUiThread
            }

            val resume = promptResumesRecording
            currentUtterance = null
            promptResumesRecording = false

            if (resume) {
                afterPrompt {
                    model.startAttempt()
                }
            }
        }
    }

    private fun stopSpeech() {
        promptJob?.cancel()
        promptJob = null
        currentUtterance = null
        promptResumesRecording = false
        tts?.stop()
    }

    // Pause before opening the dialog so audio is not captured while the user decides.
    private fun showEndDialog() {
        if (!allowed()) return

        stopSpeech()
        model.pause()
        dialog?.dismiss()

        dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle("End practice?")
            .setMessage(
                "Completed attempts will be saved. " +
                        "The unfinished recording has been discarded."
            )
            .setPositiveButton("End practice") { _, _ ->
                model.end()
            }
            .setNegativeButton("Keep practicing") { _, _ ->
                afterPrompt {
                    model.resume()
                }
            }
            .setOnDismissListener {
                dialog = null
            }
            .show()
    }

    private fun goHome() {
        if (!allowed()) return

        stopSpeech()
        model.pause()

        val controller = findNavController()

        // Remove practice and return to the existing Home screen.
        if (!controller.popBackStack(R.id.patient_home, false)) {
            // Create Home if it is no longer in the active back stack.
            controller.navigate(
                R.id.patient_home,
                null,
                navOptions {
                    popUpTo(R.id.patient_graph) {
                        inclusive = false
                    }
                    launchSingleTop = true
                    restoreState = false
                }
            )
        }
    }

    // Round for display only. Scoring and stored results still use the full Double value.
    private fun format(value: Double): String {
        return String.format(Locale.US, "%.1f", value)
    }

    override fun onResume() {
        super.onResume()
        startPendingCheck()
    }

    override fun onPause() {
        // Stop narration when rotating, backgrounding, or leaving this page.
        stopSpeech()
        model.pause()
        dialog?.dismiss()
        dialog = null

        super.onPause()
    }

    override fun onDestroyView() {
        // Ignore callbacks from an engine attached to an older view.
        speechGeneration += 1
        stopSpeech()
        tts?.shutdown()
        tts = null
        speechReady = false
        content = null
        meter = null
        meterLabel = null
        countdownLabel = null
        lastRendered = null
        recordButton = null

        super.onDestroyView()
    }
}