package com.example.final_project.ui.home

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.example.final_project.R
import com.example.final_project.data.model.AppUser
import com.example.final_project.data.model.UserRole
import com.example.final_project.ui.auth.MainActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView

// Hold the place for the patient and clinician navigation screens.
class PlaceholderActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // These values come from the account returned by the repository.
        val role = when (intent.getStringExtra(EXTRA_ROLE)) {
            UserRole.PATIENT.name -> UserRole.PATIENT
            UserRole.CLINICIAN.name -> UserRole.CLINICIAN
            else -> {
                openLogin()
                return
            }
        }

        setContentView(R.layout.activity_placeholder)

        val mainView = findViewById<View>(R.id.main)

        ViewCompat.setOnApplyWindowInsetsListener(mainView) { v, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                        WindowInsetsCompat.Type.displayCutout()
            )

            v.setPadding(
                systemBars.left,
                systemBars.top,
                systemBars.right,
                systemBars.bottom
            )
            insets
        }

        ViewCompat.requestApplyInsets(mainView)

        val homeTitle = findViewById<TextView>(R.id.home_title)
        val homeDescription =
            findViewById<TextView>(R.id.home_description)

        // Select the placeholder automatically from the account role.
        when (role) {
            UserRole.PATIENT -> {
                homeTitle.setText(R.string.patient_home_title)
                homeDescription.setText(R.string.patient_home_description)
            }

            UserRole.CLINICIAN -> {
                homeTitle.setText(R.string.clinician_home_title)
                homeDescription.setText(R.string.clinician_home_description)
            }
        }

        val name = intent.getStringExtra(EXTRA_NAME).orEmpty()

        findViewById<TextView>(R.id.welcome_text).text =
            getString(R.string.welcome_name, name)

        // Preserve the first-login flag without pretending to change passwords.
        findViewById<MaterialCardView>(R.id.temporary_password_card)
            .isVisible = intent.getBooleanExtra(EXTRA_FIRST_LOGIN, false)

        findViewById<MaterialButton>(R.id.logout_button)
            .setOnClickListener {
                openLogin()
            }
    }

    private fun openLogin() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    companion object {
        private const val EXTRA_NAME = "user_name"
        private const val EXTRA_ROLE = "user_role"
        private const val EXTRA_FIRST_LOGIN = "user_first_login"

        // Pass only the display information needed by this temporary screen.
        fun createIntent(context: Context, user: AppUser): Intent {
            return Intent(context, PlaceholderActivity::class.java).apply {
                putExtra(EXTRA_NAME, user.name)
                putExtra(EXTRA_ROLE, user.role.name)
                putExtra(EXTRA_FIRST_LOGIN, user.firstLogin)
            }
        }
    }
}