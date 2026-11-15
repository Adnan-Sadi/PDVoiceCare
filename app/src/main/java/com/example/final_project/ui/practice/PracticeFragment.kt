package com.example.final_project.ui.practice

import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import com.example.final_project.R
import com.example.final_project.data.demo.DemoContent
import com.example.final_project.session.DemoSession
import com.example.final_project.ui.common.DemoViews
import com.example.final_project.ui.common.DemoVoiceMeter
import com.example.final_project.ui.home.HomeActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import java.util.Locale

class PracticeFragment : Fragment(R.layout.fragment_page) {

    private val model: PracticeViewModel by viewModels()

    private var content: LinearLayout? = null
    private var dialog: AlertDialog? = null

    private var tts: TextToSpeech? = null
    private var speechReady = false
    private var speechGeneration = 0
    private var utteranceNumber = 0

    // This only filters accidental double taps; it does not drive the simulation.
    private var lastPrimaryTap = -1_000L

    private val retryMessage =
        "Good effort. Try the same phrase once more when you're ready."

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val host = requireActivity() as HomeActivity
        if (!host.canOpen(R.id.patient_practice, arguments)) return

        val user = DemoSession.user ?: return
        if (!model.bind(user.id)) return

        content = view.findViewById<LinearLayout>(R.id.page_content)

        // The toolbar already supplies the Practice title.
        view.findViewById<TextView>(R.id.page_title).visibility = View.GONE

        val density = resources.displayMetrics.density
        content?.setPadding(
            (16 * density).toInt(),
            (8 * density).toInt(),
            (16 * density).toInt(),
            (16 * density).toInt()
        )

        render()
        initializeSpeech()
    }

    private fun allowed(): Boolean {
        val host = activity as? HomeActivity ?: return false

        return isResumed &&
                DemoSession.user?.id == model.patientId &&
                host.canOpen(R.id.patient_practice, arguments)
    }

    private fun change(action: () -> Unit) {
        if (!allowed()) return

        tts?.stop()
        action()
        render()
    }

    private fun render() {
        val content = content ?: return
        content.removeAllViews()

        val ui = DemoViews(this, content, gap = 8)

        ui.text(
            "Demo practice — no audio is recorded",
            size = 14f,
            color = R.color.app_text_secondary
        )

        if (model.phase == PracticeViewModel.Phase.SUMMARY) {
            renderSummary(ui)
            return
        }

        val pauseLabel = if (model.paused) " · Paused" else ""

        ui.text(
            "Phrase ${model.phraseIndex + 1} of 5$pauseLabel",
            size = 20f,
            heading = true
        )
        ui.progress(model.acceptedLevels.size)

        ui.card(DemoContent.phrases[model.phraseIndex])
            .findViewById<TextView>(R.id.card_text)
            .apply {
                // Only the reading phrase changes size.
                textSize = model.textSizeSp
            }

        val textControls = ui.row()

        ui.action(
            "Smaller text",
            compact = true,
            parent = textControls
        ) {
            change { model.resizeText(-2f) }
        }.apply {
            contentDescription = "Smaller phrase text"
            isEnabled = model.textSizeSp > 24f
        }

        ui.action(
            "Larger text",
            compact = true,
            parent = textControls
        ) {
            change { model.resizeText(2f) }
        }.apply {
            contentDescription = "Larger phrase text"
            isEnabled = model.textSizeSp < 40f
        }

        val soundControls = ui.row()

        ui.action(
            "Hear phrase",
            compact = true,
            parent = soundControls
        ) {
            if (allowed()) {
                speak(DemoContent.phrases[model.phraseIndex])
            }
        }.isEnabled = !model.paused

        val spokenFeedback = MaterialSwitch(requireContext()).apply {
            text = "Spoken feedback"
            textSize = 16f
            minHeight = ui.dp(48)
            isChecked = model.spokenFeedback
            isEnabled = !model.paused

            // Attach after setting isChecked so rendering does not trigger speech.
            setOnCheckedChangeListener { _, checked ->
                model.spokenFeedback = checked

                if (!checked) {
                    tts?.stop()
                } else if (!speechReady) {
                    showSpeechHint()
                }
            }
        }

        soundControls.addView(
            spokenFeedback,
            LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                marginStart = ui.dp(8)
            }
        )

        val levelStatus = if (model.targetReached) {
            "Target reached"
        } else {
            "Below target"
        }

        ui.text("Voice level · simulated — $levelStatus", size = 16f)
        ui.put(
            DemoVoiceMeter(
                requireContext(),
                model.levelDbfs,
                DemoContent.thresholdDbfs
            )
        )

        when (model.phase) {
            PracticeViewModel.Phase.RETRY -> {
                ui.text(retryMessage, size = 16f)

                // These choices also work after a dialog is dismissed or rotated.
                val retryControls = ui.row()

                ui.action(
                    "Try again",
                    compact = true,
                    parent = retryControls
                ) {
                    change { model.tryAgain() }
                }.isEnabled = !model.paused

                ui.action(
                    "Continue anyway",
                    compact = true,
                    parent = retryControls
                ) {
                    change {
                        if (model.continueAnyway()) {
                            narrateResult()
                        }
                    }
                }.isEnabled = !model.paused
            }

            PracticeViewModel.Phase.ACCEPTED -> {
                ui.text(
                    resultMessage(),
                    size = 18f,
                    color = if (model.targetReached) {
                        R.color.app_success
                    } else {
                        R.color.app_text_primary
                    }
                )
            }

            else -> Unit
        }

        if (model.phase != PracticeViewModel.Phase.RETRY) {
            val primaryLabel = when {
                model.phase == PracticeViewModel.Phase.ATTEMPT -> "I'm done"
                model.phraseIndex == 4 -> "Finish practice"
                else -> "Next phrase"
            }

            ui.action(primaryLabel, primary = true) {
                if (!allowed()) return@action

                val now = SystemClock.elapsedRealtime()
                if (now - lastPrimaryTap < 600L) return@action
                lastPrimaryTap = now

                tts?.stop()

                if (model.phase == PracticeViewModel.Phase.ATTEMPT) {
                    if (model.evaluate()) {
                        render()

                        if (model.phase == PracticeViewModel.Phase.RETRY) {
                            showRetryDialog()
                        } else {
                            narrateResult()
                        }
                    }
                } else if (model.next()) {
                    render()
                }
            }.isEnabled = !model.paused
        }

        val sessionControls = ui.row()

        ui.action(
            if (model.paused) "Resume" else "Pause",
            compact = true,
            parent = sessionControls
        ) {
            change { model.togglePause() }
        }

        ui.action(
            "End practice",
            compact = true,
            parent = sessionControls
        ) {
            showEndDialog()
        }.isEnabled = model.acceptedLevels.size < DemoContent.phraseGoal
    }

    private fun resultMessage(): String {
        return if (model.targetReached) {
            "You reached your target. Well done!"
        } else {
            "Phrase practiced. You continued without reaching the demo target."
        }
    }

    private fun narrateResult() {
        if (model.spokenFeedback) {
            speak(resultMessage())
        }
    }

    private fun showRetryDialog() {
        if (!allowed() || model.paused) return

        dialog?.dismiss()

        dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle("Let's try once more")
            .setMessage(retryMessage)
            .setPositiveButton("Try again") { _, _ ->
                change { model.tryAgain() }
            }
            .setNegativeButton("Continue anyway") { _, _ ->
                change {
                    if (model.continueAnyway()) {
                        narrateResult()
                    }
                }
            }
            .setOnDismissListener { dialog = null }
            .show()
    }

    private fun showEndDialog() {
        if (!allowed()) return
        if (model.acceptedLevels.size == DemoContent.phraseGoal) return

        tts?.stop()
        dialog?.dismiss()

        dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle("End practice?")
            .setMessage(
                "${model.acceptedLevels.size} of 5 phrases have been practiced. " +
                        "Ending now saves an incomplete practice session."
            )
            .setPositiveButton("End practice") { _, _ ->
                change { model.end() }
            }
            .setNegativeButton("Keep practicing", null)
            .setOnDismissListener { dialog = null }
            .show()
    }

    private fun renderSummary(ui: DemoViews) {
        val completed = model.acceptedLevels.size == DemoContent.phraseGoal

        ui.text(
            if (completed) "Practice completed" else "Practice ended early",
            size = 28f,
            heading = true
        )

        ui.card(
            "Phrases practiced: ${model.acceptedLevels.size} of 5\n" +
                    "Phrases whose final attempt reached the target: " +
                    "${model.finalTargetsMet} of ${model.acceptedLevels.size}\n" +
                    "Attempts: ${model.attemptLevels.size}"
        )

        if (!completed) {
            ui.text("Your daily goal is not yet complete.")
        }

        ui.action("Back to Home", primary = true) {
            if (allowed()) {
                tts?.stop()
                (requireActivity() as HomeActivity).open(R.id.patient_home)
            }
        }

        ui.action("Restart demo", compact = true) {
            change { model.restart() }
        }
    }

    private fun initializeSpeech() {
        val generation = ++speechGeneration
        speechReady = false

        tts = TextToSpeech(requireContext().applicationContext) { status ->
            activity?.runOnUiThread {
                if (generation != speechGeneration || view == null) {
                    return@runOnUiThread
                }

                val engine = tts ?: return@runOnUiThread

                // Use an already installed English voice that works offline.
                // Do not open downloads or request network setup.
                speechReady = runCatching {
                    if (status != TextToSpeech.SUCCESS) {
                        false
                    } else {
                        val voice = engine.voices.orEmpty()
                            .sortedBy { it.name }
                            .firstOrNull {
                                it.locale.language == Locale.ENGLISH.language &&
                                        !it.isNetworkConnectionRequired &&
                                        TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in
                                        it.features.orEmpty()
                            }

                        voice != null &&
                                engine.setVoice(voice) == TextToSpeech.SUCCESS
                    }
                }.getOrDefault(false)

                if (speechReady) {
                    engine.setOnUtteranceProgressListener(
                        object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) = Unit

                            override fun onDone(utteranceId: String?) = Unit

                            override fun onError(utteranceId: String?) {
                                handleSpeechError(generation)
                            }

                            override fun onError(
                                utteranceId: String?,
                                errorCode: Int
                            ) {
                                handleSpeechError(generation)
                            }
                        }
                    )
                }
            }
        }
    }

    private fun handleSpeechError(generation: Int) {
        activity?.runOnUiThread {
            if (generation == speechGeneration && view != null) {
                speechReady = false
                showSpeechHint()
            }
        }
    }

    private fun speak(message: String) {
        if (!allowed() || model.paused) return

        val engine = tts
        if (!speechReady || engine == null) {
            showSpeechHint()
            return
        }

        // Replace any earlier narration instead of speaking over it.
        engine.stop()

        val result = engine.speak(
            message,
            TextToSpeech.QUEUE_FLUSH,
            null,
            "demo-${++utteranceNumber}"
        )

        if (result == TextToSpeech.ERROR) {
            speechReady = false
            showSpeechHint()
        }
    }

    private fun showSpeechHint() {
        if (view == null) return

        Toast.makeText(
            requireContext(),
            "Narration isn't available right now. You can keep practicing.",
            Toast.LENGTH_LONG
        ).show()
    }

    override fun onPause() {
        // Stop narration when rotating, backgrounding, or leaving this page.
        tts?.stop()

        // The retry state remains in the ViewModel; do not reopen this dialog.
        dialog?.dismiss()
        dialog = null

        super.onPause()
    }

    override fun onDestroyView() {
        // Ignore callbacks from the old engine after the view has been destroyed.
        speechGeneration += 1
        speechReady = false
        tts?.stop()
        tts?.shutdown()
        tts = null
        content = null

        super.onDestroyView()
    }
}