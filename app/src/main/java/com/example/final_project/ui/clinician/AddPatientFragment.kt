package com.example.final_project.ui.clinician

import android.os.Bundle
import android.text.InputType
import android.util.Patterns
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.final_project.R
import com.example.final_project.ui.common.DemoViews
import com.example.final_project.ui.common.UiTone
import androidx.core.content.ContextCompat
import com.example.final_project.ui.home.HomeActivity
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.launch

class AddPatientFragment : Fragment(R.layout.fragment_page) {
    private val model by lazy { ViewModelProvider(this)[AddPatientViewModel::class.java] }
    private val fields = linkedMapOf<String, TextInputEditText>()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val host = requireActivity() as HomeActivity
        if (!host.canOpen(R.id.clinician_add_patient, arguments)) return
        view.findViewById<TextView>(R.id.page_title).text = "Add patient"
        val content = view.findViewById<LinearLayout>(R.id.page_content)
        val ui = DemoViews(this, content)
        fun field(key: String, label: String, type: Int) {
            val labelView = ui.text(label)
            val layout = layoutInflater.inflate(R.layout.view_clinician_field, null, false) as TextInputLayout
            val input = layout.findViewById<TextInputEditText>(R.id.clinician_input)
            input.id = View.generateViewId()
            labelView.labelFor = input.id
            input.inputType = type
            input.setSingleLine(true)
            // Credentials are never placed in saved instance state or private draft files.
            input.isSaveEnabled = false
            if (key != "password") input.setText(savedInstanceState?.getString(key).orEmpty())
            fields[key] = input
            ui.put(layout)
        }
        field("name", "Patient name", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        field("email", "Email", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        field("password", "Temporary password (12–128 characters)",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        field("target", "Assigned speaking target (dBFS)",
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED)
        ui.text("The patient will be assigned to you and asked to change this password on first login.")
        val status = ui.text("", color = R.color.app_error).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val create = ui.action("Create patient", primary = true) {
            val name = entered("name").trim()
            val email = entered("email").trim()
            val password = entered("password")
            val target = entered("target").toDoubleOrNull()
            when {
                name.isBlank() || name.length > 120 -> status.text = "Enter a patient name (up to 120 characters)."
                !Patterns.EMAIL_ADDRESS.matcher(email).matches() -> status.text = "Enter a valid email address."
                password.length !in 12..128 -> status.text = "Use a temporary password of 12–128 characters."
                target == null || !target.isFinite() || target !in -120.0..0.0 ->
                    status.text = "Enter a target between -120 and 0 dBFS."
                else -> model.create(name, email, password, target)
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.state.collect { state ->
                    if (state.patientId != null) {
                        fields["password"]?.text?.clear()
                        if (content.childCount > 1) content.removeViews(1, content.childCount - 1)
                        fields.clear()
                        val resultUi = DemoViews(this@AddPatientFragment, content)
                        resultUi.card("Patient created\n${state.name}\n${state.email}\nInitial plan: 5 editable phrases.", tone = UiTone.SUCCESS)
                        resultUi.action("View patient", primary = true) {
                            host.open(R.id.clinician_patient_overview, bundleOf("patientId" to state.patientId))
                        }
                        resultUi.action("Back to patients") { host.open(R.id.clinician_patients) }
                    } else {
                        create.isEnabled = !state.saving
                        create.text = if (state.saving) "Creating patient…" else "Create patient"
                        fields.values.forEach { it.isEnabled = !state.saving }
                        status.text = state.error ?: if (state.saving) "Creating patient account…" else ""
                        status.setTextColor(ContextCompat.getColor(
                            requireContext(),
                            if (state.saving) R.color.app_primary else R.color.app_error
                        ))
                    }
                }
            }
        }
    }

    private fun entered(key: String): String = fields.getValue(key).text?.toString().orEmpty()

    override fun onSaveInstanceState(outState: Bundle) {
        listOf("name", "email", "target").forEach { key ->
            fields[key]?.let { outState.putString(key, it.text?.toString()) }
        }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        fields.clear()
        super.onDestroyView()
    }
}
