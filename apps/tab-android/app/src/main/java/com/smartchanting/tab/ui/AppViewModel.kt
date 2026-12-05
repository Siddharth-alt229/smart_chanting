package com.smartchanting.tab.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.smartchanting.tab.SmartChantingApp
import com.smartchanting.tab.crypto.KeystoreFaultException
import com.smartchanting.tab.data.ActiveSession
import com.smartchanting.tab.data.ApiFailure
import com.smartchanting.tab.data.AuthRepository
import com.smartchanting.tab.data.LogoutOutcome
import com.smartchanting.tab.data.RefreshOutcome
import com.smartchanting.tab.data.SessionState
import com.smartchanting.tab.data.isAllowedTabRole
import com.smartchanting.tab.service.TabConnectionService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.isActive

data class LoginFormState(
    val username: String = "",
    val password: String = "",
    val deviceName: String = AuthRepository.DEFAULT_DEVICE_NAME,
    val errorMessage: String? = null,
    val rateLimitSecondsRemaining: Int = 0
)

sealed interface ScreenState {
    data class Locked(val form: LoginFormState) : ScreenState
    data class Authenticating(val form: LoginFormState) : ScreenState
    data class LoggedIn(
        val session: ActiveSession,
        val statusNotice: String? = null,
        val isLoggingOut: Boolean = false
    ) : ScreenState
}

class AppViewModel(
    private val appContext: Context,
    private val authRepository: AuthRepository,
    private val hasNetworkProvider: () -> Boolean = { true }
) : ViewModel() {

    private val _uiState = MutableStateFlow<ScreenState>(ScreenState.Locked(LoginFormState()))
    val uiState: StateFlow<ScreenState> = _uiState.asStateFlow()

    private var rateLimitJob: Job? = null
    private var backoffJob: Job? = null
    private var foregroundPollingJob: Job? = null
    private var currentBackoffSeconds: Int = INITIAL_BACKOFF_SECONDS

    private val deviceFetchMutex = Mutex()
    private var activeDeviceFetchJob: Job? = null

    init {
        viewModelScope.launch {
            authRepository.sessionState.collect { repoState ->
                if (repoState is SessionState.Locked) {
                    TabConnectionService.stopService(appContext)
                    if (_uiState.value is ScreenState.LoggedIn) {
                        stopBackoff()
                        _uiState.value = ScreenState.Locked(LoginFormState())
                    }
                }
            }
        }

        viewModelScope.launch {
            val keyCheck = authRepository.ensureDeviceKeyReady()
            keyCheck.onFailure { err ->
                updateLockedForm { it.copy(errorMessage = err.message ?: "AndroidKeyStore failure") }
            }

            if (authRepository.hasStoredRefreshToken()) {
                val cached = authRepository.restoreCachedSession()
                if (cached != null) {
                    TabConnectionService.startService(appContext)
                    _uiState.value = ScreenState.LoggedIn(session = cached.copy(isOnline = false))
                    performStartupRefreshAndDeviceFetch()
                } else {
                    TabConnectionService.stopService(appContext)
                    _uiState.value = ScreenState.Locked(LoginFormState())
                }
            } else {
                TabConnectionService.stopService(appContext)
                _uiState.value = ScreenState.Locked(LoginFormState())
            }
        }
        viewModelScope.launch {
            val app = appContext.applicationContext as SmartChantingApp

            app.mediaDao.observePendingSyncOperations().collect { pending ->
                if (
                    pending.isNotEmpty() &&
                    _uiState.value is ScreenState.LoggedIn &&
                    hasNetworkProvider()
                ) {
                    runCatching {
                        app.syncEngine.syncNow()
                    }
                }
            }
        }
    }

    fun onUsernameChanged(value: String) {
        updateLockedForm { it.copy(username = value, errorMessage = null) }
    }

    fun onPasswordChanged(value: String) {
        updateLockedForm { it.copy(password = value, errorMessage = null) }
    }

    fun onDeviceNameChanged(value: String) {
        val capped = value.take(AuthRepository.MAX_DEVICE_NAME_LENGTH)
        updateLockedForm { it.copy(deviceName = capped, errorMessage = null) }
    }

    fun submitLogin() {
        val current = _uiState.value
        val form = when (current) {
            is ScreenState.Locked -> current.form
            is ScreenState.Authenticating -> return
            is ScreenState.LoggedIn -> return
        }
        if (form.rateLimitSecondsRemaining > 0) return

        val clearedForm = form.copy(errorMessage = null)
        _uiState.value = ScreenState.Authenticating(clearedForm)

        viewModelScope.launch {
            val result = authRepository.login(
                rawUsername = clearedForm.username,
                rawPassword = clearedForm.password,
                rawDeviceName = clearedForm.deviceName
            )

            result.fold(
                onSuccess = { session ->
                    stopBackoff()
                    currentBackoffSeconds = INITIAL_BACKOFF_SECONDS
                    val onlineSession = authRepository.setOnlineStatus(true) ?: session.copy(isOnline = true)
                    TabConnectionService.startService(appContext)
                    _uiState.value = ScreenState.LoggedIn(session = onlineSession, statusNotice = null)
                    startForegroundPolling()
                    triggerCoalescedDeviceFetch()
                    syncPendingOperations()
                },
                onFailure = { error ->
                    when (error) {
                        is ApiFailure.RateLimited -> {
                            startRateLimitCountdown(
                                baseForm = clearedForm.copy(errorMessage = error.userMessage),
                                seconds = error.retryAfterSeconds
                            )
                        }
                        is ApiFailure -> {
                            _uiState.value = ScreenState.Locked(
                                clearedForm.copy(errorMessage = error.userMessage)
                            )
                        }
                        is KeystoreFaultException -> {
                            _uiState.value = ScreenState.Locked(
                                clearedForm.copy(errorMessage = error.message ?: "Device Keystore error")
                            )
                        }
                        else -> {
                            _uiState.value = ScreenState.Locked(
                                clearedForm.copy(errorMessage = error.message ?: "Login failed")
                            )
                        }
                    }
                }
            )
        }
    }

    fun onNetworkAvailable() {
        viewModelScope.launch {
            if (_uiState.value !is ScreenState.LoggedIn) return@launch
            if (!hasNetworkProvider()) {
                markOfflineAndScheduleBackoff()
                return@launch
            }
            triggerCoalescedDeviceFetch()
            syncPendingOperations()
        }
    }

    fun onNetworkLost() {
        markOfflineAndScheduleBackoff()
    }

    private fun startForegroundPolling() {
        if (foregroundPollingJob?.isActive == true) return

        foregroundPollingJob = viewModelScope.launch {
            while (isActive) {
                delay(30_000L)

                if (
                    _uiState.value is ScreenState.LoggedIn &&
                    hasNetworkProvider()
                ) {
                    syncPendingOperations()
                }
            }
        }
    }

    fun onBackgrounded() {
        foregroundPollingJob?.cancel()
        foregroundPollingJob = null
    }

    fun onForegrounded() {
        startForegroundPolling()
        viewModelScope.launch {
            if (_uiState.value !is ScreenState.LoggedIn) return@launch
            if (!hasNetworkProvider()) {
                markOfflineAndScheduleBackoff()
                return@launch
            }
            triggerCoalescedDeviceFetch()
            syncPendingOperations()
        }
    }

    private suspend fun syncPendingOperations() {
        if (_uiState.value !is ScreenState.LoggedIn || !hasNetworkProvider()) {
            return
        }

        runCatching {
            (appContext.applicationContext as SmartChantingApp)
                .syncEngine
                .syncNow()
        }
    }

    fun manualRetryOffline() {
        viewModelScope.launch {
            if (_uiState.value !is ScreenState.LoggedIn) return@launch
            currentBackoffSeconds = INITIAL_BACKOFF_SECONDS
            if (!hasNetworkProvider()) {
                markOfflineAndScheduleBackoff()
                return@launch
            }
            val refreshed = ensureFreshTokenForRecovery()
            if (refreshed) {
                triggerCoalescedDeviceFetch()
                syncPendingOperations()
            }
        }
    }

    fun logout() {
        val current = _uiState.value
        if (current !is ScreenState.LoggedIn) return
        if (!current.session.isOnline || !hasNetworkProvider() || current.isLoggingOut) return

        _uiState.value = current.copy(isLoggingOut = true, statusNotice = null)

        viewModelScope.launch {
            when (val outcome = authRepository.logout()) {
                is LogoutOutcome.LoggedOut -> {
                    stopBackoff()
                    TabConnectionService.stopService(appContext)
                    _uiState.value = ScreenState.Locked(LoginFormState())
                }
                is LogoutOutcome.DeviceDeleted -> {
                    stopBackoff()
                    TabConnectionService.stopService(appContext)
                    _uiState.value = ScreenState.Locked(
                        LoginFormState(errorMessage = "This device was removed.")
                    )
                }
                is LogoutOutcome.FailedStayLoggedIn -> {
                    // Failed logout leaves the socket connected and keeps session active.
                    val snap = authRepository.currentSnapshot(isOnline = current.session.isOnline)
                    if (snap != null) {
                        _uiState.value = ScreenState.LoggedIn(
                            session = snap,
                            statusNotice = outcome.message,
                            isLoggingOut = false
                        )
                    } else {
                        TabConnectionService.stopService(appContext)
                        _uiState.value = ScreenState.Locked(LoginFormState())
                    }
                }
            }
        }
    }

    private suspend fun performStartupRefreshAndDeviceFetch() {
        if (!hasNetworkProvider()) {
            markOfflineAndScheduleBackoff()
            return
        }

        when (val refresh = authRepository.refreshAccessToken(force = true)) {
            is RefreshOutcome.Refreshed -> {
                triggerCoalescedDeviceFetch()
                syncPendingOperations()
            }
            is RefreshOutcome.SessionDead -> {
                stopBackoff()
                TabConnectionService.stopService(appContext)
                _uiState.value = ScreenState.Locked(LoginFormState())
            }
            is RefreshOutcome.DeviceDeleted -> {
                stopBackoff()
                TabConnectionService.stopService(appContext)
                _uiState.value = ScreenState.Locked(
                    LoginFormState(errorMessage = "This device was removed.")
                )
            }
            is RefreshOutcome.TransientFailure -> {
                markOfflineAndScheduleBackoff()
            }
        }
    }

    private suspend fun ensureFreshTokenForRecovery(): Boolean {
        return when (val refresh = authRepository.refreshAccessToken(force = false)) {
            is RefreshOutcome.Refreshed -> true
            is RefreshOutcome.SessionDead -> {
                stopBackoff()
                TabConnectionService.stopService(appContext)
                _uiState.value = ScreenState.Locked(LoginFormState())
                false
            }
            is RefreshOutcome.DeviceDeleted -> {
                stopBackoff()
                TabConnectionService.stopService(appContext)
                _uiState.value = ScreenState.Locked(
                    LoginFormState(errorMessage = "This device was removed.")
                )
                false
            }
            is RefreshOutcome.TransientFailure -> {
                markOfflineAndScheduleBackoff()
                false
            }
        }
    }

    private suspend fun triggerCoalescedDeviceFetch() {
        deviceFetchMutex.withLock {
            val existing = activeDeviceFetchJob
            if (existing != null && existing.isActive) {
                existing.join()
                return
            }

            val job = viewModelScope.launch {
                runDeviceFetchInternal()
            }
            activeDeviceFetchJob = job
            job.join()
        }
    }

    private suspend fun runDeviceFetchInternal() {
        val current = _uiState.value as? ScreenState.LoggedIn ?: return
        val deviceId = current.session.deviceId

        if (!hasNetworkProvider()) {
            markOfflineAndScheduleBackoff()
            return
        }

        val result = authRepository.fetchLatestDeviceDetails(deviceId)
        result.fold(
            onSuccess = { details ->
                if (!isAllowedTabRole(details.role)) {
                    authRepository.clearLocalState()
                    stopBackoff()
                    TabConnectionService.stopService(appContext)
                    _uiState.value = ScreenState.Locked(LoginFormState())
                    return
                }
                val wasOffline = !current.session.isOnline
                stopBackoff()
                currentBackoffSeconds = INITIAL_BACKOFF_SECONDS
                val snap = authRepository.setOnlineStatus(true)
                if (snap != null) {
                    _uiState.value = ScreenState.LoggedIn(
                        session = snap.copy(isOnline = true),
                        statusNotice = if (wasOffline) null else current.statusNotice,
                        isLoggingOut = false
                    )
                }
            },
            onFailure = { err ->
                when (err) {
                    is ApiFailure.DeviceDeleted -> {
                        stopBackoff()
                        TabConnectionService.stopService(appContext)
                        _uiState.value = ScreenState.Locked(
                            LoginFormState(errorMessage = "This device was removed.")
                        )
                    }
                    is ApiFailure.TokenExpired, is ApiFailure.Unauthenticated, is ApiFailure.Forbidden -> {
                        authRepository.clearLocalState()
                        stopBackoff()
                        TabConnectionService.stopService(appContext)
                        _uiState.value = ScreenState.Locked(LoginFormState())
                    }
                    is ApiFailure.ServerUnavailable -> {
                        val snap = authRepository.currentSnapshot(isOnline = current.session.isOnline)
                        if (snap != null) {
                            _uiState.value = ScreenState.LoggedIn(
                                session = snap,
                                statusNotice = err.userMessage,
                                isLoggingOut = false
                            )
                        }
                    }
                    else -> {
                        markOfflineAndScheduleBackoff()
                    }
                }
            }
        )
    }

    private fun markOfflineAndScheduleBackoff() {
        val current = _uiState.value as? ScreenState.LoggedIn ?: return
        val snap = authRepository.setOnlineStatus(false) ?: return
        _uiState.value = ScreenState.LoggedIn(
            session = snap.copy(isOnline = false),
            statusNotice = current.statusNotice,
            isLoggingOut = false
        )

        if (hasNetworkProvider() && (backoffJob == null || backoffJob?.isActive == false)) {
            backoffJob = viewModelScope.launch {
                while (_uiState.value is ScreenState.LoggedIn) {
                    val stateNow = _uiState.value as ScreenState.LoggedIn
                    if (stateNow.session.isOnline || !hasNetworkProvider()) {
                        break
                    }
                    delay(currentBackoffSeconds * 1_000L)
                    if (_uiState.value !is ScreenState.LoggedIn) break
                    if (!hasNetworkProvider()) continue

                    val refreshed = ensureFreshTokenForRecovery()
                    if (refreshed) {
                        triggerCoalescedDeviceFetch()
                        syncPendingOperations()
                    }
                    if ((_uiState.value as? ScreenState.LoggedIn)?.session?.isOnline == true) {
                        break
                    }
                    currentBackoffSeconds = (currentBackoffSeconds * 2).coerceAtMost(MAX_BACKOFF_SECONDS)
                }
            }
        }
    }

    private fun stopBackoff() {
        backoffJob?.cancel()
        backoffJob = null
    }

    private fun startRateLimitCountdown(baseForm: LoginFormState, seconds: Int) {
        rateLimitJob?.cancel()
        _uiState.value = ScreenState.Locked(baseForm.copy(rateLimitSecondsRemaining = seconds))
        rateLimitJob = viewModelScope.launch {
            var remaining = seconds
            while (remaining > 0) {
                delay(1_000L)
                remaining -= 1
                updateLockedForm { form ->
                    form.copy(
                        rateLimitSecondsRemaining = remaining,
                        errorMessage = if (remaining > 0) {
                            "Too many attempts. Try again in ${remaining}s."
                        } else {
                            null
                        }
                    )
                }
            }
        }
    }

    private fun updateLockedForm(transform: (LoginFormState) -> LoginFormState) {
        _uiState.update { state ->
            when (state) {
                is ScreenState.Locked -> ScreenState.Locked(transform(state.form))
                else -> state
            }
        }
    }

    companion object {
        private const val INITIAL_BACKOFF_SECONDS = 5
        private const val MAX_BACKOFF_SECONDS = 60

        fun factory(context: Context): ViewModelProvider.Factory {
            val app = context.applicationContext as SmartChantingApp
            val repository = app.authRepository

            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return AppViewModel(
                        appContext = app,
                        authRepository = repository,
                        hasNetworkProvider = app::hasActiveNetwork
                    ) as T
                }
            }
        }
    }
}

class NetworkMonitor(
    context: Context,
    private val onAvailable: () -> Unit,
    private val onLost: () -> Unit
) {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            onAvailable()
        }

        override fun onLost(network: Network) {
            onLost()
        }
    }

    fun register() {
        connectivityManager?.registerDefaultNetworkCallback(callback)
    }

    fun unregister() {
        runCatching {
            connectivityManager?.unregisterNetworkCallback(callback)
        }
    }
}