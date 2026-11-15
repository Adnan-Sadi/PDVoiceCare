package com.example.final_project.ui.patient

import android.os.Bundle
import android.view.View
import android.widget.CalendarView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.example.final_project.MHealthApplication
import com.example.final_project.R
import com.example.final_project.data.demo.DemoContent
import com.example.final_project.data.model.UserRole
import com.example.final_project.session.DemoSession
import com.example.final_project.ui.common.DemoViews
import com.example.final_project.ui.home.HomeActivity
import java.time.DayOfWeek
import java.time.OffsetDateTime
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.Calendar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import android.util.Log

class PatientDemoFragment : Fragment(R.layout.fragment_page) {

    // Use the phone's current local day, rather than the fixed date in the demo fixtures.
    private val today: String
        get() = LocalDate.now().toString()

    // Calendar selection kept when this screen is recreated.
    private var selectedDate = today
    // Live Supabase sessions converted to the existing display model for dates and summary cards.
    private var practiceRecords =
        emptyList<DemoContent.SessionRecord>()

    // Each date maps to practiced-phrase count and target-reaching phrase count.
    private var dailyCounts =
        emptyMap<String, Pair<Int, Int>>()

    // Clear cached results if this fragment is shown for a different signed-in patient.
    private var dataPatientId: String? = null
    // Distinguish an empty history from history that has not loaded yet.
    private var dataLoaded = false
    // Show a refresh error while keeping any earlier successfully loaded results.
    private var dataError = false
    // Target from the current plan, displayed with the patient's plan details.
    private var targetDbfs: Double? = null
    // Cancel an older refresh before starting another one.
    private var progressJob: Job? = null

    // date is a local YYYY-MM-DD key matching practice_daily_progress.
    private fun daySummary(date: String): String {
        if (!dataLoaded) {
            return "Practice progress is not loaded."
        }

        val counts = dailyCounts[date] ?: (0 to 0)

        return DemoContent.dateLabel(date) + "\n" +
                if (date > today) {
                    "Upcoming"
                } else {
                    counts.first.toString() +
                            " of 5 phrases practiced\n" +
                            counts.second +
                            " phrases reached their speaking target"
                }
    }

    // Refresh on return from practice so uploaded results appear on Home and Progress.
    private fun refreshPractice() {
        val user = DemoSession.user ?: return

        if (dataPatientId != user.id) {
            practiceRecords = emptyList()
            dailyCounts = emptyMap()
            dataLoaded = false
            targetDbfs = null
            dataPatientId = user.id
        }

        progressJob?.cancel()

        progressJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val repository =
                    (requireActivity().application as MHealthApplication)
                        .speechRepository

                Log.d("PracticeProgress", "Loading sessions")
                val sessions = repository.sessions(user.id)

                Log.d("PracticeProgress", "Loading daily progress")
                val progress = repository.dailyProgress(user.id)

                Log.d("PracticeProgress", "Loading practice plan")
                val plan = repository.loadPlan(user.id)

                Log.d("PracticeProgress", "Parsing returned practice data")

                if (DemoSession.user?.id != user.id) {
                    return@launch
                }

                targetDbfs = plan.targetDbfs

                practiceRecords = List(
                    sessions.length()
                ) { index ->
                    val row = sessions.getJSONObject(index)

                    // Use the recording's time zone when displaying its UTC timestamp.
                    val zone = row.optString("zone_id")
                        .takeIf {
                            it.isNotBlank() && it != "null"
                        } ?: ZoneId.systemDefault().id

                    val date = OffsetDateTime.parse(
                        row.getString("started_at"))
                                .atZoneSameInstant(ZoneId.of(zone))

                    DemoContent.SessionRecord(
                        date = row.optString("practice_date")
                            .takeIf {
                                it.isNotBlank() && it != "null"
                            } ?: date.toLocalDate().toString(),
                        hour = date.hour,
                        minute = date.minute,
                        practicedPhrases = row.getInt(
                            "practiced_phrases"
                        ),
                        durationSeconds = row.getInt(
                            "duration_seconds"
                        ),
                        meanVoiceLevelDbfs = row.optDouble(
                            "mean_voice_level_dbfs"
                        ).takeIf {
                            it.isFinite()
                        },
                        speakingTimeMeetingTargetPercent =
                            if (
                                row.isNull(
                                    "speaking_time_meeting_target_percent"
                                )
                            ) {
                                null
                            } else {
                                row.getInt(
                                    "speaking_time_meeting_target_percent"
                                )
                            },
                        finalTargetsMet = if (
                            row.isNull("targets_met")
                        ) {
                            null
                        } else {
                            row.getInt("targets_met")
                        },
                        simulated = false
                    )
                }.sortedByDescending {
                    it.date + "-" +
                            it.hour.toString().padStart(2, '0') +
                            "-" +
                            it.minute.toString().padStart(2, '0')
                }

                dailyCounts =
                    (0 until progress.length()).associate { index ->
                        val row = progress.getJSONObject(index)

                        row.getString("practice_date") to (
                                row.getInt("practiced_phrases") to
                                        row.getInt("targets_met")
                                )
                    }

                dataLoaded = true
                dataError = false
                render()
            } catch (exception: CancellationException) {
                throw exception
            }  catch (exception: Exception) {
                // Keep the actual error in Logcat so we can identify the failed request or row.
                Log.e("PracticeProgress", "Practice refresh failed", exception)

                dataError = true
                render()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        selectedDate =
            savedInstanceState?.getString("selectedDate")
                ?: today
    }

    override fun onResume() {
        super.onResume()
        refreshPractice()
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

        val repository =
            (requireActivity().application as MHealthApplication)
                .userRepository

        val content = view.findViewById<LinearLayout>(
            R.id.page_content
        )

        // Keep the original page title and replace only this page's demo content.
        if (content.childCount > 1) {
            content.removeViews(
                1,
                content.childCount - 1
            )
        }

        view.findViewById<TextView>(
            R.id.page_title
        ).text = findNavController()
            .graph
            .findNode(screenId)
            ?.label

        val ui = DemoViews(this, content)

        fun clinicianName(id: String?): String {
            return id?.let {
                repository.userById(it)
            }?.takeIf {
                it.role == UserRole.CLINICIAN
            }?.name ?: "Your clinician"
        }

        fun noteText(
            note: DemoContent.FeedbackNote
        ): String {
            return "${DemoContent.dateLabel(note.date)}, " +
                    DemoContent.timeLabel(
                        note.date,
                        note.hour,
                        note.minute
                    ) +
                    "\n${clinicianName(note.authorId)}\n" +
                    note.message
        }

        fun currentPlan(): String {
            return "Current plan\n" +
                    "Read 5 phrases today\n" +
                    "One short session each weekday\n" +
                    "Speaking target: " +
                    (targetDbfs?.toString() ?: "not loaded") +
                    " dBFS\n" +
                    "About 2 minutes\n" +
                    "Clinician: " +
                    clinicianName(user.assignedClinicianId)
        }

        // The existing weekly plan counts completed weekday goals from Monday through today.
        fun weekText(): String {
            if (!dataLoaded) {
                return "Practice progress is not loaded."
            }

            val weekStart = LocalDate.now().with(
                TemporalAdjusters.previousOrSame(
                    DayOfWeek.MONDAY
                )
            )

            val completed = dailyCounts.count { (date, counts) ->
                val day = LocalDate.parse(date)

                day >= weekStart &&
                        day <= LocalDate.now() &&
                        day.dayOfWeek.value <= 5 &&
                        counts.first >= 5
            }

            return "This week\n" + completed +
                    " of 5 planned practice days completed."
        }

        if (dataError) {
            ui.text(
                "Saved practice could not be refreshed. " +
                        "Check your connection."
            )

            ui.action("Retry loading practice") {
                refreshPractice()
            }
        } else if (!dataLoaded) {
            ui.text("Loading saved practice…")
        }

        when (screenId) {
            R.id.patient_home -> {
                ui.text(
                    getString(
                        R.string.welcome_name,
                        user.name
                    )
                )

                ui.text(
                    "Practice · ${DemoContent.dateLabel(today, true)}",
                    size = 14f,
                    color = R.color.app_text_secondary
                )

                val completed =
                    dailyCounts[today]?.first ?: 0

                ui.card(
                    "Today's practice\n" +
                            "Read 5 phrases today\n" +
                            "About 2 minutes\n" +
                            if (dataLoaded) {
                                "$completed of 5 phrases completed"
                            } else {
                                "Progress is not loaded"
                            },
                    completed = if (dataLoaded) {
                        completed
                    } else {
                        null
                    }
                )

                ui.action(
                    "Start practice",
                    primary = true
                ) {
                    host.open(R.id.patient_practice)
                }

                ui.card(weekText())

                ui.text(
                    "Latest clinician feedback",
                    size = 20f,
                    heading = true
                )

                val latestNote =
                    DemoContent.feedback(user.id)
                        .firstOrNull()

                if (latestNote != null) {
                    ui.card(
                        noteText(latestNote),
                        note = true
                    )
                } else {
                    ui.card("No clinician feedback yet.")
                }
            }

            R.id.patient_progress -> {
                ui.text(
                    "Practice · ${DemoContent.dateLabel(today, true)}",
                    size = 14f,
                    color = R.color.app_text_secondary
                )

                ui.card(weekText())

                ui.text(
                    "Practice calendar",
                    size = 20f,
                    heading = true
                )

                val calendar = CalendarView(
                    requireContext()
                ).apply {
                    firstDayOfWeek = Calendar.MONDAY

                    setDate(
                        DemoContent.millis(selectedDate),
                        false,
                        true
                    )

                    contentDescription = "Practice calendar"
                }

                ui.put(calendar)

                val summary = ui.card(
                    daySummary(selectedDate)
                ).findViewById<TextView>(
                    R.id.card_text
                )

                calendar.setOnDateChangeListener {
                        _, year, month, day ->
                    selectedDate = DemoContent.dateKey(
                        year,
                        month,
                        day
                    )

                    summary.text = daySummary(selectedDate)
                }

                ui.text(
                    "Recent practice",
                    size = 20f,
                    heading = true
                )

                val records = practiceRecords

                if (dataLoaded && records.isEmpty()) {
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
                                "\n" +
                                DemoContent.recordDetails(record)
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

                val notes =
                    DemoContent.feedback(user.id)

                if (notes.isEmpty()) {
                    ui.card("No clinician feedback yet.")
                }

                notes.forEach { note ->
                    ui.card(
                        noteText(note),
                        note = true
                    )
                }
            }
        }
    }
}