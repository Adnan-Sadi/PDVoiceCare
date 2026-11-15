package com.example.final_project.data.remote

import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest

object SupabaseProvider {

    // Create one client on first use and share its auth session across both repositories.
    val client by lazy {
        createSupabaseClient(
            supabaseUrl = "https://fmrporuwrdsvwemulfrv.supabase.co",
            supabaseKey = "sb_publishable_FtWzWZo-6kcJT5c6W7SL3g_i-u8LEnB"
        ) {
            install(Auth) {
                // Preserve the current app's sign-in-per-process behavior.
                autoLoadFromStorage = false
                autoSaveToStorage = false
            }

            install(Postgrest)
        }
    }
}