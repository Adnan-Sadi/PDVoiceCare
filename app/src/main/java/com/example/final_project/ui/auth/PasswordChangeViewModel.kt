package com.example.final_project.ui.auth

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.example.final_project.MHealthApplication
import com.example.final_project.data.model.AppUser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PasswordChangeState(
    val saving: Boolean = false,
    val savedUser: AppUser? = null,
    val failed: Boolean = false
)

// Keep an in-progress write alive when the activity is recreated.
class PasswordChangeViewModel(application: Application) :
    AndroidViewModel(application) {

    private val repository =
        (application as MHealthApplication).userRepository

    private val mutableState = MutableLiveData(PasswordChangeState())
    val state: LiveData<PasswordChangeState> = mutableState

    fun changePassword(userId: String, newPassword: String) {
        if (mutableState.value?.saving == true) return
        if (mutableState.value?.savedUser != null) return

        mutableState.value = PasswordChangeState(saving = true)

        viewModelScope.launch {
            try {
                val updatedUser = withContext(Dispatchers.IO) {
                    repository.changeTemporaryPassword(userId, newPassword)
                }

                mutableState.value =
                    PasswordChangeState(savedUser = updatedUser)
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                mutableState.value = PasswordChangeState(failed = true)
            }
        }
    }
}