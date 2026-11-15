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
    context: Context,
    private val client: SupabaseClient
) {
    private val pendingDirectory =
        File(context.noBackupFilesDir, "pending_practice")

    private val pendingMutex = Mutex()

    suspend fun loadPlan(
        patientId: String
    ): PracticePlan = withContext(Dispatchers.IO) {
        check(
            client.auth.currentUserOrNull()?.id == patientId
        )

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
        session: PracticeSession
    ) = withContext(Dispatchers.IO) {
        pendingMutex.withLock {
            val payload = payload(session)

            pendingDirectory.mkdirs()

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

            upload(payload)
            file.delete()
        }
    }

    suspend fun retryPending(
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
        val retained = session.attempts.sumOf {
            it.reading.retainedFrames
        }

        val reached = session.attempts.sumOf {
            it.reading.framesMeetingTarget
        }

        val levelSum = session.attempts.sumOf {
            it.reading.retainedLevelSum
        }

        val inputInfo = JSONObject(session.inputInfo)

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