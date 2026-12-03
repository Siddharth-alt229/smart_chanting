package com.smartchanting.tab.data

import com.smartchanting.tab.crypto.DeviceKeyManager
import com.smartchanting.tab.crypto.EncryptedPayload
import com.smartchanting.tab.crypto.KeystoreFaultException
import com.smartchanting.tab.crypto.RefreshTokenCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ActiveSession(
    val user: UserProfile,
    val deviceId: String,
    val deviceName: String,
    val role: String,
    val membershipVersion: Int,
    val isOnline: Boolean
)

sealed interface SessionState {
    data object Locked : SessionState
    data class Active(val session: ActiveSession) : SessionState
}

sealed class RefreshOutcome {
    data class Refreshed(val accessToken: String) : RefreshOutcome()
    data object SessionDead : RefreshOutcome()
    data object DeviceDeleted : RefreshOutcome()
    data class TransientFailure(val error: ApiFailure) : RefreshOutcome()
}

sealed class LogoutOutcome {
    data object LoggedOut : LogoutOutcome()
    data object DeviceDeleted : LogoutOutcome()
    data class FailedStayLoggedIn(val message: String, val isTransient: Boolean) : LogoutOutcome()
}

interface DeviceSigner {
    fun ensureAndGetPublicKeyBase64(): String
    fun signNonce(nonce: String): String
}

class KeystoreDeviceSigner(
    private val keyManager: DeviceKeyManager = DeviceKeyManager()
) : DeviceSigner {
    override fun ensureAndGetPublicKeyBase64(): String {
        return keyManager.ensureKeyPair().publicKeyBase64
    }

    override fun signNonce(nonce: String): String {
        return keyManager.signNonce(nonce)
    }
}

class AuthRepository(
    private val apiClient: ApiClient = ApiClient(),
    private val deviceSigner: DeviceSigner,
    private val sessionStore: SessionStorage,
    private val tokenCipher: RefreshTokenCipher,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) {
    private val refreshMutex = Mutex()

    private val _sessionState = MutableStateFlow<SessionState>(SessionState.Locked)
    val sessionState: StateFlow<SessionState> = _sessionState.asStateFlow()

    @Volatile
    private var inMemoryAccessToken: String? = null

    @Volatile
    private var accessTokenExpiresAtMillis: Long = 0L

    @Volatile
    private var cachedUser: UserProfile? = null

    @Volatile
    private var cachedDeviceId: String? = null

    @Volatile
    private var cachedDeviceName: String? = null

    @Volatile
    private var cachedRole: String? = null

    @Volatile
    private var cachedMembershipVersion: Int = 1

    fun restoreCachedSession(): ActiveSession? {
        val record = sessionStore.readSession() ?: return null
        cachedUser = record.user
        cachedDeviceId = record.deviceId
        cachedDeviceName = record.deviceName
        cachedRole = record.role
        cachedMembershipVersion = record.membershipVersion
        val restored = ActiveSession(
            user = record.user,
            deviceId = record.deviceId,
            deviceName = record.deviceName,
            role = record.role,
            membershipVersion = record.membershipVersion,
            isOnline = false
        )
        _sessionState.value = SessionState.Active(restored)
        return restored
    }

    fun hasStoredRefreshToken(): Boolean {
        return sessionStore.readEncryptedRefreshToken() != null
    }

    fun setOnlineStatus(isOnline: Boolean): ActiveSession? {
        val snap = currentSnapshot(isOnline = isOnline) ?: return null
        _sessionState.value = SessionState.Active(snap)
        return snap
    }

    fun currentSnapshot(isOnline: Boolean): ActiveSession? {
        val user = cachedUser ?: return null
        val devId = cachedDeviceId ?: return null
        val devName = cachedDeviceName ?: return null
        val role = cachedRole ?: return null
        return ActiveSession(
            user = user,
            deviceId = devId,
            deviceName = devName,
            role = role,
            membershipVersion = cachedMembershipVersion,
            isOnline = isOnline
        )
    }

    fun ensureDeviceKeyReady(): Result<Unit> {
        return try {
            deviceSigner.ensureAndGetPublicKeyBase64()
            Result.success(Unit)
        } catch (k: KeystoreFaultException) {
            Result.failure(k)
        } catch (t: Throwable) {
            Result.failure(
                KeystoreFaultException("Keystore error: ${t.message ?: t::class.java.simpleName}", t)
            )
        }
    }

    suspend fun login(
        rawUsername: String,
        rawPassword: String,
        rawDeviceName: String
    ): Result<ActiveSession> {
        val normalizedUsername = normalizeUsername(rawUsername)
        if (normalizedUsername.isEmpty()) {
            return Result.failure(ApiFailure.ValidationFailed("Username is required"))
        }
        if (rawPassword.isEmpty()) {
            return Result.failure(ApiFailure.ValidationFailed("Password is required"))
        }

        val normalizedDeviceName = normalizeDeviceName(rawDeviceName)

        val publicKey = try {
            deviceSigner.ensureAndGetPublicKeyBase64()
        } catch (k: KeystoreFaultException) {
            return Result.failure(k)
        } catch (t: Throwable) {
            return Result.failure(
                KeystoreFaultException("Keystore error: ${t.message ?: t::class.java.simpleName}", t)
            )
        }

        val loginResponse = try {
            attemptLoginOnce(
                username = normalizedUsername,
                password = rawPassword,
                publicKey = publicKey,
                deviceName = normalizedDeviceName
            )
        } catch (_: ApiFailure.BadSignature) {
            try {
                attemptLoginOnce(
                    username = normalizedUsername,
                    password = rawPassword,
                    publicKey = publicKey,
                    deviceName = normalizedDeviceName
                )
            } catch (retryError: Throwable) {
                return Result.failure(retryError)
            }
        } catch (t: Throwable) {
            return Result.failure(t)
        }

        if (!isAllowedTabRole(loginResponse.device.role)) {
            clearLocalState()
            return Result.failure(ApiFailure.Forbidden("Only admins of this tablet can log in"))
        }

        return try {
            setInMemoryAccessToken(loginResponse.accessToken, loginResponse.expiresIn)
            val profile = callAuthenticated { token -> apiClient.getMe(token) }.getOrThrow()
            val deviceDetails = callAuthenticated { token ->
                apiClient.getDevice(loginResponse.device.id, token)
            }.getOrThrow()

            if (!isAllowedTabRole(deviceDetails.role)) {
                clearLocalState()
                return Result.failure(ApiFailure.Forbidden("Only admins of this tablet can log in"))
            }

            val resolvedDevice = DeviceSummary(
                id = deviceDetails.id ?: loginResponse.device.id,
                deviceName = deviceDetails.deviceName,
                role = deviceDetails.role,
                membershipVersion = deviceDetails.membershipVersion
            )

            sessionStore.writeSession(
                refreshToken = loginResponse.refreshToken,
                user = profile,
                device = resolvedDevice
            )

            cachedUser = profile
            cachedDeviceId = resolvedDevice.id
            cachedDeviceName = resolvedDevice.deviceName
            cachedRole = resolvedDevice.role
            cachedMembershipVersion = resolvedDevice.membershipVersion

            val active = ActiveSession(
                user = profile,
                deviceId = resolvedDevice.id,
                deviceName = resolvedDevice.deviceName,
                role = resolvedDevice.role,
                membershipVersion = resolvedDevice.membershipVersion,
                isOnline = true
            )
            _sessionState.value = SessionState.Active(active)
            Result.success(active)
        } catch (t: Throwable) {
            if (t is ApiFailure.DeviceDeleted) {
                clearLocalState()
            } else {
                inMemoryAccessToken = null
            }
            Result.failure(t)
        }
    }

    /**
     * Single-flight refresh guarded by Mutex.
     * Stores rotated refresh_token before exposing or using the new access_token.
     */
    suspend fun refreshAccessToken(force: Boolean = false): RefreshOutcome {
        return refreshMutex.withLock {
            val existingToken = inMemoryAccessToken
            val now = clockMillis()
            if (!force && existingToken != null && now < (accessTokenExpiresAtMillis - EXPIRY_SKEW_MS)) {
                return@withLock RefreshOutcome.Refreshed(existingToken)
            }

            val encrypted: EncryptedPayload? = sessionStore.readEncryptedRefreshToken()
            if (encrypted == null) {
                clearLocalState()
                return@withLock RefreshOutcome.SessionDead
            }

            val plainRefreshToken = try {
                tokenCipher.decrypt(encrypted)
            } catch (t: Throwable) {
                clearLocalState()
                return@withLock RefreshOutcome.SessionDead
            }

            try {
                val resp = apiClient.refreshToken(plainRefreshToken)
                sessionStore.updateRotatedRefreshToken(resp.refreshToken)
                setInMemoryAccessToken(resp.accessToken, resp.expiresIn)
                RefreshOutcome.Refreshed(resp.accessToken)
            } catch (f: ApiFailure) {
                when (f) {
                    is ApiFailure.DeviceDeleted -> {
                        clearLocalState()
                        RefreshOutcome.DeviceDeleted
                    }
                    is ApiFailure.TokenExpired, is ApiFailure.Unauthenticated -> {
                        clearLocalState()
                        RefreshOutcome.SessionDead
                    }
                    is ApiFailure.NetworkFailure, is ApiFailure.ServerUnavailable -> {
                        RefreshOutcome.TransientFailure(f)
                    }
                    else -> RefreshOutcome.TransientFailure(f)
                }
            }
        }
    }

    suspend fun fetchLatestDeviceDetails(deviceId: String): Result<DeviceDetails> {
        val result = callAuthenticated { token ->
            apiClient.getDevice(deviceId = deviceId, accessToken = token)
        }
        result.onSuccess { details ->
            if (!isAllowedTabRole(details.role)) {
                clearLocalState()
                return Result.failure(ApiFailure.Forbidden("Only admins of this tablet can log in"))
            }
            cachedDeviceId = details.id ?: deviceId
            cachedDeviceName = details.deviceName
            cachedRole = details.role
            cachedMembershipVersion = details.membershipVersion
            sessionStore.updateDeviceAndUser(
                deviceId = cachedDeviceId,
                deviceName = details.deviceName,
                role = details.role,
                membershipVersion = details.membershipVersion
            )
            currentSnapshot(isOnline = true)?.let { updated ->
                _sessionState.value = SessionState.Active(updated)
            }
        }.onFailure { err ->
            if (err is ApiFailure.DeviceDeleted) {
                clearLocalState()
            }
        }
        return result
    }

    suspend fun logout(): LogoutOutcome {
        val now = clockMillis()
        val isExpired = inMemoryAccessToken == null || now >= (accessTokenExpiresAtMillis - EXPIRY_SKEW_MS)

        if (isExpired) {
            when (val refreshRes = refreshAccessToken(force = true)) {
                is RefreshOutcome.DeviceDeleted -> {
                    clearLocalState()
                    return LogoutOutcome.DeviceDeleted
                }
                is RefreshOutcome.SessionDead -> {
                    clearLocalState()
                    return LogoutOutcome.LoggedOut
                }
                is RefreshOutcome.TransientFailure -> {
                    return LogoutOutcome.FailedStayLoggedIn(
                        message = refreshRes.error.userMessage,
                        isTransient = true
                    )
                }
                is RefreshOutcome.Refreshed -> Unit
            }
        }

        val token = inMemoryAccessToken
        if (token == null) {
            clearLocalState()
            return LogoutOutcome.LoggedOut
        }

        val callResult = callAuthenticated { activeToken ->
            apiClient.logout(activeToken)
        }

        return callResult.fold(
            onSuccess = {
                clearLocalState()
                LogoutOutcome.LoggedOut
            },
            onFailure = { err ->
                when (err) {
                    is ApiFailure.DeviceDeleted -> {
                        clearLocalState()
                        LogoutOutcome.DeviceDeleted
                    }
                    is ApiFailure.TokenExpired, is ApiFailure.Unauthenticated -> {
                        clearLocalState()
                        LogoutOutcome.LoggedOut
                    }
                    is ApiFailure.NetworkFailure, is ApiFailure.ServerUnavailable -> {
                        LogoutOutcome.FailedStayLoggedIn(
                            message = err.userMessage,
                            isTransient = true
                        )
                    }
                    else -> {
                        LogoutOutcome.FailedStayLoggedIn(
                            message = err.message ?: "Logout failed",
                            isTransient = false
                        )
                    }
                }
            }
        )
    }

    fun clearLocalState() {
        inMemoryAccessToken = null
        accessTokenExpiresAtMillis = 0L
        cachedUser = null
        cachedDeviceId = null
        cachedDeviceName = null
        cachedRole = null
        cachedMembershipVersion = 1
        sessionStore.clearSessionAndDeviceCache()
        _sessionState.value = SessionState.Locked
    }

    private suspend fun <T> callAuthenticated(block: suspend (String) -> T): Result<T> {
        val token = inMemoryAccessToken ?: run {
            when (val refreshRes = refreshAccessToken(force = true)) {
                is RefreshOutcome.Refreshed -> refreshRes.accessToken
                is RefreshOutcome.DeviceDeleted -> return Result.failure(ApiFailure.DeviceDeleted())
                is RefreshOutcome.SessionDead -> return Result.failure(ApiFailure.TokenExpired())
                is RefreshOutcome.TransientFailure -> return Result.failure(refreshRes.error)
            }
        }

        return try {
            Result.success(block(token))
        } catch (f: ApiFailure.TokenExpired) {
            when (val refreshRes = refreshAccessToken(force = true)) {
                is RefreshOutcome.Refreshed -> {
                    try {
                        Result.success(block(refreshRes.accessToken))
                    } catch (retryErr: Throwable) {
                        if (retryErr is ApiFailure.DeviceDeleted) {
                            clearLocalState()
                        }
                        Result.failure(retryErr)
                    }
                }
                is RefreshOutcome.DeviceDeleted -> {
                    clearLocalState()
                    Result.failure(ApiFailure.DeviceDeleted())
                }
                is RefreshOutcome.SessionDead -> {
                    clearLocalState()
                    Result.failure(ApiFailure.TokenExpired())
                }
                is RefreshOutcome.TransientFailure -> Result.failure(refreshRes.error)
            }
        } catch (t: Throwable) {
            if (t is ApiFailure.DeviceDeleted) {
                clearLocalState()
            }
            Result.failure(t)
        }
    }

    private fun setInMemoryAccessToken(token: String, expiresInSeconds: Long) {
        inMemoryAccessToken = token
        val safeSeconds = expiresInSeconds.coerceAtLeast(1L)
        accessTokenExpiresAtMillis = clockMillis() + (safeSeconds * 1_000L)
    }

    private suspend fun attemptLoginOnce(
        username: String,
        password: String,
        publicKey: String,
        deviceName: String
    ): TabLoginResponse {
        val challenge = apiClient.requestChallenge(publicKey)
        val signature = deviceSigner.signNonce(challenge.nonce)
        return apiClient.loginTab(
            TabLoginRequest(
                username = username,
                password = password,
                publicKey = publicKey,
                nonce = challenge.nonce,
                signature = signature,
                deviceName = deviceName
            )
        )
    }

    companion object {
        const val DEFAULT_DEVICE_NAME = "Samsung Tab SM-T580"
        const val MAX_DEVICE_NAME_LENGTH = 80
        private const val EXPIRY_SKEW_MS = 5_000L

        fun normalizeUsername(input: String): String {
            return input.trim().lowercase()
        }

        fun normalizeDeviceName(input: String): String {
            val trimmed = input.trim().take(MAX_DEVICE_NAME_LENGTH)
            return trimmed.ifEmpty { DEFAULT_DEVICE_NAME }
        }
    }
}