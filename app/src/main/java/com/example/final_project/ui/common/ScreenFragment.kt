package com.example.final_project.ui.common

import android.os.Bundle
import android.content.res.ColorStateList
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.example.final_project.MHealthApplication
import com.example.final_project.R
import com.example.final_project.data.model.UserRole
import com.example.final_project.navigation.SessionRouter
import com.example.final_project.session.DemoSession
import com.example.final_project.ui.home.HomeActivity
import com.example.final_project.ui.theme.Appearance
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder

// Reuse a simple page layout until each feature receives its detailed screen.
class ScreenFragment : Fragment(R.layout.fragment_page) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val host = requireActivity() as HomeActivity
        val screenId = requireArguments().getInt("screen")

        // Check access before placing any account or patient information on screen.
        if (!host.canOpen(screenId, arguments)) return

        val user = DemoSession.user ?: return
        val repository = (requireActivity().application as MHealthApplication)
            .userRepository

        val content = view.findViewById<LinearLayout>(R.id.page_content)

        view.findViewById<TextView>(R.id.page_title).text =
            findNavController().graph.findNode(screenId)?.label

        val selectedPatient = arguments?.getString("patientId")?.let {
            repository.assignedPatient(user.id, it)
        }

        when (screenId) {
            R.id.patient_home -> {
                addText(content, getString(R.string.welcome_name, user.name))
                addCard(content, getText(R.string.practice_plan_placeholder))

                addAction(content, getText(R.string.start_practice), primary = true) {
                    host.open(R.id.patient_practice)
                }
            }

            R.id.patient_progress -> {
                addCard(content, getText(R.string.history_placeholder))
                addCard(content, getText(R.string.calendar_placeholder))
                addCard(content, getText(R.string.goal_progress_placeholder))
            }

            R.id.patient_feedback -> {
                addCard(content, getText(R.string.clinician_notes_placeholder))
                addCard(content, getText(R.string.current_plan_placeholder))
            }

            R.id.account -> {
                addCard(
                    content,
                    getString(R.string.account_identity, user.name, user.email)
                )

                addAction(content, getText(R.string.appearance_title)) {
                    Appearance.showDialog(requireContext())
                }

                addAction(content, getText(R.string.page_notifications)) {
                    host.open(R.id.notifications)
                }

                // Export and deletion controls belong only to patient accounts.
                if (user.role == UserRole.PATIENT) {
                    addAction(content, getText(R.string.page_privacy)) {
                        host.open(R.id.data_privacy)
                    }
                }

                addAction(content, getText(R.string.log_out)) {
                    SessionRouter.logOut(requireActivity())
                }
            }

            R.id.patient_practice -> {
                addCard(content, getText(R.string.practice_placeholder))
            }

            R.id.notifications -> {
                val description = if (user.role == UserRole.PATIENT) {
                    R.string.patient_notifications_placeholder
                } else {
                    R.string.clinician_notifications_placeholder
                }

                addCard(content, getText(description))
            }

            R.id.data_privacy -> {
                addText(content, getText(R.string.privacy_placeholder))

                addAction(content, getText(R.string.export_unavailable)) {
                    showUnavailable(R.string.export_explanation)
                }

                addAction(
                    content,
                    getText(R.string.delete_unavailable),
                    destructive = true
                ) {
                    showUnavailable(R.string.delete_explanation)
                }
            }

            R.id.clinician_patients -> {
                addText(content, getText(R.string.patients_demo_notice))

                val patients = repository.assignedPatients(user.id)

                if (patients.isEmpty()) {
                    addCard(content, getText(R.string.no_demo_patients))
                }

                patients.forEach { patient ->
                    // The entire button is tappable and carries a stable patient ID.
                    addAction(
                        content,
                        getString(R.string.demo_patient_identity, patient.name)
                    ) {
                        host.open(
                            R.id.clinician_patient_overview,
                            bundleOf("patientId" to patient.id)
                        )
                    }
                }

                addAction(
                    content,
                    getText(R.string.nav_add_patient),
                    primary = true
                ) {
                    host.open(R.id.clinician_add_patient)
                }
            }

            R.id.clinician_add_patient -> {
                addCard(content, getText(R.string.add_patient_placeholder))
            }

            R.id.clinician_patient_overview -> {
                val patient = selectedPatient ?: return

                addText(
                    content,
                    getString(R.string.demo_patient_identity, patient.name)
                )

                addCard(content, getText(R.string.voice_summary_placeholder))
                addCard(content, getText(R.string.motion_summary_placeholder))

                addAction(content, getText(R.string.page_session)) {
                    host.open(
                        R.id.clinician_session,
                        bundleOf("patientId" to patient.id)
                    )
                }

                addAction(content, getText(R.string.page_goals)) {
                    host.open(
                        R.id.clinician_goals,
                        bundleOf("patientId" to patient.id)
                    )
                }

                addAction(content, getText(R.string.page_write_feedback)) {
                    host.open(
                        R.id.clinician_feedback,
                        bundleOf("patientId" to patient.id)
                    )
                }
            }

            R.id.clinician_session,
            R.id.clinician_goals,
            R.id.clinician_feedback -> {
                val patient = selectedPatient ?: return

                // Repeat the patient identity on every nested patient screen.
                addText(
                    content,
                    getString(R.string.demo_patient_identity, patient.name)
                )

                val description = when (screenId) {
                    R.id.clinician_session -> R.string.session_placeholder
                    R.id.clinician_goals -> R.string.goals_placeholder
                    else -> R.string.feedback_placeholder
                }

                addCard(content, getText(description))
            }
        }
    }

    private fun addText(content: LinearLayout, text: CharSequence) {
        val textView = TextView(requireContext()).apply {
            setTextAppearance(R.style.AppBodyText)
            setTextColor(
                ContextCompat.getColor(context, R.color.app_text_primary)
            )
            this.text = text
        }

        val spacing = (16 * resources.displayMetrics.density).toInt()

        content.addView(
            textView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = spacing
            }
        )
    }

    private fun addCard(content: LinearLayout, text: CharSequence) {
        val card = layoutInflater.inflate(
            R.layout.view_page_card,
            content,
            false
        )

        card.findViewById<TextView>(R.id.card_text).text = text
        content.addView(card)
    }

    private fun addAction(
        content: LinearLayout,
        label: CharSequence,
        primary: Boolean = false,
        destructive: Boolean = false,
        action: () -> Unit
    ) {
        val layout = if (primary) {
            R.layout.view_page_primary_action
        } else {
            R.layout.view_page_action
        }

        val button = layoutInflater.inflate(
            layout,
            content,
            false
        ) as MaterialButton

        button.text = label

        if (destructive) {
            button.setTextColor(
                ContextCompat.getColor(requireContext(), R.color.app_error)
            )
            button.strokeColor = ColorStateList.valueOf(
                ContextCompat.getColor(requireContext(), R.color.app_error)
            )
            button.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(requireContext(), R.color.app_error_container)
            )
        }

        button.setOnClickListener {
            action()
        }

        content.addView(button)
    }

    private fun showUnavailable(messageId: Int) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.prototype_unavailable)
            .setMessage(messageId)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}