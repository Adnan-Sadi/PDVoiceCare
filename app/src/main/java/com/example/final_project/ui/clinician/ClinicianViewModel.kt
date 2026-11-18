package com.example.final_project.ui.clinician

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.final_project.MHealthApplication
import com.example.final_project.data.model.TremorAnalysis
import com.example.final_project.data.model.AppUser
import com.example.final_project.data.model.PracticePlan
import com.example.final_project.data.model.SavedPracticeSession
import com.example.final_project.data.model.SavedPracticeAttempt
import com.example.final_project.data.model.DailyPracticeProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ClinicianUiState(
    val loading: Boolean = true,
    val saving: Boolean = false,
    val patients: List<AppUser> = emptyList(),
    val plan: PracticePlan? = null,
    val sessions: List<SavedPracticeSession> = emptyList(),
    val daily: List<DailyPracticeProgress> = emptyList(),
    val attempts: List<SavedPracticeAttempt> = emptyList(),
    val tremorAnalysis: TremorAnalysis? = null,
    val tremorError: String? = null,
    val error: String? = null,
    val message: String? = null
)

// Network operations survive rotation; views never own a pending plan save.
class ClinicianViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MHealthApplication
    private val mutableState = MutableStateFlow(ClinicianUiState())
    val state = mutableState.asStateFlow()
    private var loadJob: Job? = null

    fun refresh(clinicianId: String, patientId: String?, sessionId: String?) {
        if (state.value.saving) return
        loadJob?.cancel()
        mutableState.value = state.value.copy(loading = true, error = null, message = null)
        loadJob = viewModelScope.launch {
            try {
                val patients = app.userRepository.refreshAssignedPatients()
                check(patients.all { it.assignedClinicianId == clinicianId })
                if (patientId == null) {
                    mutableState.value = ClinicianUiState(loading = false, patients = patients)
                    return@launch
                }
                check(patients.any { it.id == patientId })
                coroutineScope {
                    val plan = async { app.speechRepository.loadPlan(patientId) }
                    val sessions = async { app.speechRepository.savedSessions(patientId) }
                    val daily = async { app.speechRepository.savedDailyProgress(patientId) }
                    val records = sessions.await()
                    val selected = if (sessionId == null) records.firstOrNull()
                        else records.firstOrNull { it.id == sessionId }
                    val attempts = if (selected == null) emptyList()
                        else app.speechRepository.savedAttempts(patientId, selected.id)
                    // A missing migration/network error must not masquerade as a negative classification.
                    var tremorError: String? = null
                    val tremor = if (selected == null) null else try {
                        app.speechRepository.savedTremorAnalysis(patientId, selected.id)
                    } catch (exception: CancellationException) {
                        throw exception
                    } catch (_: Exception) {
                        tremorError = "Motion results could not be loaded. Check your connection and database setup, then refresh."
                        null
                    }
                    mutableState.value = ClinicianUiState(
                        loading = false,
                        patients = patients,
                        plan = plan.await(),
                        sessions = records,
                        daily = daily.await(),
                        attempts = attempts,
                        tremorAnalysis = tremor,
                        tremorError = tremorError
                    )
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                mutableState.value = state.value.copy(
                    loading = false,
                    error = "Patient information could not be loaded. Check your connection and retry."
                )
            }
        }
    }

    fun savePlan(plan: PracticePlan) {
        if (state.value.saving) return
        try {
            plan.validate()
        } catch (exception: IllegalArgumentException) {
            mutableState.value = state.value.copy(error = exception.message)
            return
        }
        loadJob?.cancel()
        mutableState.value = state.value.copy(saving = true, error = null, message = null)
        viewModelScope.launch {
            try {
                val saved = app.speechRepository.savePlan(plan)
                mutableState.value = state.value.copy(
                    saving = false, plan = saved,
                    message = "Practice plan saved. Changes apply to the next session."
                )
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                mutableState.value = state.value.copy(
                    saving = false,
                    error = "The plan could not be saved, or it changed elsewhere. Reload before trying again."
                )
            }
        }
    }
}
