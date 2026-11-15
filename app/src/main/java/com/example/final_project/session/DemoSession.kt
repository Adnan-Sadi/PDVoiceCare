package com.example.final_project.session

import com.example.final_project.data.model.AppUser

// Keep the authenticated account in memory rather than saving a demo login.
object DemoSession {

    // Current real account used by screen routing. The historical class name does not make this a demo login.
    var user: AppUser? = null
        private set

    fun signIn(user: AppUser) {
        this.user = user
    }

    fun clear() {
        user = null
    }
}