package com.example.final_project.data.repository

import com.example.final_project.data.model.AppUser
import com.example.final_project.data.model.UserRole
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.exception.AuthRestException
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.functions.functions
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import io.github.jan.supabase.auth.status.SessionStatus

class SupabaseUserRepository(
    // Shared Supabase client; its auth session is also used by practice uploads.
    private val client: SupabaseClient
) {

    // Serialize account operations so logout cannot race a password update.
    private val accountMutex = Mutex()

    // Screens use this account list after login without another request.
    @Volatile
    private var cachedUsers: List<AppUser> = emptyList()

    // Return null for incorrect credentials; let connection or profile errors reach the login error handler.
    suspend fun authenticate(
        email: String,
        password: String
    ): AppUser? = accountMutex.withLock {
        client.auth.awaitInitialization()
        client.auth.clearSession()
        cachedUsers = emptyList()

        try {
            client.auth.signInWith(Email) {
                this.email = email
                this.password = password
            }
            loadSignedInUser()
        } catch (exception: Exception) {
            // A failed or cancelled login must not leave an active client session.
            withContext(NonCancellable) {
                client.auth.clearSession()
            }

            if (
                exception is AuthRestException &&
                exception.error == "invalid_credentials"
            ) {
                null
            } else {
                throw exception
            }
        }
    }

    suspend fun changeTemporaryPassword(
        // UUID of the current account, checked again before changing its password.
        userId: String,
        newPassword: String
    ): AppUser = accountMutex.withLock {
        require(newPassword.length >= 8)
        require(client.auth.currentUserOrNull()?.id == userId)

        val user = requireNotNull(userById(userId))
        require(user.firstLogin)

        // Auth password and profile flag are separate requests; the password may change even if the flag update fails.
        client.auth.updateUser {
            password = newPassword
        }

        val result = client.from("profiles").update(
            {
                set("first_login", false)
            }
        ) {
            select()
            filter {
                eq("id", userId)
            }
        }

        check(JSONArray(result.data).length() == 1) {
            "The profile's first-login flag was not updated."
        }

        val updatedUser = user.copy(firstLogin = false)

        cachedUsers = cachedUsers.map {
            if (it.id == userId) updatedUser else it
        }

        updatedUser
    }

    suspend fun signOut() {
        accountMutex.withLock {
            try {
                // Bound the network attempt; always clear local credentials.
                withTimeoutOrNull(5_000L) {
                    client.auth.signOut()
                }
            } finally {
                withContext(NonCancellable) {
                    client.auth.clearSession()
                }

                cachedUsers = emptyList()
            }
        }
    }

    // Restore the account without asking for its email or password again.
    suspend fun restoreSession(): AppUser? = accountMutex.withLock {
        client.auth.awaitInitialization()

        if (client.auth.sessionStatus.value is SessionStatus.NotAuthenticated) {
            cachedUsers = emptyList()
            return@withLock null
        }

        // A temporary refresh failure must not be treated as an intentional logout.
        checkNotNull(client.auth.currentSessionOrNull()) {
            "The saved sign-in session could not be restored."
        }

        // Do not clear saved tokens if loading profiles fails temporarily.
        loadSignedInUser()
    }

    // Both a new login and a restored session load profiles through the same path.
    private suspend fun loadSignedInUser(): AppUser {
        // Use the authenticated UUID to find the matching application profile.
        val authUser = checkNotNull(client.auth.currentUserOrNull())

        // RLS limits this response to profiles this account can read.
        val profiles = JSONArray(
            client.from("profiles").select().data
        )

        val users = List(profiles.length()) { index ->
            val profile = profiles.getJSONObject(index)

            toUser(
                profile = profile,
                // Auth supplies only the signed-in account's email; other readable profiles have no email field here.
                email = if (profile.getString("id") == authUser.id) {
                    authUser.email.orEmpty()
                } else {
                    ""
                }
            )
        }

        val user = users.singleOrNull { it.id == authUser.id }
            ?: error("The signed-in account has no readable profile.")

        currentCoroutineContext().ensureActive()
        cachedUsers = users
        return user
    }

    // Refresh after returning to the clinician screen so patient assignments stay current.
    suspend fun refreshAssignedPatients(): List<AppUser> = accountMutex.withLock {
        val user = loadSignedInUser()
        check(user.role == UserRole.CLINICIAN)
        assignedPatients(user.id)
    }

    // Patient provisioning uses the same trusted Supabase project as existing sign-in.
    // The matching server source is supabase/functions/create-patient/index.ts:
    // it verifies the JWT, checks CLINICIAN, and derives the assignment server-side.
    suspend fun createPatient(
        name: String,
        email: String,
        temporaryPassword: String,
        targetDbfs: Double,
        requestId: String
    ): String = accountMutex.withLock {
        val clinicianId = checkNotNull(client.auth.currentUserOrNull()?.id)
        check(userById(clinicianId)?.role == UserRole.CLINICIAN)
        require(name.trim().isNotEmpty() && name.length <= 120)
        require(email.trim().isNotEmpty())
        require(temporaryPassword.length in 12..128)
        require(targetDbfs.isFinite() && targetDbfs in -120.0..0.0)
        // Only the clinician's explicit Create patient action submits these fields.
        val response = client.functions.invoke(
            function = "create-patient",
            body = buildJsonObject {
                put("name", name.trim())
                put("email", email.trim())
                put("temporary_password", temporaryPassword)
                put("target_dbfs", targetDbfs)
                put("request_id", requestId)
            }
        )
        val patientId = JSONObject(response.bodyAsText()).getString("patient_id")
        loadSignedInUser()
        patientId
    }

    // Find an existing account without making another network request.
    fun userById(userId: String): AppUser? {
        return cachedUsers.firstOrNull { it.id == userId }
    }

    // Only return patients assigned to this clinician.
    fun assignedPatients(clinicianId: String): List<AppUser> {
        return cachedUsers.filter { user ->
            user.role == UserRole.PATIENT &&
                    user.assignedClinicianId == clinicianId
        }
    }

    // Use both IDs when opening a patient's nested clinician screen; a readable cache entry alone is not enough.
    fun assignedPatient(
        clinicianId: String,
        patientId: String
    ): AppUser? {
        return assignedPatients(clinicianId).firstOrNull {
            it.id == patientId
        }
    }

    private fun toUser(
        // Profile row returned by the Data API. Its role strings must match UserRole enum names.
        profile: JSONObject,
        // Email from Auth for the signed-in account, or an empty string for another visible profile.
        email: String
    ): AppUser {
        return AppUser(
            id = profile.getString("id"),
            name = profile.getString("name"),
            email = email,
            role = UserRole.valueOf(profile.getString("role")),
            assignedClinicianId =
                if (profile.isNull("assigned_clinician_id")) {
                    null
                } else {
                    profile.getString("assigned_clinician_id")
                },
            firstLogin = profile.getBoolean("first_login")
        )
    }
}