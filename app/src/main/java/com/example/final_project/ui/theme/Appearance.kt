package com.example.final_project.ui.theme

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import com.example.final_project.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

// Store only the non-sensitive appearance preference here.
object Appearance {

    private const val PREFERENCES = "appearance"
    private const val KEY_MODE = "night_mode"

    private val modes = intArrayOf(
        AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
        AppCompatDelegate.MODE_NIGHT_NO,
        AppCompatDelegate.MODE_NIGHT_YES
    )

    private fun savedMode(context: Context): Int {
        val stored = context.getSharedPreferences(
            PREFERENCES,
            Context.MODE_PRIVATE
        ).getInt(KEY_MODE, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)

        return if (stored in modes) {
            stored
        } else {
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
    }

    fun applySaved(context: Context) {
        AppCompatDelegate.setDefaultNightMode(savedMode(context))
    }

    fun showDialog(context: Context) {
        val selectedIndex = modes.indexOf(savedMode(context)).coerceAtLeast(0)

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.appearance_title)
            .setSingleChoiceItems(
                R.array.appearance_options,
                selectedIndex
            ) { dialog, index ->
                dialog.dismiss()

                context.getSharedPreferences(
                    PREFERENCES,
                    Context.MODE_PRIVATE
                ).edit()
                    .putInt(KEY_MODE, modes[index])
                    .apply()

                // AppCompat recreates affected screens using the selected theme.
                AppCompatDelegate.setDefaultNightMode(modes[index])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}