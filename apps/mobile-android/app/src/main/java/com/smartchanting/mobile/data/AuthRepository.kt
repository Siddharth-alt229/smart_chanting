package com.smartchanting.mobile.data

import com.smartchanting.mobile.BuildConfig
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.media.MediaMetadataRetriever
import java.io.InputStream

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


    suspend fun uploadNewTrack(
        context: Context,
        deviceId: String,
        uri: Uri,
        title: String
    ) {
        require(title.isNotBlank()) { "Track title cannot be empty." }

        val resolver = context.contentResolver
        val mimeType = resolver.getType(uri).orEmpty().lowercase()

        val metadata = resolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null
        )?.use { cursor ->
            require(cursor.moveToFirst()) {
                "Unable to read the selected file."
            }

            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)

            val name = if (nameIndex >= 0) {
                cursor.getString(nameIndex).orEmpty()
            } else {
                "media"
            }

            val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                cursor.getLong(sizeIndex)
            } else {
                -1L
            }

            name to size
        } ?: error("Unable to access the selected file.")

        val displayName = metadata.first
        val fileSize = metadata.second

        require(fileSize in 1..(2L * 1024 * 1024 * 1024)) {
            "The media file must be between 1 byte and 2 GiB."
        }

        val extension = displayName.substringAfterLast('.', "").lowercase()
        val mediaType: String
        val format: String

        when {
            extension == "mp3" || mimeType == "audio/mpeg" -> {
                mediaType = "audio"
                format = "mp3"
            }
            extension == "wav" || mimeType in setOf("audio/wav", "audio/x-wav", "audio/wave") -> {
                mediaType = "audio"
                format = "wav"
            }
            extension == "mp4" || mimeType == "video/mp4" -> {
                mediaType = "video"
                format = "mp4"
            }
            else -> error("Only MP3, WAV, and MP4 files are supported.")
        }

        val mediaName = if (mediaType == "video") "video.mp4" else "audio.$format"
        val partSize = 9 * 1024 * 1024
        val partCount = ((fileSize + partSize - 1) / partSize).toInt()

        require(partCount in 1..300) {
            "This file requires too many upload chunks."
        }

        val durationMs = runCatching {
            MediaMetadataRetriever().let { retriever ->
                try {
                    retriever.setDataSource(context, uri)
                    retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_DURATION
                    )?.toLongOrNull() ?: 0L
                } finally {
                    retriever.release()
                }
            }
        }.getOrDefault(0L).coerceAtLeast(0L)

        // First pass: calculate the full-file hash and each chunk hash.
        val wholeDigest = MessageDigest.getInstance("SHA-256")
        val chunkHashes = mutableListOf<String>()

        resolver.openInputStream(uri)?.use { input ->
            var remaining = fileSize

            while (remaining > 0) {
                val count = minOf(partSize.toLong(), remaining).toInt()
                val bytes = readExactly(input, count)

                wholeDigest.update(bytes)

                val chunkHash = MessageDigest.getInstance("SHA-256")
                    .digest(bytes)
                    .toHexString()

                chunkHashes += chunkHash
                remaining -= count
            }
        } ?: error("Unable to open the selected media file.")

        val wholeHash = wholeDigest.digest().toHexString()

        val token = requireAccessToken()
        var transferId: String? = null
        var trackId: String? = null
        var completionAttempted = false

        try {
            val created = api.post<CreateTransferResponse>(
                "/devices/$deviceId/transfers",
                buildJsonObject {
                    put("track", buildJsonObject {
                        put("title", title.trim())
                        put("voice_aliases", buildJsonArray {})
                        put("media_type", mediaType)
                        put("format", format)
                        put("duration_ms", durationMs)
                        put("size_bytes", fileSize)
                        put("sha256", wholeHash)
                        put("lyrics", buildJsonArray {})
                    })

                    put("files", buildJsonArray {
                        add(buildJsonObject {
                            put("name", mediaName)
                            put("size_bytes", fileSize)
                            put("sha256", wholeHash)
                            put("part_count", partCount)
                        })
                    })
                },
                token
            )

            trackId = created.trackId
            transferId = created.transferId

            val descriptors = chunkHashes.mapIndexed { index, hash ->
                TransferPartDescriptor(
                    fileName = mediaName,
                    n = index,
                    sizeBytes = minOf(
                        partSize.toLong(),
                        fileSize - index.toLong() * partSize
                    ),
                    sha256 = hash
                )
            }

            val signatures = api.post<TransferPartsResponse>(
                "/devices/$deviceId/transfers/$transferId/parts",
                api.json.encodeToJsonElement(
                    TransferPartsRequest(descriptors)
                ),
                token
            ).uploads

            require(signatures.size == partCount) {
                "The server returned an incomplete set of upload signatures."
            }

            // Second pass: upload one bounded chunk at a time.
            resolver.openInputStream(uri)?.use { input ->
                for (index in 0 until partCount) {
                    val count = minOf(
                        partSize.toLong(),
                        fileSize - index.toLong() * partSize
                    ).toInt()

                    val bytes = readExactly(input, count)

                    val signature = signatures.firstOrNull {
                        it.fileName == mediaName && it.n == index
                    } ?: error("Missing upload signature for chunk $index.")

                    require(signature.resourceType == "raw")
                    require(signature.cloudName.matches(Regex("[A-Za-z0-9_-]+")))

                    val body = MultipartBody.Builder()
                        .setType(MultipartBody.FORM)
                        .addFormDataPart(
                            "file",
                            mediaName,
                            bytes.toRequestBody(
                                "application/octet-stream".toMediaType()
                            )
                        )
                        .addFormDataPart("api_key", signature.apiKey)
                        .addFormDataPart("timestamp", signature.timestamp.toString())
                        .addFormDataPart("signature", signature.signature)
                        .addFormDataPart("public_id", signature.publicId)
                        .addFormDataPart("type", signature.type)
                        .build()

                    val request = Request.Builder()
                        .url(
                            "https://api.cloudinary.com/v1_1/" +
                                    "${signature.cloudName}/raw/upload"
                        )
                        .post(body)
                        .build()

                    withContext(Dispatchers.IO) {
                        api.client.newCall(request).execute().use { response ->
                            if (!response.isSuccessful) {
                                throw IllegalStateException(
                                    "Upload failed for chunk ${index + 1} (${response.code})."
                                )
                            }
                        }
                    }
                }
            } ?: error("Unable to reopen the selected media file.")

            completionAttempted = true

            api.post<JsonObject>(
                "/devices/$deviceId/transfers/$transferId/complete",
                buildJsonObject {},
                token
            )
        } catch (error: Exception) {
            if (!completionAttempted) {
                transferId?.let { id ->
                    runCatching {
                        api.delete<JsonObject>(
                            "/devices/$deviceId/transfers/$id",
                            token = token
                        )
                    }
                }

                trackId?.let { id ->
                    runCatching {
                        api.delete<JsonObject>(
                            "/devices/$deviceId/tracks/$id",
                            token = token
                        )
                    }
                }
            }

            throw error
        }
    }

    private fun readExactly(input: InputStream, size: Int): ByteArray {
        val bytes = ByteArray(size)
        var offset = 0

        while (offset < size) {
            val count = input.read(bytes, offset, size - offset)
            if (count < 0) {
                error("The selected file ended unexpectedly during upload.")
            }
            offset += count
        }

        return bytes
    }

    private fun ByteArray.toHexString(): String =
        joinToString("") { "%02x".format(it) }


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


    suspend fun updateTrackLyrics(
        deviceId: String,
        trackId: String,
        entries: List<LyricsDraft>
    ) {
        require(entries.size <= 3) {
            "A track can have at most three lyrics files."
        }

        require(entries.map { it.lang.lowercase() }.distinct().size == entries.size) {
            "Each lyrics file must use a different language."
        }

        require(entries.map { it.filename.lowercase() }.distinct().size == entries.size) {
            "Lyrics filenames must be unique."
        }

        val languagePattern = Regex("^[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8})*$")
        val filenamePattern = Regex("^[A-Za-z0-9][A-Za-z0-9 _.-]*\\.(txt|md)$", RegexOption.IGNORE_CASE)

        entries.forEach {
            require(languagePattern.matches(it.lang)) {
                "Invalid language code: ${it.lang}"
            }
            require(filenamePattern.matches(it.filename) && !it.filename.contains("..")) {
                "Invalid lyrics filename: ${it.filename}"
            }
        }

        val token = requireAccessToken()
        val existingTrack = loadTracks(deviceId).firstOrNull { it.id == trackId }
            ?: error("Track not found.")

        require(existingTrack.mediaType == "audio") {
            "Lyrics can only be added to audio tracks."
        }

        val prepared = entries.map { entry ->
            val hash = entry.content?.let { bytes ->
                MessageDigest.getInstance("SHA-256")
                    .digest(bytes)
                    .joinToString("") { "%02x".format(it) }
            } ?: entry.sha256

            if (entry.content != null) {
                require(entry.content.isNotEmpty()) { "Lyrics files cannot be empty." }
                require(entry.content.size <= 9 * 1024 * 1024) {
                    "Each lyrics file must be at most 9 MiB."
                }
            }

            entry.copy(sha256 = hash)
        }

        // Reuse existing cloud assets whenever their content hash is unchanged.
        val uploads = prepared.filter { entry ->
            entry.content != null &&
                    existingTrack.lyrics.none {
                        it.sha256.equals(entry.sha256, ignoreCase = true)
                    }
        }

        var transferId: String? = null

        try {
            if (uploads.isNotEmpty()) {
                val created = api.post<CreateTransferResponse>(
                    "/devices/$deviceId/tracks/$trackId/lyrics-transfers",
                    buildJsonObject {
                        put("files", buildJsonArray {
                            uploads.forEach { entry ->
                                add(buildJsonObject {
                                    put("lang", entry.lang)
                                    put("filename", entry.filename)
                                    put("size_bytes", entry.content!!.size)
                                    put("sha256", entry.sha256)
                                })
                            }
                        })
                    },
                    token
                )

                transferId = created.transferId

                val parts = uploads.map { entry ->
                    TransferPartDescriptor(
                        fileName = entry.filename,
                        n = 0,
                        sizeBytes = entry.content!!.size.toLong(),
                        sha256 = entry.sha256
                    )
                }

                val signatures = api.post<TransferPartsResponse>(
                    "/devices/$deviceId/transfers/$transferId/parts",
                    api.json.encodeToJsonElement(TransferPartsRequest(parts)),
                    token
                ).uploads

                require(signatures.size == uploads.size) {
                    "The server returned an incomplete set of upload signatures."
                }

                for (entry in uploads) {
                    val signature = signatures.firstOrNull {
                        it.fileName == entry.filename && it.n == 0
                    } ?: error("Missing upload signature for ${entry.filename}.")

                    require(signature.resourceType == "raw")
                    require(signature.cloudName.matches(Regex("[A-Za-z0-9_-]+")))

                    val body = MultipartBody.Builder()
                        .setType(MultipartBody.FORM)
                        .addFormDataPart(
                            "file",
                            entry.filename,
                            entry.content!!.toRequestBody(
                                "application/octet-stream".toMediaType()
                            )
                        )
                        .addFormDataPart("api_key", signature.apiKey)
                        .addFormDataPart("timestamp", signature.timestamp.toString())
                        .addFormDataPart("signature", signature.signature)
                        .addFormDataPart("public_id", signature.publicId)
                        .addFormDataPart("type", signature.type)
                        .build()

                    val request = Request.Builder()
                        .url(
                            "https://api.cloudinary.com/v1_1/" +
                                    "${signature.cloudName}/raw/upload"
                        )
                        .post(body)
                        .build()

                    withContext(Dispatchers.IO) {
                        api.client.newCall(request).execute().use { response ->
                            if (!response.isSuccessful) {
                                throw IllegalStateException(
                                    "Lyrics upload failed for ${entry.filename} (${response.code})."
                                )
                            }
                        }
                    }
                }

                api.post<JsonObject>(
                    "/devices/$deviceId/transfers/$transferId/complete",
                    buildJsonObject {},
                    token
                )
            }

            val updateBody = buildJsonObject {
                put("lyrics", buildJsonArray {
                    prepared.forEach { entry ->
                        add(buildJsonObject {
                            put("lang", entry.lang.lowercase())
                            put("filename", entry.filename)
                            put("sha256", entry.sha256)
                        })
                    }
                })

                transferId?.let { put("transfer_id", it) }
            }

            api.patch<JsonObject>(
                "/devices/$deviceId/tracks/$trackId",
                updateBody,
                token
            )
        } catch (error: Exception) {
            // An unapplied transfer is safe to cancel.
            transferId?.let { id ->
                runCatching {
                    api.delete<JsonObject>(
                        "/devices/$deviceId/transfers/$id",
                        token = token
                    )
                }
            }
            throw error
        }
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

    // ---------- Root-admin service tokens ----------

    suspend fun loadServiceTokens(deviceId: String): List<ServiceTokenItem> {
        val token = requireAccessToken()
        return api.get<ServiceTokensResponse>(
            "/devices/$deviceId/tokens",
            token
        ).tokens
    }

    suspend fun createServiceToken(
        deviceId: String,
        serviceName: String,
        scopes: List<String>,
        expiresAt: String?
    ): CreatedServiceToken {
        val token = requireAccessToken()

        val body = buildJsonObject {
            put("service_name", serviceName.trim())
            put("scopes", JsonArray(scopes.map(::JsonPrimitive)))

            if (expiresAt == null) {
                put("expires_at", JsonNull)
            } else {
                put("expires_at", expiresAt)
            }
        }

        return api.post(
            "/devices/$deviceId/tokens",
            body,
            token
        )
    }

    suspend fun revokeServiceToken(
        deviceId: String,
        tokenId: String
    ) {
        val token = requireAccessToken()
        api.delete<JsonObject>(
            "/devices/$deviceId/tokens/$tokenId",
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
