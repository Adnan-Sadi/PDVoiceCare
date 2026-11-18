package com.example.final_project.ui.clinician

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.final_project.MHealthApplication
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class AddPatientUiState(
    val saving: Boolean = false,
    val patientId: String? = null,
    val name: String = "",
    val email: String = "",
    val error: String? = null
)

class AddPatientViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = (application as MHealthApplication).userRepository
    private val mutableState = MutableStateFlow(AddPatientUiState())
    val state = mutableState.asStateFlow()
    private var requestId = UUID.randomUUID().toString()
    private var lastFingerprint: String? = null

    fun create(name: String, email: String, password: String, targetDbfs: Double) {
        if (state.value.saving || state.value.patientId != null) return
        // Remember a digest, never a saved password, to reuse the request ID on retries.
        val payload = listOf(name.trim(), email.trim(), password, targetDbfs.toString())
            .joinToString("\u0000")
        val fingerprint = MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray()).joinToString("") { "%02x".format(it) }
        if (lastFingerprint != null && lastFingerprint != fingerprint) {
            requestId = UUID.randomUUID().toString()
        }
        lastFingerprint = fingerprint
        mutableState.value = AddPatientUiState(saving = true, name = name.trim(), email = email.trim())
        viewModelScope.launch {
            try {
                val id = repository.createPatient(name, email, password, targetDbfs, requestId)
                mutableState.value = state.value.copy(saving = false, patientId = id)
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                mutableState.value = state.value.copy(
                    saving = false,
                    error = "Patient setup could not be completed. Check the details and connection, then retry. " +
                            "An existing email cannot be reassigned. Contact your administrator if this continues."
                )
            }
        }
    }
}
