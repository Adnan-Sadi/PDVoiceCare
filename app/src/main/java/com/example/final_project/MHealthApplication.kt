package com.example.final_project

import android.app.Application
import com.example.final_project.data.remote.SupabaseProvider
import com.example.final_project.data.repository.SupabaseUserRepository
import com.example.final_project.data.repository.SpeechPracticeRepository
import com.example.final_project.ui.theme.Appearance

// Share the repository and apply appearance before screens are displayed.
class MHealthApplication : Application() {

    val userRepository by lazy {
        SupabaseUserRepository(SupabaseProvider.client)
    }

    val speechRepository by lazy {
        SpeechPracticeRepository(this, SupabaseProvider.client)
    }

    override fun onCreate() {
        super.onCreate()
        Appearance.applySaved(this)
    }
}