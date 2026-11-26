package com.example.final_project.debug

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.final_project.R
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

// Compiled only for debug. Launches directly without entering auth, navigation, or any repository.
class DebugLabActivity : AppCompatActivity() {
    private val model by lazy { ViewModelProvider(this)[DebugLabViewModel::class.java] }
    private lateinit var status: TextView
    private lateinit var microphoneResult: TextView
    private lateinit var sensorResult: TextView
    private lateinit var stop: MaterialButton
    private lateinit var wav: MaterialButton
    private lateinit var sensorCsv: MaterialButton
    private lateinit var timingCsv: MaterialButton
    private val idleControls = mutableListOf<View>()

    private val audioPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startMicrophone() else {
            model.message("Microphone access was denied. Sensor testing remains available.")
            if (!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
                MaterialAlertDialogBuilder(this)
                    .setMessage("Enable microphone access in this app's Settings to record audio.")
                    .setPositiveButton("Open settings") { _, _ ->
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", packageName, null)))
                    }
                    .setNegativeButton("Cancel", null).show()
            }
        }
    }
    private val saveWav = registerForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) {
        it?.let { uri -> model.export(DebugExport.WAV, uri) }
    }
    private val saveSensor = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) {
        it?.let { uri -> model.export(DebugExport.SENSOR_CSV, uri) }
    }
    private val saveTimings = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) {
        it?.let { uri -> model.export(DebugExport.TIMING_CSV, uri) }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
            setBackgroundColor(ContextCompat.getColor(context, R.color.app_background))
        }
        setContentView(scroll)
        // This screen uses Views, including IME/system-bar insets, just like the production app.
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        content.setPadding(dp(20), dp(16), dp(20), dp(24))
        label(content, "PDVoiceCare Debug Lab", heading = true)
        label(content, "Local device tests • debug builds only\nNo sign-in, database calls, or automatic uploads.")
        status = label(content, model.state.value.status).apply {
            setTextColor(ContextCompat.getColor(context, R.color.app_primary))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        stop = button(content, "Stop recording", idleOnly = false) { model.stopCapture() }

        label(content, "Accelerometer rate: 60 seconds", heading = true)
        label(content, "Checks raw delivery against ≥100 Hz using the production recorder's 100 Hz request. " +
                "Keep this page visible for the full minute. Stopping early or leaving the page marks the test incomplete.")
        button(content, "Record accelerometer for 60 seconds") { model.recordSensor() }
        sensorCsv = button(content, "Save raw accelerometer CSV") { saveSensor.launch("accelerometer.csv") }
        sensorResult = label(content, "")

        label(content, "Audio processing benchmark + WAV", heading = true)
        label(content, "Say a few phrases, then tap Stop. The same microphone recorder captures up to 30 seconds. " +
                "After capture, the benchmark replays every 20 ms frame through the production dBFS and VAD functions. " +
                "It measures DSP computation, not end-to-end feedback latency.")
        input(content, "Processing budget per frame (ms; 20 ms is the frame duration)", model.budgetText) {
            model.budgetText = it
        }
        button(content, "Record microphone and benchmark") { requestMicrophone() }
        wav = button(content, "Save recorded microphone WAV") { saveWav.launch("microphone.wav") }
        timingCsv = button(content, "Save per-frame timing CSV") { saveTimings.launch("audio_frame_timings.csv") }
        microphoneResult = label(content, "")
        button(content, "Clear recordings and results from memory") { model.clearRecordings() }
        label(content, "Recordings stay in memory until cleared or the debug screen is closed. " +
                "Saving opens Android's file picker so you can choose Downloads or another folder. " +
                "Exported files are not deleted by Clear.")
        button(content, "Close debug lab", idleOnly = false) { finish() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.state.collect { render(it, scroll) }
            }
        }
    }

    private fun render(state: DebugLabState, scroll: ScrollView) {
        val idle = state.operation == DebugOperation.IDLE
        status.text = state.status
        idleControls.forEach { it.isEnabled = idle }
        wav.isEnabled = idle && state.hasAudio
        sensorCsv.isEnabled = idle && state.hasMotion
        timingCsv.isEnabled = idle && state.hasTimings
        val recording = state.operation in listOf(DebugOperation.MICROPHONE, DebugOperation.SENSOR)
        stop.isEnabled = recording
        stop.text = if (state.operation == DebugOperation.SENSOR) "Stop early (incomplete test)" else "Stop recording"
        scroll.keepScreenOn = recording
        microphoneResult.text = state.microphoneResult
        sensorResult.text = state.sensorResult
    }

    private fun requestMicrophone() {
        val permission = Manifest.permission.RECORD_AUDIO
        when {
            ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED -> startMicrophone()
            shouldShowRequestPermissionRationale(permission) ->
                MaterialAlertDialogBuilder(this)
                    .setMessage("The debug lab needs microphone access to record your test phrases and create a WAV export.")
                    .setPositiveButton("Continue") { _, _ -> audioPermission.launch(permission) }
                    .setNegativeButton("Cancel", null).show()
            else -> audioPermission.launch(permission)
        }
    }

    private fun startMicrophone() {
        val budget = optionalNumber(model.budgetText)
        if (budget == null || budget <= 0) model.message("Enter a positive processing budget in milliseconds.")
        else model.recordMicrophone(budget)
    }

    override fun onStop() {
        // Backgrounding or rotating ends capture; no foreground service or hidden recording is used.
        model.stopCapture()
        super.onStop()
    }

    private fun optionalNumber(value: String) = value.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun fullWidth() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }

    private fun label(parent: LinearLayout, value: String, heading: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = if (heading) 23f else 17f
            setTextColor(ContextCompat.getColor(context, R.color.app_text_primary))
            if (heading) {
                setTypeface(typeface, Typeface.BOLD)
                ViewCompat.setAccessibilityHeading(this, true)
            } else setTextIsSelectable(true)
            parent.addView(this, fullWidth())
        }

    private fun button(parent: LinearLayout, value: String, idleOnly: Boolean = true, action: () -> Unit) =
        MaterialButton(this).apply {
            text = value
            isAllCaps = false
            textSize = 17f
            minHeight = dp(48)
            setOnClickListener { action() }
            parent.addView(this, fullWidth())
            if (idleOnly) idleControls += this
        }

    private fun input(parent: LinearLayout, hintText: String, value: String,
                      change: (String) -> Unit) {
        label(parent, hintText)
        EditText(this).apply {
            hint = "e.g. 20"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            minHeight = dp(48)
            setText(value)
            contentDescription = hintText
            doAfterTextChanged { change(it?.toString().orEmpty()) }
            parent.addView(this, fullWidth())
            idleControls += this
        }
    }
}
