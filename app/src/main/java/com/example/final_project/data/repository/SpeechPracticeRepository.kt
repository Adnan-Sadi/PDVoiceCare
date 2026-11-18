package com.example.final_project.data.repository

import android.content.Context
import android.util.AtomicFile
import com.example.final_project.data.model.TremorAnalysis
import com.example.final_project.data.model.TremorAnalysisJson
import com.example.final_project.data.model.PracticePlan
import com.example.final_project.data.model.PracticeSession
import com.example.final_project.data.model.PracticeTimestamps
import com.example.final_project.data.model.SavedPracticeSession
import com.example.final_project.data.model.SavedPracticeAttempt
import com.example.final_project.data.model.DailyPracticeProgress
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import java.time.Instant
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONArray
import org.json.JSONObject

class SpeechPracticeRepository(
    // Application context is used only to locate this app's private pending-save folder.
    context: Context,
    // Share the signed-in client so database requests carry the current user's session.
    private val client: SupabaseClient
) {
    // Keep pending results outside Android backup. These files contain levels, not raw PCM.
    private val pendingDirectory =
        File(context.noBackupFilesDir, "pending_practice")

    // Avoid reading or deleting a pending file while another save is writing it.
    private val pendingMutex = Mutex()

    suspend fun loadPlan(
        // Supabase profile UUID of the patient whose plan is being loaded.
        patientId: String
    ): PracticePlan = withContext(Dispatchers.IO) {
        checkPatientAccess(patientId)

        // The plan is fetched at session setup, rather than taking the target from demo fixtures.
        val rows = JSONArray(
            client.from("practice_plans").select {
                filter {
                    eq("patient_id", patientId)
                }
            }.data
        )

        check(rows.length() == 1) {
            "Ask your clinician to set up your practice plan."
        }

        val row = rows.getJSONObject(0)
        val phrases = row.getJSONArray("phrases")

        val plan = PracticePlan(
            patientId = patientId,
            targetDbfs = row.getDouble("target_dbfs"),
            dailyGoal = row.getInt("daily_phrase_goal"),
            phrases = List(phrases.length()) {
                phrases.getString(it)
            },
            updatedAt = row.optString("updated_at").takeIf { it.isNotBlank() }
        )

        plan.validate()

        plan
    }

    // Keep explicit authorization in addition to the database row policies.
    private suspend fun checkPatientAccess(patientId: String, clinicianOnly: Boolean = false) {
        val callerId = checkNotNull(client.auth.currentUserOrNull()?.id)
        if (callerId == patientId && !clinicianOnly) return
        val callerRows = JSONArray(client.from("profiles").select {
            filter { eq("id", callerId) }
        }.data)
        check(callerRows.length() == 1 &&
                callerRows.getJSONObject(0).getString("role") == "CLINICIAN") {
            "A clinician account is required."
        }
        val patientRows = JSONArray(client.from("profiles").select {
            filter { eq("id", patientId) }
        }.data)
        check(patientRows.length() == 1 &&
                patientRows.getJSONObject(0).getString("role") == "PATIENT" &&
                patientRows.getJSONObject(0).optString("assigned_clinician_id") == callerId) {
            "This patient is not assigned to you."
        }
    }

    suspend fun savePlan(plan: PracticePlan): PracticePlan = withContext(Dispatchers.IO) {
        plan.validate()
        checkPatientAccess(plan.patientId, clinicianOnly = true)
        val result = client.from("practice_plans").update({
            set("target_dbfs", plan.targetDbfs)
            set("daily_phrase_goal", plan.dailyGoal)
            set("phrases", plan.phrases)
            set("updated_at", Instant.now().toString())
        }) {
            select()
            filter {
                eq("patient_id", plan.patientId)
                plan.updatedAt?.let { eq("updated_at", it) }
            }
        }
        check(JSONArray(result.data).length() == 1) {
            "The plan changed or could not be updated. Reload it before saving again."
        }
        loadPlan(plan.patientId)
    }

    suspend fun savedSessions(patientId: String): List<SavedPracticeSession> {
        val rows = sessions(patientId)
        return List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            val startedAt = row.getString("started_at")
            SavedPracticeSession(
                id = row.getString("id"),
                patientId = row.getString("patient_id"),
                startedAt = startedAt,
                practiceDate = row.optString("practice_date")
                    .takeIf { it.isNotBlank() && it != "null" } ?: startedAt.take(10),
                zoneId = row.optString("zone_id")
                    .takeIf { it.isNotBlank() && it != "null" } ?: "UTC",
                durationSeconds = row.getInt("duration_seconds"),
                practicedPhrases = row.getInt("practiced_phrases"),
                phraseCount = row.optJSONArray("plan_phrases")?.length() ?: 5,
                targetDbfs = nullableLevel(row, "target_dbfs"),
                meanVoiceLevelDbfs = nullableLevel(row, "mean_voice_level_dbfs"),
                speakingTimeMeetingTargetPercent =
                    if (row.isNull("speaking_time_meeting_target_percent")) null
                    else row.getInt("speaking_time_meeting_target_percent"),
                targetsMet = if (row.isNull("targets_met")) null else row.getInt("targets_met"),
                status = row.optString("session_status", "unknown")
            )
        }.sortedByDescending { PracticeTimestamps.instant(it.startedAt) }
    }

    suspend fun savedAttempts(
        patientId: String,
        sessionId: String
    ): List<SavedPracticeAttempt> = withContext(Dispatchers.IO) {
        checkPatientAccess(patientId)
        // Filter by both IDs so a session link cannot switch the selected patient.
        val rows = JSONArray(client.from("practice_attempts").select(
            columns = Columns.list(
                "id", "phrase_index", "phrase", "attempt_number", "level_dbfs",
                "target_dbfs", "retained_ms", "outcome", "transcript", "recognition_status"
            )
        ) {
            filter {
                eq("patient_id", patientId)
                eq("session_id", sessionId)
            }
        }.data)
        List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            SavedPracticeAttempt(
                id = row.getString("id"),
                phraseIndex = row.getInt("phrase_index"),
                phrase = row.getString("phrase"),
                number = row.getInt("attempt_number"),
                levelDbfs = nullableLevel(row, "level_dbfs"),
                targetDbfs = row.getDouble("target_dbfs"),
                retainedMs = row.getInt("retained_ms"),
                outcome = row.getString("outcome"),
                transcript = if (row.isNull("transcript")) null else row.getString("transcript"),
                recognitionStatus = row.getString("recognition_status")
            )
        }.sortedWith(compareBy({ it.phraseIndex }, { it.number }))
    }

    suspend fun savedTremorAnalysis(
        patientId: String,
        sessionId: String
    ): TremorAnalysis? = withContext(Dispatchers.IO) {
        checkPatientAccess(patientId)
        // The same patient/session pair and RLS protect motion results as protect speech attempts.
        val rows = JSONArray(client.from("practice_tremor_results").select(
            columns = Columns.list("analysis")
        ) {
            filter {
                eq("patient_id", patientId)
                eq("session_id", sessionId)
            }
        }.data)
        if (rows.length() == 0) null
        else TremorAnalysisJson.decode(rows.getJSONObject(0).getJSONObject("analysis"))
    }

    suspend fun savedDailyProgress(patientId: String): List<DailyPracticeProgress> {
        val rows = dailyProgress(patientId)
        return List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            DailyPracticeProgress(
                date = row.getString("practice_date"),
                goal = row.getInt("target_phrase_count"),
                practicedPhrases = row.getInt("practiced_phrases"),
                targetsMet = row.getInt("targets_met")
            )
        }
    }

    private fun nullableLevel(row: JSONObject, key: String): Double? =
        if (row.isNull(key)) null else row.getDouble(key).takeIf { it.isFinite() }

    suspend fun save(
        // Use the frozen session snapshot again on retry so its ID and contents stay unchanged.
        session: PracticeSession
    ) = withContext(Dispatchers.IO) {
        pendingMutex.withLock {
            val payload = payload(session)

            pendingDirectory.mkdirs()

            // One file per session UUID keeps a failed network upload available for another attempt.
            val file = AtomicFile(
                File(
                    pendingDirectory,
                    session.id + ".json"
                )
            )

            val output = file.startWrite()

            try {
                output.write(
                    payload.toString()
                        .toByteArray(Charsets.UTF_8)
                )
                file.finishWrite(output)
            } catch (exception: Exception) {
                file.failWrite(output)
                throw exception
            }

            // Delete the local result only after the server accepts the complete session.
            upload(payload)
            file.delete()
        }
    }

    suspend fun retryPending(
        // Retry only files owned by this patient; another account's pending results stay on the phone.
        patientId: String
    ) = withContext(Dispatchers.IO) {
        pendingMutex.withLock {
            pendingDirectory.listFiles()
                .orEmpty()
                .filter { it.extension == "json" }
                .forEach { path ->
                    val file = AtomicFile(path)

                    val payload = file.openRead()
                        .bufferedReader()
                        .use {
                            JSONObject(it.readText())
                        }

                    if (
                        payload.getString("patient_id") ==
                        patientId
                    ) {
                        upload(payload)
                        file.delete()
                    }
                }
        }
    }

    suspend fun sessions(
        // Filter history by patient; server-side row policies still control who can read it.
        patientId: String,
        count: Int? = null
    ): JSONArray = withContext(Dispatchers.IO) {
        require(count == null || count > 0)
        checkPatientAccess(patientId)
        JSONArray(
            client.from("practice_sessions").select(
                columns = Columns.list(
                    "id", "patient_id", "started_at", "practice_date", "zone_id",
                    "duration_seconds", "practiced_phrases", "plan_phrases",
                    "target_dbfs", "mean_voice_level_dbfs",
                    "speaking_time_meeting_target_percent", "targets_met", "session_status"
                )
            ) {
                filter {
                    eq("patient_id", patientId)
                }
                order("started_at", Order.DESCENDING)
                order("id", Order.DESCENDING)
                count?.let { limit(it.toLong()) }
            }.data
        )
    }

    // Read only the small history needed for the graph or the seven-reading average.
    suspend fun sessionVoiceLevels(
        patientId: String,
        count: Int,
        validOnly: Boolean = false
    ): JSONArray = withContext(Dispatchers.IO) {
        require(count > 0)
        checkPatientAccess(patientId)
        JSONArray(
            client.from("practice_sessions").select(
                columns = Columns.list(
                    "started_at", "practice_date", "zone_id", "mean_voice_level_dbfs"
                )
            ) {
                filter {
                    eq("patient_id", patientId)
                    if (validOnly) {
                        // Filter missing/non-finite readings before limiting the average to seven.
                        gte("mean_voice_level_dbfs", -Double.MAX_VALUE)
                        lte("mean_voice_level_dbfs", Double.MAX_VALUE)
                    }
                }
                order("started_at", Order.DESCENDING)
                order("id", Order.DESCENDING)
                limit(count.toLong())
            }.data
        )
    }

    suspend fun dailyProgress(
        // Read totals from the database view so retries and repeated sessions do not inflate daily counts.
        patientId: String
    ): JSONArray = withContext(Dispatchers.IO) {
        checkPatientAccess(patientId)
        JSONArray(
            client.from("practice_daily_progress").select {
                filter {
                    eq("patient_id", patientId)
                }
            }.data
        )
    }

    // Keep account checks and the RPC call together for new saves and queued retries.
    private suspend fun upload(payload: JSONObject) {
        check(
            client.auth.currentUserOrNull()?.id ==
                    payload.getString("patient_id")
        ) {
            "Sign in to the same account to save this practice."
        }

        // Upgrade pending payloads written by the earlier patch.
        val inputInfo = payload.getJSONObject("input_info")
        val attempts = payload.getJSONArray("attempts")

        for (index in 0 until attempts.length()) {
            val attempt = attempts.getJSONObject(index)

            if (!attempt.has("frame_ms")) {
                attempt.put(
                    "frame_ms",
                    inputInfo.getInt("frame_ms")
                )
            }

            if (!attempt.has("minimum_retained_ms")) {
                attempt.put(
                    "minimum_retained_ms",
                    inputInfo.getInt("minimum_retained_ms")
                )
            }
        }

        // The wrapper saves speech and motion atomically; older queued sessions keep their original RPC.
        client.postgrest.rpc(
            if (payload.has("tremor_analysis")) "save_vocal_practice_with_tremor" else "save_vocal_practice",
            buildJsonObject {
                put(
                    "p_session",
                    Json.parseToJsonElement(
                        payload.toString()
                    )
                )
            }
        )
    }

    private fun payload(
        session: PracticeSession
    ): JSONObject {
        // Total retained audio frames across all attempts, including retries.
        val retained = session.attempts.sumOf {
            it.reading.retainedFrames
        }

        // Frames meeting the target, used for the speaking-time percentage.
        val reached = session.attempts.sumOf {
            it.reading.framesMeetingTarget
        }

        // Used for the mean retained-frame dBFS statistic, separate from each attempt's median score.
        val levelSum = session.attempts.sumOf {
            it.reading.retainedLevelSum
        }

        // Use the recording's saved settings rather than whatever defaults may be configured later.
        val inputInfo = JSONObject(session.inputInfo)

        // Save VAD decisions with their attempt IDs so retained-frame counts can be inspected later.
        // These are decisions and levels, not raw audio.
        inputInfo.put(
            "attempt_speech_frames",
            JSONObject().apply {
                session.attempts.forEach { attempt ->
                    put(
                        attempt.id,
                        JSONArray(attempt.reading.speechFrames)
                    )
                }
            }
        )

        return JSONObject()
            .put("id", session.id)
            .put("patient_id", session.patientId)
            .put("practice_date", session.practiceDate)
            .put("zone_id", session.zoneId)
            .put("started_at", session.startedAt)
            .put("ended_at", session.endedAt)
            .put("duration_seconds", session.durationSeconds)
            .put("target_dbfs", session.targetDbfs)
            .put("daily_goal", session.dailyGoal)
            .put("phrases", JSONArray(session.phrases))
            .put("background_dbfs", session.backgroundDbfs)
            .put("cutoff_dbfs", session.cutoffDbfs)
            .put("input_info", inputInfo)
            .apply {
                session.tremorAnalysis?.let { put("tremor_analysis", TremorAnalysisJson.encode(it)) }
            }
            .put(
                "practiced_phrases",
                session.practicedPhrases
            )
            .put("targets_met", session.targetsMet)
            .put(
                "session_status",
                if (session.completed) {
                    "completed"
                } else {
                    "ended_early"
                }
            )
            .put(
                "mean_voice_level_dbfs",
                if (retained == 0) {
                    JSONObject.NULL
                } else {
                    levelSum / retained
                }
            )
            .put(
                "speaking_time_meeting_target_percent",
                if (retained == 0) {
                    JSONObject.NULL
                } else {
                    reached * 100 / retained
                }
            )
            .put(
                "attempts",
                JSONArray(
                    session.attempts.map { attempt ->
                        JSONObject()
                            .put("id", attempt.id)
                            .put(
                                // Kotlin list positions start at zero; the database stores phrase positions starting at one.
                                "phrase_index",
                                attempt.phraseIndex + 1
                            )
                            .put("phrase", attempt.phrase)
                            .put(
                                "attempt_number",
                                attempt.number
                            )
                            .put(
                                "recorded_at",
                                attempt.recordedAt
                            )
                            .put(
                                // Send an explicit JSON null for missing readings. Zero would mean full-scale audio.
                                "level_dbfs",
                                attempt.reading.levelDbfs
                                    ?: JSONObject.NULL
                            )
                            .put(
                                "target_dbfs",
                                attempt.targetDbfs
                            )
                            .put(
                                "retained_ms",
                                attempt.reading.retainedMs
                            )
                            .put(
                                "frame_ms",
                                inputInfo.getInt("frame_ms")
                            )
                            .put(
                                "minimum_retained_ms",
                                inputInfo.getInt(
                                    "minimum_retained_ms"
                                )
                            )
                            .put(
                                "total_frames",
                                attempt.reading.totalFrames
                            )
                            .put(
                                "retained_frames",
                                attempt.reading.retainedFrames
                            )
                            .put(
                                "frames_meeting_target",
                                attempt.reading.framesMeetingTarget
                            )
                            .put(
                                "retained_level_sum",
                                attempt.reading.retainedLevelSum
                            )
                            .put(
                                "frame_levels",
                                JSONArray(
                                    attempt.reading.frameLevels
                                )
                            )
                            .put(
                                "transcript",
                                attempt.transcript
                                    ?: JSONObject.NULL
                            )
                            .put(
                                "words_match",
                                attempt.wordsMatch
                                    ?: JSONObject.NULL
                            )
                            .put(
                                "recognition_status",
                                attempt.recognitionStatus
                            )
                            .put(
                                "outcome",
                                attempt.outcome
                            )
                    }
                )
            )
    }
}