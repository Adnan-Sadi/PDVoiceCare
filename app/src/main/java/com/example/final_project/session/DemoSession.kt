package com.example.final_project.session

import com.example.final_project.data.model.AppUser

// Keep the authenticated account in memory rather than saving a demo login.
object DemoSession {

    var user: AppUser? = null
        private set

    fun signIn(user: AppUser) {
        this.user = user
    }

    fun clear() {
        user = null
    }
}