package com.smartchanting.mobile.data

import com.smartchanting.mobile.BuildConfig
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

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

    // ---------- Cloud media library ----------

    suspend fun loadTracks(deviceId: String): List<MediaTrack> {
        val token = requireAccessToken()
        return api.get<TracksResponse>("/devices/$deviceId/tracks", token).tracks
    }

    suspend fun loadAlbums(deviceId: String): List<MediaAlbum> {
        val token = requireAccessToken()
        return api.get<AlbumsResponse>("/devices/$deviceId/albums", token).albums
    }

    suspend fun renameTrack(deviceId: String, trackId: String, title: String) {
        val token = requireAccessToken()
        api.patch<JsonObject>(
            "/devices/$deviceId/tracks/$trackId",
            buildJsonObject { put("title", title.trim()) },
            token
        )
    }

    suspend fun deleteTrack(deviceId: String, trackId: String) {
        val token = requireAccessToken()
        api.delete<JsonObject>(
            "/devices/$deviceId/tracks/$trackId",
            token = token
        )
    }

    suspend fun createAlbum(
        deviceId: String,
        name: String,
        description: String,
        mediaType: String,
        trackIds: List<String>
    ): AlbumMutationResponse {
        val token = requireAccessToken()
        return api.post(
            "/devices/$deviceId/albums",
            api.json.encodeToJsonElement(
                CreateAlbumRequest(name, description, mediaType, trackIds)
            ),
            token
        )
    }

    suspend fun updateAlbum(
        deviceId: String,
        albumId: String,
        name: String? = null,
        description: String? = null,
        trackIds: List<String>? = null
    ) {
        val body = buildJsonObject {
            name?.let { put("name", it.trim()) }
            description?.let { put("description", it) }
            trackIds?.let {
                put("track_ids", JsonArray(it.map(::JsonPrimitive)))
            }
        }

        require(body.isNotEmpty()) { "No album changes were supplied." }

        val token = requireAccessToken()
        api.patch<JsonObject>(
            "/devices/$deviceId/albums/$albumId",
            body,
            token
        )
    }

    suspend fun deleteAlbum(deviceId: String, albumId: String) {
        val token = requireAccessToken()
        api.delete<JsonObject>(
            "/devices/$deviceId/albums/$albumId",
            token = token
        )
    }

// ---------- Invitations and members ----------

    suspend fun loadIncomingInvites(): List<IncomingInvite> {
        val token = requireAccessToken()
        return api.get<IncomingInvitesResponse>("/me/invites", token).invites
    }

    suspend fun acceptInvite(inviteId: String) {
        val token = requireAccessToken()
        api.post<JsonObject>(
            "/me/invites/$inviteId/accept",
            buildJsonObject {},
            token
        )
    }

    suspend fun declineInvite(inviteId: String) {
        val token = requireAccessToken()
        api.post<JsonObject>(
            "/me/invites/$inviteId/decline",
            buildJsonObject {},
            token
        )
    }

    suspend fun loadDeviceMembers(deviceId: String): DeviceMembersResponse {
        val token = requireAccessToken()
        return api.get("/devices/$deviceId/members", token)
    }

    suspend fun loadDeviceInvites(deviceId: String): List<DeviceInvite> {
        val token = requireAccessToken()
        return api.get<DeviceInvitesResponse>(
            "/devices/$deviceId/invites",
            token
        ).invites
    }

    suspend fun createInvite(
        deviceId: String,
        identifier: String,
        role: String
    ): CreateInviteResponse {
        val token = requireAccessToken()
        return api.post(
            "/devices/$deviceId/invites",
            api.json.encodeToJsonElement(CreateInviteRequest(identifier, role)),
            token
        )
    }

    suspend fun cancelInvite(deviceId: String, inviteId: String) {
        val token = requireAccessToken()
        api.delete<JsonObject>(
            "/devices/$deviceId/invites/$inviteId",
            token = token
        )
    }

    suspend fun changeMemberRole(
        deviceId: String,
        userId: String,
        role: String
    ) {
        val token = requireAccessToken()
        api.patch<JsonObject>(
            "/devices/$deviceId/members/$userId",
            buildJsonObject { put("role", role) },
            token
        )
    }

    suspend fun removeMember(deviceId: String, userId: String) {
        val token = requireAccessToken()
        api.delete<JsonObject>(
            "/devices/$deviceId/members/$userId",
            token = token
        )
    }

// ---------- Remote playback ----------

    suspend fun loadPlaybackStatus(deviceId: String): PlaybackSnapshot {
        val token = requireAccessToken()
        return api.get("/devices/$deviceId/status", token)
    }

    suspend fun sendPlaybackCommand(
        deviceId: String,
        type: String,
        args: JsonObject = buildJsonObject {}
    ): JsonObject {
        val token = requireAccessToken()
        val request = PlaybackCommandRequest(
            commandId = java.util.UUID.randomUUID().toString(),
            type = type,
            args = args
        )

        return api.post(
            "/devices/$deviceId/commands",
            api.json.encodeToJsonElement(request),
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
