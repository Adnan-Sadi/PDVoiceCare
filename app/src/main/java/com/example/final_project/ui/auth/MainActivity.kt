package com.example.final_project.ui.auth

import android.os.Bundle
import android.util.Patterns
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.example.final_project.MHealthApplication
import com.example.final_project.R
import com.example.final_project.data.model.AppUser
import com.example.final_project.navigation.SessionRouter
import com.example.final_project.session.DemoSession
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

class MainActivity : AppCompatActivity() {
    private lateinit var emailLayout: TextInputLayout
    private lateinit var passwordLayout: TextInputLayout
    private lateinit var emailInput: TextInputEditText
    private lateinit var passwordInput: TextInputEditText
    private lateinit var loginButton: MaterialButton
    private lateinit var loginError: TextView

    private var loginInProgress = false
    private var accountHelpExpanded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // An existing session must follow the same password and role routing rules.
        if (DemoSession.user != null) {
            SessionRouter.openCurrentScreen(this)
            return
        }

        setContentView(R.layout.activity_main)

        val mainView = findViewById<View>(R.id.main)

        // Keep the form clear of system bars, cutouts and the keyboard.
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

        emailLayout = findViewById(R.id.email_layout)
        passwordLayout = findViewById(R.id.password_layout)
        emailInput = findViewById(R.id.email_input)
        passwordInput = findViewById(R.id.password_input)
        loginButton = findViewById(R.id.login_button)
        loginError = findViewById(R.id.login_error)

        accountHelpExpanded =
            savedInstanceState?.getBoolean(KEY_ACCOUNT_HELP_EXPANDED) ?: false

        updateAccountHelp()

        findViewById<MaterialButton>(R.id.account_help_button)
            .setOnClickListener {
                accountHelpExpanded = !accountHelpExpanded
                updateAccountHelp()
            }

        loginButton.setOnClickListener {
            attemptLogin()
        }

        // The keyboard's Done action performs the same login action.
        passwordInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                attemptLogin()
                true
            } else {
                false
            }
        }

        restoreSavedSession()
    }

    private fun restoreSavedSession() {
        if (loginInProgress) return

        // Prevent a password login from racing the saved-session lookup.
        loginInProgress = true
        loginButton.isEnabled = false
        emailInput.isEnabled = false
        passwordInput.isEnabled = false
        loginError.isVisible = false
        loginButton.setText(R.string.opening_saved_account)

        lifecycleScope.launch {
            try {
                // A connection problem should not leave the startup screen waiting forever.
                val user = withTimeout(15.seconds) {
                    withContext(Dispatchers.IO) {
                        (application as MHealthApplication)
                            .userRepository
                            .restoreSession()
                    }
                }

                if (user != null) {
                    // Existing routing still handles roles and first-login password changes.
                    openHome(user)
                }
                // Without a saved session, leave the normal login form available.
            } catch (_: TimeoutCancellationException) {
                showRestoreError()
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                showRestoreError()
            } finally {
                loginInProgress = false

                if (!isFinishing && !isDestroyed) {
                    emailInput.isEnabled = true
                    passwordInput.isEnabled = true
                    loginButton.isEnabled = true
                    loginButton.setText(R.string.log_in)
                }
            }
        }
    }

    private fun showRestoreError() {
        if (isFinishing || isDestroyed) return

        // Keep the stored session so a temporary connection failure can be retried.
        showLoginError(R.string.saved_account_unavailable)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.saved_account_title)
            .setMessage(R.string.saved_account_unavailable)
            .setPositiveButton(R.string.retry_saved_account) { _, _ ->
                restoreSavedSession()
            }
            .setNegativeButton(R.string.use_login_form, null)
            .show()
    }

    private fun updateAccountHelp() {
        val helpButton =
            findViewById<MaterialButton>(R.id.account_help_button)
        val helpText =
            findViewById<TextView>(R.id.account_help_text)

        helpText.isVisible = accountHelpExpanded

        helpButton.setText(
            if (accountHelpExpanded) {
                R.string.account_help_hide
            } else {
                R.string.account_help_show
            }
        )

        // Tell screen readers whether the information is expanded.
        ViewCompat.setStateDescription(
            helpButton,
            getString(
                if (accountHelpExpanded) {
                    R.string.state_expanded
                } else {
                    R.string.state_collapsed
                }
            )
        )
    }

    private fun attemptLogin() {
        // Ignore repeated taps while an account lookup is running.
        if (loginInProgress) return

        emailLayout.error = null
        passwordLayout.error = null
        loginError.isVisible = false

        val email = emailInput.text?.toString()?.trim().orEmpty()

        // Do not trim passwords because spaces may be intentional.
        val password = passwordInput.text?.toString().orEmpty()

        if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            emailLayout.error = getString(R.string.invalid_email)
            emailInput.requestFocus()
            return
        }

        if (password.isEmpty()) {
            passwordLayout.error = getString(R.string.password_required)
            passwordInput.requestFocus()
            return
        }

        loginInProgress = true
        loginButton.isEnabled = false
        loginButton.setText(R.string.logging_in)

        lifecycleScope.launch {
            try {
                val user = withContext(Dispatchers.IO) {
                    (application as MHealthApplication)
                        .userRepository
                        .authenticate(email, password)
                }

                if (user == null) {
                    showLoginError(R.string.invalid_credentials)
                } else {
                    openHome(user)
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                showLoginError(R.string.login_unavailable)
            } finally {
                loginInProgress = false

                if (!isFinishing && !isDestroyed) {
                    loginButton.isEnabled = true
                    loginButton.setText(R.string.log_in)
                }
            }
        }
    }

    private fun showLoginError(messageId: Int) {
        loginError.setText(messageId)
        loginError.isVisible = true
    }

    private fun openHome(user: AppUser) {
        // Do not pass the entered password to the next screen.
        passwordInput.text?.clear()

        ViewCompat.getWindowInsetsController(passwordInput)
            ?.hide(WindowInsetsCompat.Type.ime())

        DemoSession.signIn(user)

        // Back from the home screen should not reopen the submitted form.
        SessionRouter.openCurrentScreen(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(
            KEY_ACCOUNT_HELP_EXPANDED,
            accountHelpExpanded
        )
        super.onSaveInstanceState(outState)
    }

    companion object {
        private const val KEY_ACCOUNT_HELP_EXPANDED =
            "account_help_expanded"
    }
}