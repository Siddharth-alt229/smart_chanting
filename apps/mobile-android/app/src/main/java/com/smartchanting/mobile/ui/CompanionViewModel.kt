
package com.smartchanting.mobile.ui

import android.content.Context
import com.smartchanting.mobile.data.AuthRepository
import com.smartchanting.mobile.data.RegisterRequest
import com.smartchanting.mobile.data.SessionItem
import com.smartchanting.mobile.data.LinkedDevice
import com.smartchanting.mobile.data.DeviceDetail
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
    val message: String? = null,
    val devices: List<LinkedDevice> = emptyList(),
    val sessions: List<SessionItem> = emptyList(),
    val selectedDevice: DeviceDetail? = null,
    val loadingDevices: Boolean = false,
    val loadingSessions: Boolean = false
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

            if (user != null) refreshOverview()
        }
    }

    private fun launchAction(
        action: suspend () -> Unit,
        successMessage: String? = null
    ) {
        if (_state.value.busy) return

        scope.launch {
            _state.value = _state.value.copy(
                busy = true,
                error = null,
                message = null
            )

            try {
                action()
                _state.value = _state.value.copy(
                    busy = false,
                    message = successMessage
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value = _state.value.copy(
                    busy = false,
                    error = error.message ?: "The request failed."
                )
            }
        }
    }

    fun login(identifier: String, password: String) {
        launchAction({
            val user = repository.login(identifier, password)
            _state.value = CompanionUiState(
                restoring = false,
                user = user
            )
            refreshOverview()
        })
    }

    fun register(request: RegisterRequest) {
        launchAction(
            action = {
                repository.register(request)
            },
            successMessage = "Account created. You can now sign in."
        )
    }

    fun logout() {
        launchAction({
            repository.logout()
            _state.value = CompanionUiState(restoring = false)
        })
    }

    fun refreshOverview() {
        loadDevices()
        loadSessions()
        refreshProfile()
    }

    private fun refreshProfile() {
        scope.launch {
            try {
                val user = repository.getProfile()
                _state.value = _state.value.copy(user = user)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Keep the existing profile visible if a refresh fails.
            }
        }
    }

    fun loadDevices() {
        scope.launch {
            _state.value = _state.value.copy(loadingDevices = true)
            try {
                val devices = repository.loadDevices()
                _state.value = _state.value.copy(
                    devices = devices,
                    loadingDevices = false
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value = _state.value.copy(
                    loadingDevices = false,
                    error = error.message ?: "Unable to load devices."
                )
            }
        }
    }

    fun loadSessions() {
        scope.launch {
            _state.value = _state.value.copy(loadingSessions = true)
            try {
                val sessions = repository.loadSessions()
                _state.value = _state.value.copy(
                    sessions = sessions,
                    loadingSessions = false
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value = _state.value.copy(
                    loadingSessions = false,
                    error = error.message ?: "Unable to load sessions."
                )
            }
        }
    }

    fun loadDevice(deviceId: String) {
        scope.launch {
            _state.value = _state.value.copy(
                busy = true,
                error = null,
                selectedDevice = null
            )
            try {
                val device = repository.loadDevice(deviceId)
                _state.value = _state.value.copy(
                    busy = false,
                    selectedDevice = device
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value = _state.value.copy(
                    busy = false,
                    error = error.message ?: "Unable to load device."
                )
            }
        }
    }

    fun updateProfile(
        firstName: String,
        lastName: String,
        email: String
    ) {
        launchAction({
            val user = repository.updateProfile(firstName, lastName, email)
            _state.value = _state.value.copy(user = user)
        }, "Profile updated.")
    }

    fun changePassword(currentPassword: String, newPassword: String) {
        launchAction({
            repository.changePassword(currentPassword, newPassword)
            loadSessions()
        }, "Password changed. Other sessions have been revoked.")
    }

    fun revokeSession(sessionId: String) {
        launchAction({
            repository.revokeSession(sessionId)
            val sessions = repository.loadSessions()
            _state.value = _state.value.copy(sessions = sessions)
        }, "Session revoked.")
    }

    fun renameDevice(deviceId: String, name: String) {
        launchAction({
            repository.renameDevice(deviceId, name)
            val detail = repository.loadDevice(deviceId)
            val devices = repository.loadDevices()
            _state.value = _state.value.copy(
                selectedDevice = detail,
                devices = devices
            )
        }, "Device renamed.")
    }

    fun deleteDevice(deviceId: String, password: String) {
        launchAction({
            repository.deleteDevice(deviceId, password)
            _state.value = _state.value.copy(
                selectedDevice = null,
                devices = repository.loadDevices()
            )
        }, "Device deleted.")
    }

    fun deleteAccount(password: String) {
        launchAction({
            repository.deleteAccount(password)
            _state.value = CompanionUiState(restoring = false)
        })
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
