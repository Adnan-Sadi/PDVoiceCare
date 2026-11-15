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
import com.example.final_project.ui.home.HomeActivity
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.util.Locale

class ClinicianDemoFragment : Fragment(R.layout.fragment_page) {

    private val host: HomeActivity
        get() = requireActivity() as HomeActivity

    private val repository: SupabaseUserRepository
        get() = (requireActivity().application as MHealthApplication)
            .userRepository

    private val drafts = mutableMapOf<String, String>()
    private val fields = linkedMapOf<String, TextInputEditText>()

    private data class PracticeDay(
        val date: String,
        val weekday: String,
        val record: DemoContent.SessionRecord?
    )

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
        render(view)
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
        val screenId = requireArguments().getInt("screen")

        // Preserve the existing role and patient-assignment checks.
        if (!host.canOpen(screenId, arguments)) return

        val user = DemoSession.user ?: return
        val content = view.findViewById<LinearLayout>(R.id.page_content)

        view.findViewById<TextView>(R.id.page_title).text =
            findNavController().graph.findNode(screenId)?.label

        val ui = DemoViews(this, content)

        if (screenId == R.id.clinician_patients) {
            demoLabel(ui)
            patients(ui, user)
            return
        }

        val patientId = arguments?.getString("patientId") ?: return
        val patient = repository.assignedPatient(user.id, patientId) ?: return

        ui.text(patient.name, size = 24f, heading = true)
        ui.text(patient.email, color = R.color.app_text_secondary)
        demoLabel(ui)

        when (screenId) {
            R.id.clinician_patient_overview -> overview(ui, patient)
            R.id.clinician_session -> sessionDetails(ui, patient)
            R.id.clinician_goals -> goals(ui)
            R.id.clinician_feedback -> feedback(ui, patient)
        }
    }

    private fun demoLabel(ui: DemoViews) {
        ui.text(
            "Demo data\n" +
                    DemoContent.dateLabel(DemoContent.today, full = true),
            size = 14f,
            color = R.color.app_text_secondary
        )
    }

    private fun patients(ui: DemoViews, user: AppUser) {
        val patients = repository.assignedPatients(user.id)

        if (patients.isEmpty()) {
            ui.card(getString(R.string.no_demo_patients))
        }

        patients.forEach { patient ->
            val latest = DemoContent.sessions(patient.id).firstOrNull()

            val details = if (latest == null) {
                "No practice recorded"
            } else {
                "Most recent practice: ${stamp(latest)}\n" +
                        "${latest.practicedPhrases} of " +
                        "${DemoContent.phraseGoal} phrases"
            }

            ui.card(
                "${patient.name} · Demo\n" +
                        "Demo patient\n" +
                        "$details\n" +
                        "${DemoContent.completedWeekdays(patient.id)} of 5 " +
                        "practice days completed this week\n\n" +
                        "View overview →"
            ).apply {
                isFocusable = true
                setOnClickListener {
                    open(patient, R.id.clinician_patient_overview)
                }
            }
        }

        // Keep the existing Add patient destination and behavior.
        ui.action(getString(R.string.nav_add_patient), primary = true) {
            host.open(R.id.clinician_add_patient)
        }
    }

    private fun overview(ui: DemoViews, patient: AppUser) {
        val historical = DemoContent.history(patient.id)
        val lastHistorical = historical.firstOrNull()
        val latest = DemoContent.sessions(patient.id).firstOrNull()

        ui.card(
            "Current practice plan\n" +
                    "Read 5 phrases per weekday\n" +
                    "About 2 minutes per session\n" +
                    "Voice-level target: ${DemoContent.thresholdDbfs} dBFS " +
                    "— demo target"
        )

        ui.action("Edit practice goals", primary = true) {
            open(patient, R.id.clinician_goals)
        }

        ui.action("Write feedback") {
            open(patient, R.id.clinician_feedback)
        }

        // Stack summaries so labels can wrap at narrow widths and large fonts.
        ui.card(
            "Last historical session\n" +
                    (lastHistorical?.let {
                        "${stamp(it)}\n" +
                                "${it.practicedPhrases} of 5 phrases · " +
                                DemoContent.durationLabel(it.durationSeconds)
                    } ?: "No historical session available")
        )

        val completed = DemoContent.completedWeekdays(patient.id)

        tint(
            ui.card(
                "Practice days completed this week\n" +
                        "$completed of 5 planned days completed\n" +
                        "Nov 2–6, 2026"
            ),
            R.color.app_success
        )

        ui.card(
            "Speaking time meeting target\n" +
                    "${percentage(latest)}\n" +
                    (latest?.let { "${stamp(it)}\n" } ?: "") +
                    "Share of speaking time at or above the assigned " +
                    "recorded-level target."
        )

        voiceHistory(ui, patient.id)
        practiceWeek(ui, patient.id)

        ui.text("Motion / tremor summary", size = 20f, heading = true)
        motion(ui, latest)

        ui.text("Recent sessions", size = 20f, heading = true)

        // Including today's run still leaves room for three historical sessions.
        val recent = DemoContent.sessions(patient.id).take(4)

        if (recent.isEmpty()) {
            ui.card("No sessions available")
        }

        recent.forEach { record ->
            sessionRow(ui, patient, record)
        }

        ui.text("Last Provided feedback", size = 20f, heading = true)

        val note = DemoContent.feedback(patient.id).firstOrNull()

        if (note == null) {
            ui.card("No clinician feedback available")
        } else {
            val author = repository.userById(note.authorId)?.name
                ?: "Demo clinician"

            ui.card(
                "$author\n" +
                        "${DemoContent.dateLabel(note.date)}, " +
                        DemoContent.timeLabel(
                            note.date,
                            note.hour,
                            note.minute
                        ) +
                        "\n${note.message}",
                note = true
            )
        }
    }

    private fun voiceHistory(ui: DemoViews, patientId: String) {
        val history = DemoContent.history(patientId).sortedBy { it.date }

        ui.text(
            "Recorded voice level across historical sessions",
            size = 20f,
            heading = true
        )

        if (history.isEmpty()) {
            ui.card("No historical voice results available")
            return
        }

        if (history.size == 1) {
            ui.text("One historical session available")
        }

        chart(
            ui = ui,
            samples = history.map {
                ClinicianChartView.Sample(
                    label = chartDate(it.date),
                    value = it.meanVoiceLevelDbfs?.toFloat()
                )
            },
            bars = false
        )

        ui.card(
            "Numerical summary\n" +
                    history.joinToString("\n") {
                        "${DemoContent.dateLabel(it.date)}: ${voiceLevel(it)}"
                    }
        )
    }

    private fun practiceWeek(ui: DemoViews, patientId: String) {
        ui.text("Daily practice completion", size = 20f, heading = true)

        val weekdays = listOf("Mon", "Tue", "Wed", "Thu", "Fri")
        val sessions = DemoContent.sessions(patientId)

        val days = weekdays.mapIndexed { index, weekday ->
            val date = "2026-11-0${index + 2}"

            PracticeDay(
                date = date,
                weekday = weekday,
                record = sessions.firstOrNull { it.date == date }
            )
        }

        val samples = days.map { day ->
            val upcoming = day.date > DemoContent.today

            val count = when {
                upcoming -> null
                day.record != null -> day.record.practicedPhrases.toFloat()
                day.date == DemoContent.today -> 0f
                else -> null
            }

            ClinicianChartView.Sample(
                label = "${day.weekday}\n${day.date.takeLast(1)}",
                value = count,
                upcoming = upcoming
            )
        }

        chart(ui, samples, bars = true)

        ui.text(
            "Outlined bars: Upcoming · —: No record\n" +
                    "Green bars: Goal completed",
            size = 16f,
            color = R.color.app_text_secondary
        )

        ui.card(
            "Week of Nov 2–6, 2026\n" +
                    days.joinToString("\n") { day ->
                        val result = when {
                            day.date > DemoContent.today -> "Upcoming"

                            day.record != null ->
                                "${day.record.practicedPhrases}/5 · " +
                                        DemoContent.status(day.record)

                            day.date == DemoContent.today ->
                                "0/5 · Not started"

                            else -> "No record"
                        }

                        "${day.weekday}, " +
                                "${DemoContent.dateLabel(day.date)}: $result"
                    }
        )
    }

    private fun sessionDetails(ui: DemoViews, patient: AppUser) {
        val record = DemoContent.session(
            patient.id,
            arguments?.getString("sessionId")
        )

        if (record == null) {
            // An invalid ID must not silently open some other session.
            ui.card("Session unavailable\nNo matching session for this patient.")

            ui.action("Back") {
                findNavController().navigateUp()
            }
            return
        }

        ui.text(stamp(record), size = 20f, heading = true)

        ui.card(
            "Session summary\n" +
                    "${DemoContent.recordDetails(record)}\n\n" +
                    "Mean recorded voice level: ${voiceLevel(record)}\n" +
                    "Speaking time meeting target: ${percentage(record)}\n" +
                    "Assigned demo target: " +
                    "${DemoContent.thresholdDbfs} dBFS"
        )

        ui.text(
            "Share of speaking time at or above the assigned " +
                    "recorded-level target."
        )

        ui.text("Available voice result", size = 20f, heading = true)

        if (record.meanVoiceLevelDbfs == null) {
            ui.card(unavailable(record))
        } else {
            chart(
                ui,
                listOf(
                    ClinicianChartView.Sample(
                        chartDate(record.date),
                        record.meanVoiceLevelDbfs.toFloat()
                    )
                ),
                bars = false
            )

            ui.card(
                "Session mean\n" +
                        "${stamp(record)}: ${voiceLevel(record)}"
            )
        }

        ui.text("Motion / tremor result", size = 20f, heading = true)
        motion(ui, record)

        ui.action("Write feedback", primary = true) {
            open(patient, R.id.clinician_feedback)
        }
    }

    private fun motion(
        ui: DemoViews,
        record: DemoContent.SessionRecord?
    ) {
        val result = record?.motion
        val date = record?.let { stamp(it) } ?: "No recorded session"

        if (result == null) {
            val message = if (record?.date == DemoContent.today) {
                "Not available for this demo run"
            } else {
                "Motion result not provided\nNot available"
            }

            ui.card("$date\n$message")
            return
        }

        val flag = if (result.possiblePattern) {
            "Possible tremor pattern"
        } else {
            "No tremor pattern flagged"
        }

        val frequency = result.dominantFrequencyHz?.let {
            "\nDominant motion frequency: " +
                    String.format(Locale.US, "%.1f Hz", it)
        }.orEmpty()

        val card = ui.card(
            "$date\n" +
                    "$flag$frequency\n" +
                    "${result.holdingContext}\n"
        )

        if (result.possiblePattern) {
            tint(
                card,
                R.color.app_attention,
                R.color.app_attention_container
            )
        } else {
            tint(card, R.color.app_primary)
        }
    }

    private fun sessionRow(
        ui: DemoViews,
        patient: AppUser,
        record: DemoContent.SessionRecord
    ) {
        ui.card(
            "${stamp(record)}\n" +
                    "${record.practicedPhrases} of 5 phrases · " +
                    "${DemoContent.durationLabel(record.durationSeconds)}\n" +
                    "${DemoContent.status(record)}\n\n" +
                    "View session →"
        ).apply {
            isFocusable = true
            setOnClickListener {
                open(patient, R.id.clinician_session, record)
            }
        }
    }

    private fun goals(ui: DemoViews) {
        ui.text("Practice goal preview", size = 20f, heading = true)

        field(
            ui,
            "goal",
            "Goal description",
            "Read 5 phrases per weekday",
            multiline = true
        )
        field(ui, "count", "Phrases per session", "5")
        field(ui, "days", "Practice days", "Monday–Friday")
        field(ui, "length", "Approximate session length", "2 minutes")
        field(
            ui,
            "target",
            "Recorded voice-level target (dBFS) — demo value",
            DemoContent.thresholdDbfs.toString()
        )

        ui.action("Preview changes", primary = true) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Practice goal preview")
                .setMessage(
                    "Goal: ${entered("goal")}\n\n" +
                            "Phrases per session: ${entered("count")}\n\n" +
                            "Practice days: ${entered("days")}\n\n" +
                            "Approximate session length: " +
                            "${entered("length")}\n\n" +
                            "Recorded voice-level target: " +
                            "${entered("target")} dBFS — demo value\n\n" +
                            "Demo preview only — no care plan has been changed"
                )
                .setNegativeButton("Back to editing", null)
                .show()
        }

        ui.action("Cancel") {
            findNavController().navigateUp()
        }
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

        ui.action("Preview feedback", primary = true) {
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
        bars: Boolean
    ) {
        ui.text(
            "Simulated measurements",
            size = 14f,
            color = R.color.app_text_secondary
        )

        ui.text(
            if (bars) {
                "Phrases practiced"
            } else {
                "Recorded voice level (dBFS)"
            }
        )

        ui.text(
            if (bars) {
                "Dashed reference line: Target 5 phrases"
            } else {
                "Dashed reference line: Demo target: " +
                        "${DemoContent.thresholdDbfs} dBFS"
            },
            size = 16f,
            color = R.color.app_text_secondary
        )

        // Wider charts remain readable at large system font sizes.
        val scroll = HorizontalScrollView(requireContext()).apply {
            isFillViewport = true
            isHorizontalScrollBarEnabled = true

            addView(
                ClinicianChartView(requireContext(), samples, bars),
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        ui.put(scroll)

        ui.text(
            if (bars) {
                "Practice day · Nov 2–6, 2026"
            } else {
                "Session date"
            },
            size = 16f,
            color = R.color.app_text_secondary
        )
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

    private fun stamp(record: DemoContent.SessionRecord): String {
        return "${DemoContent.dateLabel(record.date)}, " +
                DemoContent.timeLabel(record.date, record.hour, record.minute)
    }

    private fun chartDate(date: String): String {
        return DemoContent.dateLabel(date)
            .substringBefore(",")
            .replace(" ", "\n")
    }

    private fun unavailable(record: DemoContent.SessionRecord?): String {
        return if (record?.date == DemoContent.today) {
            "Not available for this demo run"
        } else {
            "Not available"
        }
    }

    private fun voiceLevel(record: DemoContent.SessionRecord?): String {
        return record?.meanVoiceLevelDbfs?.let {
            String.format(Locale.US, "%.1f", it)
                .removeSuffix(".0") + " dBFS"
        } ?: unavailable(record)
    }

    private fun percentage(record: DemoContent.SessionRecord?): String {
        return record?.speakingTimeMeetingTargetPercent?.let {
            "$it%"
        } ?: unavailable(record)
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