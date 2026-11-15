package com.example.final_project.ui.patient

import android.os.Bundle
import android.view.View
import android.widget.CalendarView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.example.final_project.MHealthApplication
import com.example.final_project.R
import com.example.final_project.data.demo.DemoContent
import com.example.final_project.data.model.UserRole
import com.example.final_project.session.DemoSession
import com.example.final_project.ui.common.DemoViews
import com.example.final_project.ui.home.HomeActivity
import java.util.Calendar

class PatientDemoFragment : Fragment(R.layout.fragment_page) {

    private var selectedDate = DemoContent.today

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedDate = savedInstanceState?.getString("selectedDate")
            ?: DemoContent.today
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("selectedDate", selectedDate)
        super.onSaveInstanceState(outState)
    }

    private fun render() {
        val view = view ?: return
        val host = requireActivity() as HomeActivity
        val screenId = requireArguments().getInt("screen")

        // Keep the same access checks used by the original shared fragment.
        if (!host.canOpen(screenId, arguments)) return

        val user = DemoSession.user ?: return
        val repository = (requireActivity().application as MHealthApplication)
            .userRepository

        val content = view.findViewById<LinearLayout>(R.id.page_content)

        // Keep the original page title and replace only this page's demo content.
        if (content.childCount > 1) {
            content.removeViews(1, content.childCount - 1)
        }

        view.findViewById<TextView>(R.id.page_title).text =
            findNavController().graph.findNode(screenId)?.label

        val ui = DemoViews(this, content)

        fun clinicianName(id: String?): String {
            return id?.let { repository.userById(it) }
                ?.takeIf { it.role == UserRole.CLINICIAN }
                ?.name
                ?: "Your clinician"
        }

        fun noteText(note: DemoContent.FeedbackNote): String {
            return "${DemoContent.dateLabel(note.date)}, " +
                    DemoContent.timeLabel(note.date, note.hour, note.minute) +
                    "\n${clinicianName(note.authorId)}\n${note.message}"
        }

        fun currentPlan(): String {
            return "Current plan\n" +
                    "Read 5 phrases today\n" +
                    "One short session each weekday\n" +
                    "About 2 minutes\n" +
                    "Clinician: ${clinicianName(user.assignedClinicianId)}"
        }

        fun weekText(): String {
            return "This week\n" +
                    "${DemoContent.completedWeekdays(user.id)} of 5 " +
                    "planned practice days completed."
        }

        when (screenId) {
            R.id.patient_home -> {
                ui.text(getString(R.string.welcome_name, user.name))

                ui.text(
                    "Demo data · ${DemoContent.dateLabel(DemoContent.today, true)}",
                    size = 14f,
                    color = R.color.app_text_secondary
                )

                val completed = DemoContent.completedToday(user.id)

                ui.card(
                    "Today's practice\n" +
                            "Read 5 phrases today\n" +
                            "About 2 minutes\n" +
                            "$completed of 5 phrases completed",
                    completed = completed
                )

                ui.action("Start practice", primary = true) {
                    host.open(R.id.patient_practice)
                }

                ui.card(weekText())

                ui.text(
                    "Latest clinician feedback",
                    size = 20f,
                    heading = true
                )

                val latestNote = DemoContent.feedback(user.id).firstOrNull()

                if (latestNote != null) {
                    ui.card(noteText(latestNote), note = true)
                } else {
                    ui.card("No clinician feedback yet.")
                }
            }

            R.id.patient_progress -> {
                ui.text(
                    "Demo data · ${DemoContent.dateLabel(DemoContent.today, true)}",
                    size = 14f,
                    color = R.color.app_text_secondary
                )

                ui.card(weekText())
                ui.text("Practice calendar", size = 20f, heading = true)

                val calendar = CalendarView(requireContext()).apply {
                    firstDayOfWeek = Calendar.MONDAY
                    setDate(DemoContent.millis(selectedDate), false, true)
                    contentDescription = "Practice calendar"
                }
                ui.put(calendar)

                val summary = ui.card(
                    DemoContent.daySummary(user.id, selectedDate)
                ).findViewById<TextView>(R.id.card_text)

                calendar.setOnDateChangeListener { _, year, month, day ->
                    selectedDate = DemoContent.dateKey(year, month, day)
                    summary.text = DemoContent.daySummary(user.id, selectedDate)
                }

                ui.text("Recent practice", size = 20f, heading = true)

                val records = DemoContent.sessions(user.id)

                if (records.isEmpty()) {
                    ui.card("No practice recorded")
                }

                records.forEach { record ->
                    ui.card(
                        "${DemoContent.dateLabel(record.date)}, " +
                                DemoContent.timeLabel(
                                    record.date,
                                    record.hour,
                                    record.minute
                                ) +
                                "\n${DemoContent.recordDetails(record)}"
                    )
                }
            }

            R.id.patient_feedback -> {
                ui.text(
                    "Demo data",
                    size = 14f,
                    color = R.color.app_text_secondary
                )

                ui.card(currentPlan())

                val notes = DemoContent.feedback(user.id)

                if (notes.isEmpty()) {
                    ui.card("No clinician feedback yet.")
                }

                notes.forEach { note ->
                    ui.card(noteText(note), note = true)
                }
            }
        }
    }
}