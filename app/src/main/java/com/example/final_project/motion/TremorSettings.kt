package com.example.final_project.motion

import org.json.JSONObject

// The small export contract is checked before analysis so incompatible assets cannot silently score data.
data class TremorSettings(
    val highPass: DoubleArray,
    val featureMean: DoubleArray,
    val featureStd: DoubleArray
) {
    init {
        require(highPass.size == 513 && highPass.all { it.isFinite() })
        require(highPass.indices.all { kotlin.math.abs(highPass[it] - highPass[512 - it]) < 1e-12 })
        require(featureMean.size == 5 && featureMean.all { it.isFinite() })
        require(featureStd.size == 5 && featureStd.all { it.isFinite() && it > 0.0 })
    }

    companion object {
        const val sampleRate = 100
        const val samplePeriodNs = 10_000_000L
        const val gapNs = 100_000_000L
        const val trimSamples = 500
        const val windowSamples = 500
        const val frameSamples = 100
        const val frameStep = 50
        const val framesPerWindow = 9

        fun parse(model: JSONObject, phone: JSONObject): TremorSettings {
            require(model.getInt("sample_rate_hz") == sampleRate)
            require(model.getInt("window_samples") == windowSamples)
            require(model.getInt("frame_samples") == frameSamples)
            require(model.getInt("frame_step_samples") == frameStep)
            require(model.getInt("frames_per_window") == framesPerWindow)
            require(model.getString("acceleration_units") == "m/s^2")
            require(model.getJSONArray("acceleration_axes").toString() == "[\"x\",\"y\",\"z\"]")
            val expected = listOf("log_power_1_2_hz", "log_power_3_7_hz",
                "log_power_8_12_hz", "log_power_13_20_hz", "peak_3_7_fraction")
            val names = model.getJSONArray("feature_names")
            require(List(names.length()) { names.getString(it) } == expected)
            require(phone.getInt("target_sample_rate_hz") == sampleRate)
            require(phone.getInt("filter_numtaps") == 513)
            require(phone.getString("filter") == "centered single-pass FIR high-pass")
            require(phone.getDouble("trim_each_end_seconds") == 5.0)
            require(phone.getInt("window_samples") == windowSamples)
            require(phone.getInt("window_step_samples") == windowSamples)
            require(phone.getDouble("score_threshold_experimental") == 0.5)

            fun numbers(json: JSONObject, key: String): DoubleArray {
                val values = json.getJSONArray(key)
                return DoubleArray(values.length()) { values.getDouble(it) }
            }
            return TremorSettings(
                numbers(phone, "filter_coefficients"),
                numbers(model, "feature_mean"),
                numbers(model, "feature_std")
            )
        }
    }
}
