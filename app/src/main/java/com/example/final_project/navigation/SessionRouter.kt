package com.example.final_project.navigation

import android.app.Activity
import android.content.Intent
import com.example.final_project.session.DemoSession
import com.example.final_project.ui.auth.ChangePasswordActivity
import com.example.final_project.ui.auth.MainActivity
import com.example.final_project.ui.home.HomeActivity
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.example.final_project.MHealthApplication
import com.example.final_project.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// Keep login, password-gate and logout routing in one place.
object SessionRouter {

    fun openCurrentScreen(activity: Activity) {
        val user = DemoSession.user

        // Choose the next screen from the signed-in profile, including the first-login password step.
        val destination = when {
            user == null -> MainActivity::class.java
            user.firstLogin -> ChangePasswordActivity::class.java
            else -> HomeActivity::class.java
        }

        val intent = Intent(activity, destination).apply {
            // Remove completed authentication screens and protected history.
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TASK
        }

        activity.startActivity(intent)
        activity.finish()
    }

    fun logOut(activity: ComponentActivity) {
        // Ignore repeated logout taps after the local account has been cleared.
        if (DemoSession.user == null) return

        // Clear screen access immediately while the repository finishes signing out.
        DemoSession.clear()

        activity.lifecycleScope.launch {
            try {
                (activity.application as MHealthApplication)
                    .userRepository
                    .signOut()
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                Toast.makeText(
                    activity,
                    R.string.logout_local_only,
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    openCurrentScreen(activity)
                }
            }
        }
    }
}