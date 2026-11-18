package com.example.final_project.data.model

import org.json.JSONArray
import org.json.JSONObject

// Half-open session-relative intervals [startMs, endMs), including elapsed pauses in the time axis.
data class TremorWindow(
    val startMs: Long,
    val endMs: Long,
    // The exported model already applies sigmoid. This is its unchanged probability-like score.
    val score: Double,
    val positive: Boolean = score >= 0.5
) {
    init {
        require(startMs >= 0 && endMs - startMs == 5_000L)
        require(score.isFinite() && score in 0.0..1.0)
        require(positive == (score >= 0.5))
    }
}

data class TremorAnalysis(
    // complete, insufficient_data, unavailable or failed; errors must never look like negative results.
    val status: String,
    val elapsedMs: Long,
    val windows: List<TremorWindow> = emptyList(),
    val reason: String? = null
) {
    init {
        require(status in setOf("complete", "insufficient_data", "unavailable", "failed"))
        require(elapsedMs >= 0)
        require((status == "complete") == windows.isNotEmpty())
        require(windows.all { it.endMs <= elapsedMs })
        require(windows.zipWithNext().all { (a, b) -> a.endMs <= b.startMs })
    }

    val positiveWindows: Int get() = windows.count { it.positive }

    val summary: String
        get() = when {
            windows.isEmpty() -> "Insufficient data"
            positiveWindows > 0 -> "Possible tremor detected"
            else -> "No tremor detected in analyzed data."
        }
}

// Only analysis results enter the existing pending-save files and database, never accelerometer samples.
object TremorAnalysisJson {
    fun encode(analysis: TremorAnalysis): JSONObject = JSONObject()
        .put("pipeline_version", 1)
        .put("model", "tremor_gru.tflite")
        .put("threshold", 0.5)
        .put("status", analysis.status)
        .put("elapsed_ms", analysis.elapsedMs)
        .put("reason", analysis.reason ?: JSONObject.NULL)
        .put("windows", JSONArray().apply {
            analysis.windows.forEach { window ->
                put(JSONObject()
                    .put("start_ms", window.startMs)
                    .put("end_ms", window.endMs)
                    .put("score", window.score)
                    .put("classification", if (window.positive) 1 else 0))
            }
        })

    fun decode(json: JSONObject): TremorAnalysis {
        require(json.getInt("pipeline_version") == 1)
        require(json.getString("model") == "tremor_gru.tflite")
        require(json.getDouble("threshold") == 0.5)
        val rows = json.getJSONArray("windows")
        return TremorAnalysis(
            status = json.getString("status"),
            elapsedMs = json.getLong("elapsed_ms"),
            windows = List(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                val classification = row.getInt("classification")
                require(classification in 0..1)
                TremorWindow(
                    row.getLong("start_ms"), row.getLong("end_ms"),
                    row.getDouble("score"), classification == 1
                )
            },
            reason = if (json.isNull("reason")) null else json.getString("reason")
        )
    }
}
