package com.example.final_project.data.remote

import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.functions.Functions

object SupabaseProvider {

    // Create one client on first use and share its auth session across both repositories.
    val client by lazy {
        createSupabaseClient(
            supabaseUrl = "https://fmrporuwrdsvwemulfrv.supabase.co",
            supabaseKey = "sb_publishable_FtWzWZo-6kcJT5c6W7SL3g_i-u8LEnB"
        ) {
            install(Auth) {
                // Save session tokens locally and restore them when the app starts.
                // The entered password is not saved here.
                autoLoadFromStorage = true
                autoSaveToStorage = true

                // Keep the active session when the app moves into the background.
                enableLifecycleCallbacks = false

                // Refresh the access token using the saved refresh token when needed.
                alwaysAutoRefresh = true
            }

            install(Postgrest)
            install(Functions)
        }
    }
}