package com.example.final_project.data.repository

import android.content.Context
import android.util.AtomicFile
import com.example.final_project.data.model.AppUser
import com.example.final_project.data.model.UserRole
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import org.json.JSONObject

// Keep JSON storage and account lookup outside the screen classes.
class DemoUserRepository(context: Context) {

    private val appContext = context.applicationContext

    // This private copy can be updated and is excluded from automatic backup.
    private val accountFile = AtomicFile(
        File(appContext.noBackupFilesDir, "users.json")
    )

    // Screens use this account list after login without reading disk again.
    @Volatile
    private var cachedUsers: List<AppUser> = emptyList()

    // Call this on a background thread because it reads a file.
    @Synchronized
    fun authenticate(email: String, password: String): AppUser? {
        val document = readDocument()
        refreshCache(document)

        val accounts = document.getJSONArray("users")

        for (index in 0 until accounts.length()) {
            val account = accounts.getJSONObject(index)

            // Email matching ignores case, but password matching remains exact.
            if (
                account.getString("email").equals(email, ignoreCase = true) &&
                account.getString("password") == password
            ) {
                return toUser(account)
            }
        }

        return null
    }

    // Update the password and first-login flag in the same JSON write.
    @Synchronized
    fun changeTemporaryPassword(userId: String, newPassword: String): AppUser {
        require(newPassword.length >= 8)

        val document = readDocument()
        val accounts = document.getJSONArray("users")

        val account = (0 until accounts.length())
            .map { accounts.getJSONObject(it) }
            .first { it.getString("id") == userId }

        require(account.getBoolean("firstLogin"))
        require(account.getString("password") != newPassword)

        account.put("password", newPassword)
        account.put("firstLogin", false)

        writeDocument(document)
        refreshCache(document)

        return toUser(account)
    }

    // Find an existing account without reading the account file again.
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

    fun assignedPatient(clinicianId: String, patientId: String): AppUser? {
        return assignedPatients(clinicianId).firstOrNull {
            it.id == patientId
        }
    }

    private fun readDocument(): JSONObject {
        val jsonText = try {
            accountFile.openRead().bufferedReader().use { it.readText() }
        } catch (_: FileNotFoundException) {
            // Seed the writable file only when no saved copy exists.
            val seed = appContext.assets.open("users.json")
                .bufferedReader()
                .use { it.readText() }

            writeDocument(JSONObject(seed))
            seed
        }

        return JSONObject(jsonText)
    }

    private fun writeDocument(document: JSONObject) {
        var output: FileOutputStream? = null

        try {
            val stream = accountFile.startWrite()
            output = stream

            stream.write(document.toString(2).toByteArray(Charsets.UTF_8))
            accountFile.finishWrite(stream)
        } catch (exception: Exception) {
            output?.let { accountFile.failWrite(it) }
            throw exception
        }
    }

    private fun refreshCache(document: JSONObject) {
        val accounts = document.getJSONArray("users")

        cachedUsers = List(accounts.length()) { index ->
            toUser(accounts.getJSONObject(index))
        }
    }

    private fun toUser(account: JSONObject): AppUser {
        // The account record determines the role, not a login-screen choice.
        val role = when (account.getString("role")) {
            "patient" -> UserRole.PATIENT
            "clinician" -> UserRole.CLINICIAN
            else -> error("Unsupported role in demo account data.")
        }

        val assignedClinicianId =
            if (account.isNull("assignedClinicianId")) {
                null
            } else {
                account.getString("assignedClinicianId")
            }

        return AppUser(
            id = account.getString("id"),
            name = account.getString("name"),
            email = account.getString("email"),
            role = role,
            assignedClinicianId = assignedClinicianId,
            firstLogin = account.getBoolean("firstLogin")
        )
    }
}