package com.example.final_project.ui.patient

import android.os.Bundle
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.CalendarView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.example.final_project.MHealthApplication
import com.example.final_project.R
import com.example.final_project.data.demo.DemoContent
import com.example.final_project.data.model.UserRole
import com.example.final_project.data.model.PracticeTimestamps
import com.example.final_project.session.DemoSession
import com.example.final_project.ui.clinician.ClinicianChartView
import com.example.final_project.ui.common.DemoViews
import com.example.final_project.ui.common.UiTone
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
    // Lightweight dates and means keep the graph independent of the five detailed cards.
    private var voiceHistory = emptyList<Pair<String, Double?>>()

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
    private var assignedPhraseCount = 5
    private var assignedPhrases: List<String> = emptyList()
    private var dailyGoals = emptyMap<String, Int>()
    private var recentAverageDbfs: Double? = null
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
                            " of " + (dailyGoals[date] ?: assignedPhraseCount) + " phrases practiced\n" +
                            counts.second +
                            " phrases reached their speaking target"
                }
    }

    // Refresh on return from practice so uploaded results appear on Home and Progress.
    private fun refreshPractice() {
        val user = DemoSession.user ?: return

        if (dataPatientId != user.id) {
            practiceRecords = emptyList()
            voiceHistory = emptyList()
            dailyCounts = emptyMap()
            dataLoaded = false
            targetDbfs = null
            dailyGoals = emptyMap()
            assignedPhrases = emptyList()
            recentAverageDbfs = null
            dataPatientId = user.id
        }

        progressJob?.cancel()

        progressJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val repository =
                    (requireActivity().application as MHealthApplication)
                        .speechRepository

                Log.d("PracticeProgress", "Loading sessions")
                val sessions = repository.sessions(user.id, count = 5)
                val voiceLevels = repository.sessionVoiceLevels(user.id, count = 14)
                val recentLevels = repository.sessionVoiceLevels(user.id, count = 7, validOnly = true)

                Log.d("PracticeProgress", "Loading daily progress")
                val progress = repository.dailyProgress(user.id)

                Log.d("PracticeProgress", "Loading practice plan")
                val plan = repository.loadPlan(user.id)

                Log.d("PracticeProgress", "Parsing returned practice data")

                if (DemoSession.user?.id != user.id) {
                    return@launch
                }

                targetDbfs = plan.targetDbfs
                assignedPhraseCount = plan.dailyGoal
                assignedPhrases = plan.phrases
                dailyGoals = (0 until progress.length()).associate { index ->
                    val row = progress.getJSONObject(index)
                    row.getString("practice_date") to row.getInt("target_phrase_count")
                }
                val validLevels = (0 until recentLevels.length()).map { recentLevels.getJSONObject(it) }
                    .sortedByDescending { PracticeTimestamps.instant(it.getString("started_at")) }
                    .mapNotNull { row ->
                        if (row.isNull("mean_voice_level_dbfs")) null
                        else row.getDouble("mean_voice_level_dbfs").takeIf { it.isFinite() }
                    }.take(7)
                recentAverageDbfs = if (validLevels.isEmpty()) null else validLevels.average()

                // The server orders actual timestamps; reverse only for the left-to-right chart.
                voiceHistory = List(voiceLevels.length()) { index ->
                    val row = voiceLevels.getJSONObject(index)
                    val zone = row.optString("zone_id")
                        .takeIf { it.isNotBlank() && it != "null" } ?: ZoneId.systemDefault().id
                    val date = row.optString("practice_date")
                        .takeIf { it.isNotBlank() && it != "null" }
                        ?: OffsetDateTime.parse(row.getString("started_at"))
                            .atZoneSameInstant(ZoneId.of(zone)).toLocalDate().toString()
                    date to row.optDouble("mean_voice_level_dbfs").takeIf { it.isFinite() }
                }.reversed()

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
                        simulated = false,
                        phraseCount = row.optJSONArray("plan_phrases")?.length() ?: 5,
                        assignedTargetDbfs = if (row.isNull("target_dbfs")) null
                            else row.getDouble("target_dbfs"),
                        databaseId = row.getString("id")
                    )
                }
                // Keep server timestamp order, including sessions recorded in different time zones.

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

    private fun renderVoiceHistory(ui: DemoViews) {
        ui.text("Recent session means", size = 20f, heading = true)
        if (!dataLoaded) {
            ui.card("Voice-level history has not loaded yet.")
            return
        }
        if (voiceHistory.isEmpty()) {
            ui.card("Your recorded voice levels will appear here after practice.")
            return
        }
        if (voiceHistory.none { it.second != null }) {
            ui.card("No usable voice readings in the recent sessions.")
            return
        }

        ui.text("Recorded voice level (dBFS)", color = R.color.app_primary)
        ui.text(
            "Latest ${voiceHistory.size} sessions, oldest to newest. Swipe across the graph to see more.",
            size = 16f,
            color = R.color.app_text_secondary
        )
        val samples = voiceHistory.map { (date, level) ->
            ClinicianChartView.Sample(
                DemoContent.dateLabel(date).substringBefore(",").replace(" ", "\n"),
                level?.toFloat()
            )
        }
        // Reuse the clinician chart, including its gaps for missing readings and target line.
        val scroll = HorizontalScrollView(requireContext()).apply {
            isFillViewport = true
            isHorizontalScrollBarEnabled = true
            addView(
                ClinicianChartView(requireContext(), samples, reference = targetDbfs?.toFloat()).apply {
                    // The chart includes more sessions than the cards, so expose every point to TalkBack.
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    contentDescription = "Recorded voice levels, oldest to newest. " +
                            voiceHistory.mapIndexed { index, (date, level) ->
                                "Session ${index + 1}, ${DemoContent.dateLabel(date)}: " +
                                        (level?.let {
                                            String.format(java.util.Locale.US, "%.1f dBFS", it)
                                        } ?: "No reading")
                            }.joinToString(". ")
                },
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        ui.put(scroll)
        ui.text("Session date", size = 16f, color = R.color.app_text_secondary)
        targetDbfs?.let { target ->
            ui.notice(
                "Dashed amber line: current speaking target (" +
                        String.format(java.util.Locale.US, "%.1f dBFS", target) +
                        "). Each session keeps its original assigned target.",
                UiTone.ATTENTION,
                size = 16f
            )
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
                    "Read $assignedPhraseCount phrases today\n" +
                    "One short session each weekday\n" +
                    "Speaking target: " +
                    (targetDbfs?.toString() ?: "not loaded") +
                    " dBFS\n" +
                    "Practice at your own pace\n" +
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
                        counts.first >= (dailyGoals[date] ?: assignedPhraseCount)
            }

            return "This week\n" + completed +
                    " of 5 planned practice days completed."
        }

        if (dataError) {
            ui.notice(
                "Saved practice could not be refreshed. " +
                        "Check your connection.",
                UiTone.ERROR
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
                    "Today's practice\nPractice at your own pace",
                    completed = if (dataLoaded) {
                        completed
                    } else {
                        null
                    },
                    goal = dailyGoals[today] ?: assignedPhraseCount,
                    tone = if (dataLoaded && completed >= (dailyGoals[today] ?: assignedPhraseCount)) {
                        UiTone.SUCCESS
                    } else {
                        UiTone.INFO
                    },
                    metric = if (dataLoaded) {
                        "$completed of ${dailyGoals[today] ?: assignedPhraseCount} phrases completed"
                    } else {
                        "Progress is not loaded"
                    }
                )

                if (dataLoaded) {
                    ui.notice(
                        (if (completed >= (dailyGoals[today] ?: assignedPhraseCount)) {
                            "Daily practice goal met"
                        } else {
                            "Daily practice goal in progress"
                        }) + "\n${dailyCounts[today]?.second ?: 0} phrases reached their speaking target",
                        if (completed >= (dailyGoals[today] ?: assignedPhraseCount)) {
                            UiTone.SUCCESS
                        } else {
                            UiTone.INFO
                        }
                    )
                }

                ui.action(
                    "Start practice",
                    primary = true
                ) {
                    host.open(R.id.patient_practice)
                }

                ui.card(
                    "Speech practice reference\n" +
                            "Average of latest 7 valid session means: " +
                            (recentAverageDbfs?.let {
                                String.format(java.util.Locale.US, "%.1f dBFS", it)
                            } ?: "No readings yet") +
                            "\nAssigned target: " +
                            (targetDbfs?.let {
                                String.format(java.util.Locale.US, "%.1f dBFS", it)
                            } ?: "Not loaded")
                )

                ui.card(weekText(), tone = UiTone.INFO)

                ui.text(
                    "Latest clinician feedback",
                    size = 20f,
                    color = R.color.app_clinician_note,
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

                ui.card(weekText(), tone = UiTone.INFO)
                renderVoiceHistory(ui)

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

                val summary = ui.notice(
                    daySummary(selectedDate),
                    UiTone.INFO,
                    size = 18f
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
                    "Recent practice · latest 5 sessions",
                    size = 20f,
                    heading = true
                )

                val records = practiceRecords.take(5)

                if (dataLoaded && records.isEmpty()) {
                    ui.card("No practice recorded")
                }

                records.forEach { record ->
                    val details = DemoContent.recordDetails(record)
                    val voiceLevel = "Mean voice level: " +
                            (record.meanVoiceLevelDbfs?.let {
                                String.format(java.util.Locale.US, "%.1f dBFS", it)
                            } ?: "No reading")
                    val target = "Target for this session: " +
                            (record.assignedTargetDbfs?.let {
                                String.format(java.util.Locale.US, "%.1f dBFS", it)
                            } ?: "Not recorded")
                    val tone = if (record.goalCompleted) UiTone.SUCCESS else UiTone.INFO

                    ui.card(
                        "${DemoContent.dateLabel(record.date)}, " +
                                DemoContent.timeLabel(
                                    record.date,
                                    record.hour,
                                    record.minute
                                ) +
                                "\n" + details +
                                "\n\n" + voiceLevel +
                                "\n" + target,
                        completed = record.practicedPhrases,
                        goal = record.phraseCount,
                        tone = tone
                    ).findViewById<TextView>(R.id.card_text).apply {
                        // Keep the card heading spans and emphasize individual summary lines.
                        text = SpannableString(text).apply {
                            fun highlight(line: String, color: Int, scale: Float = 1f) {
                                val start = indexOf(line)
                                if (start < 0) return
                                val end = start + line.length
                                setSpan(
                                    ForegroundColorSpan(ContextCompat.getColor(requireContext(), color)),
                                    start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                                )
                                setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                                setSpan(RelativeSizeSpan(scale), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }

                            highlight(details.substringBefore('\n'), tone.foreground, 1.25f)
                            highlight(
                                DemoContent.status(record),
                                if (record.goalCompleted) R.color.app_success else R.color.app_attention
                            )
                            // Missing readings remain neutral; colors do not infer a speech outcome.
                            highlight(
                                voiceLevel,
                                if (record.meanVoiceLevelDbfs != null) R.color.app_primary else R.color.app_text_secondary,
                                1.2f
                            )
                            highlight(
                                target,
                                if (record.assignedTargetDbfs != null) R.color.app_attention else R.color.app_text_secondary,
                                1.1f
                            )
                        }
                    }
                }
            }

            R.id.patient_feedback -> {
                ui.text(
                    "Clinician feedback notes below are demonstration data.",
                    size = 14f,
                    color = R.color.app_text_secondary
                )

                ui.card(currentPlan(), tone = UiTone.INFO)
                assignedPhrases.forEachIndexed { index, phrase ->
                    ui.text("${index + 1}. $phrase")
                }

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