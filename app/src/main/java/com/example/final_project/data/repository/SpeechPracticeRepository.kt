package com.example.final_project.data.repository

import android.content.Context
import android.util.AtomicFile
import com.example.final_project.data.model.PracticePlan
import com.example.final_project.data.model.PracticeSession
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
        check(
            client.auth.currentUserOrNull()?.id == patientId
        )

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
            }
        )

        check(
            plan.phrases.size == 5 &&
                    plan.phrases.all { it.isNotBlank() } &&
                    plan.dailyGoal == 5 &&
                    plan.targetDbfs.isFinite() &&
                    plan.targetDbfs in -120.0..0.0
        ) {
            "The practice plan is incomplete."
        }

        plan
    }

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
        patientId: String
    ): JSONArray = withContext(Dispatchers.IO) {
        JSONArray(
            client.from("practice_sessions").select {
                filter {
                    eq("patient_id", patientId)
                }
            }.data
        )
    }

    suspend fun dailyProgress(
        // Read totals from the database view so retries and repeated sessions do not inflate daily counts.
        patientId: String
    ): JSONArray = withContext(Dispatchers.IO) {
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

        // p_session must match the argument name of the Supabase save_vocal_practice function.
        client.postgrest.rpc(
            "save_vocal_practice",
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