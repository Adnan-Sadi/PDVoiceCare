package com.example.final_project.ui.clinician

import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.appcompat.widget.TooltipCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.example.final_project.MHealthApplication
import com.example.final_project.R
import com.example.final_project.data.demo.DemoContent
import com.example.final_project.data.model.AppUser
import com.example.final_project.data.repository.SupabaseUserRepository
import com.example.final_project.session.DemoSession
import com.example.final_project.ui.common.DemoViews
import com.example.final_project.ui.common.UiTone
import com.example.final_project.ui.home.HomeActivity
import com.google.android.material.card.MaterialCardView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.util.Locale
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.final_project.data.model.PracticePlan
import com.example.final_project.data.model.PracticeStatistics
import com.example.final_project.data.model.SavedPracticeSession
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId


class ClinicianDemoFragment : Fragment(R.layout.fragment_page) {

    private val host: HomeActivity
        get() = requireActivity() as HomeActivity

    private val repository: SupabaseUserRepository
        get() = (requireActivity().application as MHealthApplication)
            .userRepository

    private val model by lazy {
        ViewModelProvider(this)[ClinicianViewModel::class.java]
    }

    private val drafts = mutableMapOf<String, String>()
    private val fields = linkedMapOf<String, TextInputEditText>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Restore drafts only for the patient who owns this screen.
        if (savedInstanceState?.getString("draftPatientId") ==
            arguments?.getString("patientId")
        ) {
            savedInstanceState?.getBundle("drafts")?.let { saved ->
                saved.keySet().forEach { key ->
                    drafts[key] = saved.getString(key).orEmpty()
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.state.collect { render(view) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val user = DemoSession.user ?: return
        model.refresh(user.id, arguments?.getString("patientId"), arguments?.getString("sessionId"))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        captureDraft()

        outState.putString(
            "draftPatientId",
            arguments?.getString("patientId")
        )

        outState.putBundle(
            "drafts",
            Bundle().apply {
                drafts.forEach { (key, value) ->
                    putString(key, value)
                }
            }
        )

        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        // Keep text if Navigation recreates this view after going back.
        captureDraft()
        fields.clear()
        super.onDestroyView()
    }

    private fun captureDraft() {
        fields.forEach { (key, field) ->
            drafts[key] = field.text?.toString().orEmpty()
        }
    }

    private fun render(view: View) {
        captureDraft()
        fields.clear()
        val screenId = requireArguments().getInt("screen")

        // Preserve the existing role and patient-assignment checks.
        if (!host.canOpen(screenId, arguments)) return

        val user = DemoSession.user ?: return
        val content = view.findViewById<LinearLayout>(R.id.page_content)
        if (content.childCount > 1) content.removeViews(1, content.childCount - 1)
        view.findViewById<TextView>(R.id.page_title).text =
            findNavController().graph.findNode(screenId)?.label
        val ui = DemoViews(this, content)
        val state = model.state.value

        view.findViewById<MaterialButton>(R.id.page_refresh).apply {
            visibility = View.VISIBLE
            isEnabled = !state.loading && !state.saving
            contentDescription = if (screenId == R.id.clinician_goals) {
                "Discard edits and reload"
            } else {
                "Refresh"
            }
            TooltipCompat.setTooltipText(this, contentDescription)
            setOnClickListener {
                fields.clear()
                drafts.clear()
                refresh()
            }
        }

        if (state.loading) {
            ui.text("Loading saved patient information…")
            return
        }
        state.error?.let { ui.notice(it, UiTone.ERROR) }
        state.message?.let { ui.notice(it, UiTone.SUCCESS) }

        if (screenId == R.id.clinician_patients) {
            patients(ui, user)
            return
        }
        val patientId = arguments?.getString("patientId") ?: return
        val patient = repository.assignedPatient(user.id, patientId) ?: return
        ui.text(patient.name, size = 24f, heading = true)

        when (screenId) {
            R.id.clinician_patient_overview -> overview(ui, patient)
            R.id.clinician_session -> sessionDetails(ui, patient)
            R.id.clinician_goals -> goals(ui)
            R.id.clinician_feedback -> feedback(ui, patient)
        }
    }

    private fun patients(ui: DemoViews, user: AppUser) {
        val patients = model.state.value.patients
        if (patients.isEmpty()) ui.card("No assigned patients yet.")
        patients.forEach { patient ->
            ui.card(
                "${patient.name}\nView practice plan and saved sessions →",
                tone = UiTone.INFO
            ).apply {
                isFocusable = true
                setOnClickListener { open(patient, R.id.clinician_patient_overview) }
            }
        }
        ui.action(getString(R.string.nav_add_patient), primary = true) {
            host.open(R.id.clinician_add_patient)
        }
    }

    private fun overview(ui: DemoViews, patient: AppUser) {
        val state = model.state.value
        state.plan?.let { plan ->
            ui.card(
                "Current practice plan\n" +
                        "${plan.dailyGoal} phrases per day\n" +
                        "Assigned speaking target: ${level(plan.targetDbfs)}",
                tone = UiTone.INFO
            )
        }
        ui.card(
            "Recent recorded voice levels\n" +
                    "Latest session mean: ${level(state.sessions.firstOrNull()?.meanVoiceLevelDbfs)}\n" +
                    "Average of latest 7 valid session means: " +
                    level(PracticeStatistics.recentSessionMean(state.sessions)),
            tone = UiTone.INFO
        )
        ui.action("Edit practice goals", primary = true) {
            open(patient, R.id.clinician_goals)
        }
        ui.action("Preview feedback (demo)", tone = UiTone.NOTE) {
            open(patient, R.id.clinician_feedback)
        }
        voiceHistory(ui, patient.id)
        practiceWeek(ui, patient.id)
        ui.text("Motion / tremor summary", size = 20f, heading = true)
        state.sessions.firstOrNull()?.let { ui.text("Latest session · ${stamp(it)}", size = 16f) }
        motion(ui)
        ui.text("Session history", size = 20f, heading = true)
        if (state.sessions.isEmpty()) ui.card("No saved sessions yet.")
        state.sessions.forEach { sessionRow(ui, patient, it) }
    }

    private fun voiceHistory(ui: DemoViews, patientId: String) {
        val state = model.state.value
        val history = state.sessions.take(14).reversed()
        ui.text("Recent session means", size = 20f, heading = true)
        if (history.isEmpty()) return
        chart(
            ui,
            history.map {
                ClinicianChartView.Sample(chartDate(it.practiceDate), it.meanVoiceLevelDbfs?.toFloat())
            },
            bars = false,
            reference = state.plan?.targetDbfs?.toFloat()
        )
        ui.notice("Dashed amber line: current assigned target. Each session retains its original target.", UiTone.ATTENTION, size = 16f)
    }

    private fun practiceWeek(ui: DemoViews, patientId: String) {
        ui.text("Daily practice — last 7 days", size = 20f, heading = true)
        val today = LocalDate.now()
        val daily = model.state.value.daily.associateBy { it.date }
        (6 downTo 0).forEach { offset ->
            val date = today.minusDays(offset.toLong()).toString()
            val day = daily[date]
            ui.card(
                DemoContent.dateLabel(date) + "\n" +
                        if (day == null) "No saved practice"
                        else "${day.practicedPhrases}/${day.goal} phrases · ${day.targetsMet} reached target",
                tone = when {
                    day == null -> UiTone.NEUTRAL
                    day.practicedPhrases >= day.goal -> UiTone.SUCCESS
                    else -> UiTone.INFO
                }
            )
        }
    }

    private fun sessionDetails(ui: DemoViews, patient: AppUser) {
        val state = model.state.value
        val sessionId = arguments?.getString("sessionId")
        val record = if (sessionId == null) state.sessions.firstOrNull()
            else state.sessions.firstOrNull { it.id == sessionId }
        if (record == null) {
            // An invalid ID must not silently open some other session.
            ui.card("Session unavailable\nNo matching session for this patient.")
            return
        }
        ui.text(stamp(record), size = 20f, heading = true)
        ui.card(
            "Session summary\n" +
                    "${record.practicedPhrases}/${record.phraseCount} phrases practiced\n" +
                    "${record.targetsMet ?: "—"} phrases reached target\n" +
                    "Duration: ${DemoContent.durationLabel(record.durationSeconds)}\n" +
                    "Status: ${record.status.replace('_', ' ')}\n" +
                    "Mean recorded voice level: ${level(record.meanVoiceLevelDbfs)}\n" +
                    "Assigned target for this session: ${level(record.targetDbfs)}\n" +
                    "Speaking time meeting target: " +
                    (record.speakingTimeMeetingTargetPercent?.let { "$it%" } ?: "No reading"),
            tone = UiTone.INFO,
            metric = "${record.practicedPhrases} of ${record.phraseCount} phrases practiced"
        )
        ui.text("Phrase attempts", size = 20f, heading = true)
        if (state.attempts.isEmpty()) ui.card("No finished attempts saved.")
        state.attempts.forEach { attempt ->
            ui.card(
                "Phrase ${attempt.phraseIndex} · Attempt ${attempt.number}\n" +
                        "${attempt.phrase}\n" +
                        "Recorded level: ${level(attempt.levelDbfs)}\n" +
                        "Target: ${level(attempt.targetDbfs)}\n" +
                        "Detected speech: ${attempt.retainedMs} ms\n" +
                        "Result: ${attempt.outcome.replace('_', ' ')}\n" +
                        "Word check: ${attempt.recognitionStatus.replace('_', ' ')}" +
                        (attempt.transcript?.let { "\nRecognized: $it" } ?: ""),
                tone = if (attempt.outcome == "target_reached") UiTone.SUCCESS else UiTone.ATTENTION
            )
        }
        ui.text("Motion / tremor result", size = 20f, heading = true)
        motion(ui)
    }

    private fun motion(ui: DemoViews) {
        val state = model.state.value
        state.tremorError?.let {
            ui.notice(it, UiTone.ERROR, size = 16f)
            return
        }
        val analysis = state.tremorAnalysis
        val tone = when {
            analysis == null || analysis.windows.isEmpty() -> UiTone.INFO
            analysis.positiveWindows > 0 -> UiTone.ATTENTION
            else -> UiTone.SUCCESS
        }
        ui.notice(analysis?.summary ?: "Insufficient data", tone)
        if (analysis == null) {
            ui.text("No motion analysis was saved for this session.", size = 16f)
        } else {
            ui.text(
                "${analysis.positiveWindows} positive windows out of ${analysis.windows.size} analyzed",
                size = 18f, color = tone.foreground
            )
            analysis.reason?.let { ui.text(it, size = 16f) }
            if (analysis.windows.isNotEmpty()) {
                val scroll = HorizontalScrollView(requireContext()).apply {
                    isFillViewport = true
                    addView(TremorChartView(requireContext(), analysis), FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ))
                }
                ui.put(scroll)
                ui.text(
                    "1 = possible tremor (highlighted) · 0 = not detected\n" +
                            "Blank intervals were excluded or not analyzed. Time includes pauses.",
                    size = 16f
                )
            }
        }
        ui.text(
            "Experimental prototype · score ≥ 0.5.",
            size = 16f, color = R.color.app_text_secondary
        )
    }

    private fun sessionRow(ui: DemoViews, patient: AppUser, record: SavedPracticeSession) {
        ui.card(
            "${stamp(record)}\n" +
                    "${record.practicedPhrases}/${record.phraseCount} phrases · " +
                    "${DemoContent.durationLabel(record.durationSeconds)}\n" +
                    "Mean level: ${level(record.meanVoiceLevelDbfs)}\n\nView session →",
            tone = UiTone.INFO
        ).apply {
            isFocusable = true
            setOnClickListener {
                host.open(
                    R.id.clinician_session,
                    bundleOf("patientId" to patient.id, "sessionId" to record.id)
                )
            }
        }
    }

    private fun goals(ui: DemoViews) {
        val state = model.state.value
        val plan = state.plan ?: return
        val count = drafts["count"]?.toIntOrNull()?.coerceIn(1, PracticePlan.maximumPhrases)
            ?: plan.phrases.size
        ui.text("Assigned practice plan", size = 20f, heading = true)
        ui.card(
            "Average of latest 7 valid session means\n" +
                    level(PracticeStatistics.recentSessionMean(state.sessions)),
            tone = UiTone.INFO
        )
        field(ui, "target", "Assigned speaking target (dBFS)", plan.targetDbfs.toString())
        fields.getValue("target").inputType = InputType.TYPE_CLASS_NUMBER or
                InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        ui.notice("$count phrases per session and daily goal", UiTone.INFO)
        repeat(count) { index ->
            field(
                ui, "phrase_$index", "Phrase ${index + 1}",
                plan.phrases.getOrNull(index).orEmpty(), multiline = true
            )
        }
        ui.action("Add phrase", tone = UiTone.INFO) {
            captureDraft()
            drafts["count"] = (count + 1).toString()
            render(requireView())
        }.isEnabled = !state.saving && count < PracticePlan.maximumPhrases
        ui.action("Remove last phrase", tone = UiTone.ERROR) {
            captureDraft()
            drafts["count"] = (count - 1).toString()
            render(requireView())
        }.isEnabled = !state.saving && count > 1

        ui.text("Changes apply to the next session. A daily goal already started keeps its original count.")
        ui.action(if (state.saving) "Saving…" else "Save practice plan", primary = true) {
            captureDraft()
            val target = entered("target").toDoubleOrNull()
            if (target == null || !target.isFinite()) {
                MaterialAlertDialogBuilder(requireContext())
                    .setMessage("Enter a numeric speaking target in dBFS.")
                    .setPositiveButton("OK", null).show()
            } else {
                model.savePlan(
                    plan.copy(
                        targetDbfs = target,
                        dailyGoal = count,
                        phrases = List(count) { entered("phrase_$it").trim() }
                    )
                )
            }
        }.isEnabled = !state.saving
        fields.values.forEach { it.isEnabled = !state.saving }
        ui.action("Back") { findNavController().navigateUp() }
    }

    private fun feedback(ui: DemoViews, patient: AppUser) {
        val example = DemoContent.feedback(patient.id)
            .firstOrNull()?.message
            ?: "Thank you for practicing. Take your time between phrases."

        val messageLayout = field(
            ui,
            "message",
            "Feedback message",
            example,
            multiline = true
        )

        fields.getValue("message").minLines = 5

        ui.action("Preview feedback", primary = true, tone = UiTone.NOTE) {
            val message = entered("message").trim()

            if (message.isEmpty()) {
                messageLayout.error = "Enter a message to preview."
                fields.getValue("message").requestFocus()
            } else {
                messageLayout.error = null

                MaterialAlertDialogBuilder(requireContext())
                    .setTitle("Feedback preview")
                    .setMessage(
                        "Recipient: ${patient.name}\n\n" +
                                "$message\n\n" +
                                "Demo preview — feedback has not been sent"
                    )
                    .setNegativeButton("Back to editing", null)
                    .show()
            }
        }

        ui.action("Cancel") {
            findNavController().navigateUp()
        }
    }

    private fun field(
        ui: DemoViews,
        key: String,
        label: String,
        initial: String,
        multiline: Boolean = false
    ): TextInputLayout {
        val labelView = ui.text(label)

        val layout = layoutInflater.inflate(
            R.layout.view_clinician_field,
            null,
            false
        ) as TextInputLayout

        val input = layout.findViewById<TextInputEditText>(
            R.id.clinician_input
        )

        // Unique IDs let each wrapping label identify the correct input.
        input.id = View.generateViewId()
        labelView.labelFor = input.id

        input.inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0

        input.setSingleLine(!multiline)

        if (multiline) {
            input.minLines = 2
            input.gravity = Gravity.TOP or Gravity.START
        }

        input.setText(drafts[key] ?: initial)
        fields[key] = input
        ui.put(layout)

        return layout
    }

    private fun entered(key: String): String {
        return fields.getValue(key).text?.toString().orEmpty()
    }

    private fun chart(
        ui: DemoViews,
        samples: List<ClinicianChartView.Sample>,
        bars: Boolean,
        reference: Float? = null
    ) {
        ui.text(if (bars) "Phrases practiced" else "Recorded voice level (dBFS)")
        // Wider charts remain readable at large system font sizes.
        val scroll = HorizontalScrollView(requireContext()).apply {
            isFillViewport = true
            isHorizontalScrollBarEnabled = true
            addView(
                ClinicianChartView(requireContext(), samples, bars, reference),
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        ui.put(scroll)
        ui.text("Session date", size = 16f, color = R.color.app_text_secondary)
    }

    private fun open(
        patient: AppUser,
        destination: Int,
        record: DemoContent.SessionRecord? = null
    ) {
        val args = bundleOf("patientId" to patient.id)

        record?.let {
            args.putString("sessionId", it.id)
        }

        host.open(destination, args)
    }

    private fun stamp(record: SavedPracticeSession): String {
        val date = OffsetDateTime.parse(record.startedAt)
            .atZoneSameInstant(ZoneId.of(record.zoneId))
        return "${DemoContent.dateLabel(record.practiceDate)}, " +
                date.toLocalTime().withSecond(0).withNano(0).toString()
    }

    private fun level(value: Double?): String =
        value?.let { String.format(Locale.US, "%.1f dBFS", it) } ?: "No reading"

    private fun chartDate(date: String): String {
        return DemoContent.dateLabel(date)
            .substringBefore(",")
            .replace(" ", "\n")
    }

    private fun tint(
        card: MaterialCardView,
        stroke: Int,
        background: Int? = null
    ) {
        card.strokeColor = ContextCompat.getColor(requireContext(), stroke)
        card.strokeWidth = (
                resources.displayMetrics.density + 0.5f
                ).toInt()

        background?.let {
            card.setCardBackgroundColor(
                ContextCompat.getColor(requireContext(), it)
            )
        }
    }
}