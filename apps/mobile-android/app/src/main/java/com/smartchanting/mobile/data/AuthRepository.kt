
package com.smartchanting.mobile.data

import com.smartchanting.mobile.BuildConfig
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class AuthRepository(
    private val api: ApiClient,
    private val sessionStore: SessionStore
) {
    private val refreshMutex = Mutex()

    @Volatile
    private var accessToken: String? = null

    @Volatile
    private var expiresAtMillis: Long = 0L

    suspend fun login(
        identifier: String,
        password: String
    ): UserProfile {
        val response = api.post<LoginResponse>(
            "/auth/login",
            api.json.encodeToJsonElement(
                LoginRequest(
                    identifier = identifier.trim(),
                    password = password,
                    client = "mobile"
                )
            )
        )

        sessionStore.saveRefreshToken(response.refreshToken)
        setAccessToken(response.accessToken, response.expiresIn)

        return response.user
    }

    suspend fun register(
        request: RegisterRequest
    ): UserProfile {
        val response = api.post<RegisterResponse>(
            "/auth/register",
            api.json.encodeToJsonElement(request)
        )
        return response.user
    }

    suspend fun restoreSession(): UserProfile? {
        if (sessionStore.readRefreshToken() == null) return null

        val token = refreshAccessToken(force = true) ?: return null
        return api.get<UserProfile>("/me", token)
    }

    suspend fun getProfile(): UserProfile {
        val token = requireAccessToken()
        return api.get("/me", token)
    }

    suspend fun logout() {
        val refreshToken = sessionStore.readRefreshToken()

        try {
            if (refreshToken != null) {
                val token = requireAccessToken()

                api.post<LogoutResponse>(
                    "/auth/logout",
                    api.json.encodeToJsonElement(
                        LogoutRequest(refreshToken)
                    ),
                    token
                )
            }
        } finally {
            clearSession()
        }
    }

    suspend fun requireAccessToken(): String {
        return refreshAccessToken(force = false)
            ?: throw ApiException(401, "Your session has expired. Sign in again.")
    }

    private suspend fun refreshAccessToken(
        force: Boolean
    ): String? = refreshMutex.withLock {
        val existing = accessToken

        if (
            !force &&
            existing != null &&
            System.currentTimeMillis() < expiresAtMillis - 60_000L
        ) {
            return@withLock existing
        }

        val refreshToken = sessionStore.readRefreshToken()
            ?: return@withLock null

        try {
            val response = api.post<RefreshResponse>(
                "/auth/refresh",
                api.json.encodeToJsonElement(
                    RefreshRequest(refreshToken)
                )
            )

            // Persist the rotated refresh token before exposing the new access token.
            sessionStore.saveRefreshToken(response.refreshToken)
            setAccessToken(response.accessToken, response.expiresIn)

            response.accessToken
        } catch (error: Exception) {
            if (error is ApiException &&
                error.status in listOf(401, 410)
            ) {
                clearSession()
            }
            throw error
        }
    }

    private fun setAccessToken(
        token: String,
        expiresInSeconds: Long
    ) {
        accessToken = token
        expiresAtMillis =
            System.currentTimeMillis() + expiresInSeconds * 1000L
    }

    private fun clearSession() {
        accessToken = null
        expiresAtMillis = 0L
        sessionStore.clear()
    }


    suspend fun updateProfile(
        firstName: String,
        lastName: String,
        email: String
    ): UserProfile {
        val token = requireAccessToken()
        return api.patch(
            "/me",
            api.json.encodeToJsonElement(
                UpdateProfileRequest(
                    firstName = firstName.trim(),
                    lastName = lastName.trim(),
                    email = email.trim().lowercase()
                )
            ),
            token
        )
    }

    suspend fun changePassword(
        currentPassword: String,
        newPassword: String
    ) {
        val token = requireAccessToken()
        api.put<SimpleSuccessResponse>(
            "/me/password",
            api.json.encodeToJsonElement(
                ChangePasswordRequest(currentPassword, newPassword)
            ),
            token
        )
    }

    suspend fun loadSessions(): List<SessionItem> {
        val token = requireAccessToken()
        return api.get<SessionsResponse>("/me/sessions", token).sessions
    }

    suspend fun revokeSession(sessionId: String) {
        val token = requireAccessToken()
        api.delete<SimpleSuccessResponse>(
            "/me/sessions/${sessionId}",
            token = token
        )
    }

    suspend fun loadDevices(): List<LinkedDevice> {
        val token = requireAccessToken()
        return api.get<LinkedDevicesResponse>("/me/devices", token).devices
    }

    suspend fun loadDevice(deviceId: String): DeviceDetail {
        val token = requireAccessToken()
        return api.get("/devices/$deviceId", token)
    }

    suspend fun renameDevice(
        deviceId: String,
        name: String
    ) {
        val token = requireAccessToken()
        api.patch<RenameDeviceResponse>(
            "/devices/$deviceId",
            api.json.encodeToJsonElement(RenameDeviceRequest(name)),
            token
        )
    }

    suspend fun deleteAccount(password: String) {
        val token = requireAccessToken()
        api.delete<SimpleSuccessResponse>(
            "/me",
            api.json.encodeToJsonElement(DeleteAccountRequest(password)),
            token
        )
        clearSession()
    }

    suspend fun deleteDevice(deviceId: String, password: String) {
        val token = requireAccessToken()
        api.delete<kotlinx.serialization.json.JsonObject>(
            "/devices/$deviceId",
            api.json.encodeToJsonElement(DeleteDeviceRequest(password)),
            token
        )
    }


    companion object {
        fun create(sessionStore: SessionStore): AuthRepository {
            return AuthRepository(
                api = ApiClient(BuildConfig.API_BASE_URL),
                sessionStore = sessionStore
            )
        }
    }
}
