package com.example.final_project.ui.auth

import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModelProvider
import com.example.final_project.R
import com.example.final_project.navigation.SessionRouter
import com.example.final_project.session.DemoSession
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

class ChangePasswordActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        val user = DemoSession.user
        val needsPassword = user != null && user.firstLogin

        super.onCreate(if (needsPassword) savedInstanceState else null)

        if (!needsPassword) {
            SessionRouter.openCurrentScreen(this)
            return
        }

        val signedInUser = requireNotNull(user)

        enableEdgeToEdge()
        setContentView(R.layout.activity_change_password)

        val mainView = findViewById<View>(R.id.main)

        // Keep both password fields accessible while the keyboard is open.
        ViewCompat.setOnApplyWindowInsetsListener(mainView) { v, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                        WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())

            v.setPadding(
                systemBars.left,
                systemBars.top,
                systemBars.right,
                maxOf(systemBars.bottom, ime.bottom)
            )
            insets
        }

        ViewCompat.requestApplyInsets(mainView)

        val passwordLayout =
            findViewById<TextInputLayout>(R.id.new_password_layout)
        val confirmLayout =
            findViewById<TextInputLayout>(R.id.confirm_password_layout)
        val passwordInput =
            findViewById<TextInputEditText>(R.id.new_password_input)
        val confirmInput =
            findViewById<TextInputEditText>(R.id.confirm_password_input)
        val saveButton =
            findViewById<MaterialButton>(R.id.save_password_button)
        val errorView =
            findViewById<View>(R.id.password_change_error)

        val model = ViewModelProvider(this)[PasswordChangeViewModel::class.java]

        saveButton.setOnClickListener {
            passwordLayout.error = null
            confirmLayout.error = null

            val password = passwordInput.text?.toString().orEmpty()
            val confirmation = confirmInput.text?.toString().orEmpty()

            when {
                password.length < 8 -> {
                    passwordLayout.error = getString(R.string.password_too_short)
                    passwordInput.requestFocus()
                }

                password != confirmation -> {
                    confirmLayout.error = getString(R.string.password_mismatch)
                    confirmInput.requestFocus()
                }

                else -> {
                    model.changePassword(signedInUser.id, password)
                }
            }
        }

        confirmInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveButton.performClick()
                true
            } else {
                false
            }
        }

        model.state.observe(this) { state ->
            saveButton.isEnabled = !state.saving
            saveButton.setText(
                if (state.saving) {
                    R.string.saving_password
                } else {
                    R.string.save_password
                }
            )

            errorView.isVisible = state.failed

            val updatedUser = state.savedUser

            // An old operation must not sign someone back in after logout.
            if (
                updatedUser != null &&
                DemoSession.user?.id == signedInUser.id
            ) {
                passwordInput.text?.clear()
                confirmInput.text?.clear()

                DemoSession.signIn(updatedUser)
                SessionRouter.openCurrentScreen(this)
            }
        }

        findViewById<MaterialButton>(R.id.password_logout_button)
            .setOnClickListener {
                SessionRouter.logOut(this)
            }

        // Leaving the required password step returns to login, not protected pages.
        onBackPressedDispatcher.addCallback(this) {
            SessionRouter.logOut(this@ChangePasswordActivity)
        }
    }
}