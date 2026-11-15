package com.example.final_project.data.model

// Only these two account roles are supported by the mobile app.
enum class UserRole {
    PATIENT,
    CLINICIAN
}

// Keep account details separate from the password used during demo login.
data class AppUser(
    val id: String,
    val name: String,
    val email: String,
    val role: UserRole,
    val assignedClinicianId: String?,
    val firstLogin: Boolean
)