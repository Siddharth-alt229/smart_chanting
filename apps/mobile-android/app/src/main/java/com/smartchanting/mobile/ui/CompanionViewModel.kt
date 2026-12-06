
package com.smartchanting.mobile.ui

import android.content.Context
import com.smartchanting.mobile.data.AuthRepository
import com.smartchanting.mobile.data.RegisterRequest
import com.smartchanting.mobile.data.SessionStore
import com.smartchanting.mobile.data.UserProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.Closeable

data class CompanionUiState(
    val restoring: Boolean = true,
    val busy: Boolean = false,
    val user: UserProfile? = null,
    val error: String? = null,
    val message: String? = null
)

class CompanionViewModel(context: Context) : Closeable {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate
    )

    private val repository = AuthRepository.create(
        SessionStore(context.applicationContext)
    )

    private val _state = MutableStateFlow(CompanionUiState())
    val state: StateFlow<CompanionUiState> = _state.asStateFlow()

    init {
        scope.launch {
            var restoreError: String? = null

            val user = try {
                repository.restoreSession()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                restoreError = error.message
                    ?: "Unable to restore your session."
                null
            }

            _state.value = CompanionUiState(
                restoring = false,
                user = user,
                error = restoreError
            )
        }
    }

    fun login(identifier: String, password: String) {
        if (_state.value.busy) return

        scope.launch {
            _state.value = _state.value.copy(
                busy = true,
                error = null,
                message = null
            )

            try {
                val user = repository.login(identifier, password)
                _state.value = CompanionUiState(
                    restoring = false,
                    user = user
                )
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                _state.value = _state.value.copy(
                    busy = false,
                    error = error.message ?: "Unable to sign in."
                )
            }
        }
    }

    fun register(request: RegisterRequest) {
        if (_state.value.busy) return

        scope.launch {
            _state.value = _state.value.copy(
                busy = true,
                error = null,
                message = null
            )

            try {
                val user = repository.register(request)
                _state.value = _state.value.copy(
                    busy = false,
                    message = "Account @${user.username} created. You can now sign in."
                )
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                _state.value = _state.value.copy(
                    busy = false,
                    error = error.message ?: "Registration failed."
                )
            }
        }
    }

    fun logout() {
        if (_state.value.busy) return

        scope.launch {
            _state.value = _state.value.copy(
                busy = true,
                error = null
            )

            try {
                repository.logout()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
            } finally {
                _state.value = CompanionUiState(
                    restoring = false
                )
            }
        }
    }

    fun clearMessages() {
        _state.value = _state.value.copy(
            error = null,
            message = null
        )
    }

    override fun close() {
        scope.cancel()
    }
}
