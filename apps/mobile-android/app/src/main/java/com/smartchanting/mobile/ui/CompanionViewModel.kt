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
import kotlinx.serialization.json.*
import com.smartchanting.mobile.data.IncomingInvite
import com.smartchanting.mobile.data.MediaTrack
import com.smartchanting.mobile.data.MediaAlbum
import com.smartchanting.mobile.data.DeviceMember
import com.smartchanting.mobile.data.DeviceInvite
import com.smartchanting.mobile.data.PlaybackSnapshot
import com.smartchanting.mobile.data.LyricsDraft
import com.smartchanting.mobile.data.ServiceTokenItem
import com.smartchanting.mobile.data.CreatedServiceToken
import android.net.Uri
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    val loadingSessions: Boolean = false,
    val incomingInvites: List<IncomingInvite> = emptyList(),
    val tracks: List<MediaTrack> = emptyList(),
    val albums: List<MediaAlbum> = emptyList(),
    val deviceMembers: List<DeviceMember> = emptyList(),
    val deviceInvites: List<DeviceInvite> = emptyList(),
    val playbackStatus: PlaybackSnapshot? = null,
    val serviceTokens: List<ServiceTokenItem> = emptyList(),
    val revealedServiceToken: CreatedServiceToken? = null,
    val loadingInvites: Boolean = false,
    val loadingLibrary: Boolean = false,
    val loadingMembers: Boolean = false,
    val loadingPlayback: Boolean = false,
    val loadingDevice: Boolean = false,
    val playbackCommandInFlight: Boolean = false
)

class CompanionViewModel(context: Context) : Closeable {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate
    )

    private val playbackCommandMutex = Mutex()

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
                    message = successMessage
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value = _state.value.copy(
                    error = error.message ?: "The request failed."
                )
            } finally {
                _state.value = _state.value.copy(
                    busy = false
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
        // Ignore duplicate requests for the same device.
        if (_state.value.loadingDevice &&
            _state.value.selectedDevice?.id == deviceId
        ) {
            return
        }

        _state.value = _state.value.copy(
            loadingDevice = true,
            error = null,
            selectedDevice = _state.value.selectedDevice?.takeIf {
                it.id == deviceId
            },
            playbackStatus = null,
            loadingPlayback = false,
            serviceTokens = emptyList(),
            revealedServiceToken = null
        )

        scope.launch {
            try {
                val device = repository.loadDevice(deviceId)

                _state.value = _state.value.copy(
                    selectedDevice = device
                )

                loadDeviceAccess(deviceId)

            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value = _state.value.copy(
                    error = error.message ?: "Unable to load device."
                )
            } finally {
                _state.value = _state.value.copy(
                    loadingDevice = false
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

    // ---------- Incoming invitations ----------

    fun loadIncomingInvites() {
        scope.launch {
            _state.value = _state.value.copy(loadingInvites = true)
            try {
                _state.value = _state.value.copy(
                    incomingInvites = repository.loadIncomingInvites(),
                    loadingInvites = false
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value = _state.value.copy(
                    loadingInvites = false,
                    error = error.message ?: "Unable to load invitations."
                )
            }
        }
    }

    fun respondToInvite(inviteId: String, accept: Boolean) {
        launchAction({
            if (accept) repository.acceptInvite(inviteId)
            else repository.declineInvite(inviteId)

            _state.value = _state.value.copy(
                incomingInvites = repository.loadIncomingInvites(),
                devices = repository.loadDevices()
            )
        }, if (accept) "Invitation accepted." else "Invitation declined.")
    }

// ---------- Device library ----------

    fun loadLibrary(deviceId: String) {
        scope.launch {
            _state.value = _state.value.copy(
                loadingLibrary = true,
                error = null,
                message = null,
                tracks = emptyList(),
                albums = emptyList()
            )

            try {
                val tracks = repository.loadTracks(deviceId)
                val albums = repository.loadAlbums(deviceId)

                _state.value = _state.value.copy(
                    tracks = tracks,
                    albums = albums,
                    loadingLibrary = false
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value = _state.value.copy(
                    loadingLibrary = false,
                    error = error.message
                        ?: "Unable to load the device library."
                )
            }
        }
    }

    fun renameTrack(deviceId: String, trackId: String, title: String) {
        launchAction({
            repository.renameTrack(deviceId, trackId, title)
            _state.value = _state.value.copy(
                tracks = repository.loadTracks(deviceId)
            )
        }, "Track renamed.")
    }

    fun uploadTrack(
        deviceId: String,
        context: Context,
        uri: Uri,
        title: String
    ) {
        launchAction({
            repository.uploadNewTrack(
                context = context,
                deviceId = deviceId,
                uri = uri,
                title = title
            )

            _state.value = _state.value.copy(
                tracks = repository.loadTracks(deviceId)
            )
        }, "Track uploaded successfully.")
    }

    fun updateTrackLyrics(
        deviceId: String,
        trackId: String,
        entries: List<LyricsDraft>
    ) {
        launchAction({
            repository.updateTrackLyrics(deviceId, trackId, entries)

            _state.value = _state.value.copy(
                tracks = repository.loadTracks(deviceId)
            )
        }, "Lyrics updated.")
    }

    fun deleteTrack(deviceId: String, trackId: String) {
        launchAction({
            repository.deleteTrack(deviceId, trackId)
            val tracks = repository.loadTracks(deviceId)
            val albums = repository.loadAlbums(deviceId)
            _state.value = _state.value.copy(
                tracks = tracks,
                albums = albums
            )
        }, "Track deleted.")
    }

    fun createAlbum(
        deviceId: String,
        name: String,
        description: String,
        mediaType: String,
        trackIds: List<String>
    ) {
        launchAction({
            repository.createAlbum(
                deviceId,
                name,
                description,
                mediaType,
                trackIds
            )
            _state.value = _state.value.copy(
                albums = repository.loadAlbums(deviceId)
            )
        }, "Album created.")
    }

    fun updateAlbum(
        deviceId: String,
        albumId: String,
        name: String,
        description: String,
        trackIds: List<String>
    ) {
        launchAction({
            repository.updateAlbum(
                deviceId,
                albumId,
                name,
                description,
                trackIds
            )
            _state.value = _state.value.copy(
                albums = repository.loadAlbums(deviceId)
            )
        }, "Album updated.")
    }

    fun deleteAlbum(deviceId: String, albumId: String) {
        launchAction({
            repository.deleteAlbum(deviceId, albumId)
            _state.value = _state.value.copy(
                albums = repository.loadAlbums(deviceId)
            )
        }, "Album deleted.")
    }

// ---------- Device membership and invitations ----------

    fun loadDeviceAccess(deviceId: String) {
        scope.launch {
            _state.value = _state.value.copy(
                loadingMembers = true,
                error = null
            )
            try {
                val members = repository.loadDeviceMembers(deviceId)
                val invites = if (
                    _state.value.selectedDevice?.role == "regular"
                ) {
                    emptyList()
                } else {
                    repository.loadDeviceInvites(deviceId)
                }
                val tokens = if (_state.value.selectedDevice?.role == "root_admin") {
                    repository.loadServiceTokens(deviceId)
                } else {
                    emptyList()
                }

                _state.value = _state.value.copy(
                    deviceMembers = members.members,
                    deviceInvites = invites,
                    serviceTokens = tokens,
                    loadingMembers = false
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value = _state.value.copy(
                    loadingMembers = false,
                    error = error.message ?: "Unable to load device members."
                )
            }
        }
    }

    fun createInvite(deviceId: String, identifier: String, role: String) {
        launchAction({
            repository.createInvite(deviceId, identifier, role)
            _state.value = _state.value.copy(
                deviceInvites = repository.loadDeviceInvites(deviceId)
            )
        }, "Invitation sent.")
    }

    fun cancelInvite(deviceId: String, inviteId: String) {
        launchAction({
            repository.cancelInvite(deviceId, inviteId)
            _state.value = _state.value.copy(
                deviceInvites = repository.loadDeviceInvites(deviceId)
            )
        }, "Invitation cancelled.")
    }

    fun changeMemberRole(deviceId: String, userId: String, role: String) {
        launchAction({
            repository.changeMemberRole(deviceId, userId, role)

            val members = repository.loadDeviceMembers(deviceId).members
            val invites = if (_state.value.selectedDevice?.role == "regular") {
                emptyList()
            } else {
                repository.loadDeviceInvites(deviceId)
            }

            _state.value = _state.value.copy(
                deviceMembers = members,
                deviceInvites = invites
            )
        }, "Member role updated.")
    }

    fun removeMember(deviceId: String, userId: String) {
        launchAction({
            repository.removeMember(deviceId, userId)

            val members = repository.loadDeviceMembers(deviceId).members
            val invites = if (_state.value.selectedDevice?.role == "regular") {
                emptyList()
            } else {
                repository.loadDeviceInvites(deviceId)
            }

            _state.value = _state.value.copy(
                deviceMembers = members,
                deviceInvites = invites
            )
        }, "Member removed.")
    }

    // ---------- Root-admin service tokens ----------

    fun createServiceToken(
        deviceId: String,
        serviceName: String,
        scopes: List<String>,
        expiresAt: String?
    ) {
        launchAction({
            val created = repository.createServiceToken(
                deviceId,
                serviceName,
                scopes,
                expiresAt
            )

            _state.value = _state.value.copy(
                serviceTokens = repository.loadServiceTokens(deviceId),
                revealedServiceToken = created
            )
        }, "Service token created.")
    }

    fun revokeServiceToken(deviceId: String, tokenId: String) {
        launchAction({
            repository.revokeServiceToken(deviceId, tokenId)

            _state.value = _state.value.copy(
                serviceTokens = repository.loadServiceTokens(deviceId)
            )
        }, "Service token revoked.")
    }

    fun dismissRevealedServiceToken() {
        _state.value = _state.value.copy(
            revealedServiceToken = null
        )
    }

// ---------- Remote playback ----------

    fun refreshPlayback(deviceId: String) {
        scope.launch {
            _state.value = _state.value.copy(loadingPlayback = true)
            try {
                _state.value = _state.value.copy(
                    playbackStatus = repository.loadPlaybackStatus(deviceId),
                    loadingPlayback = false
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.value = _state.value.copy(
                    loadingPlayback = false,
                    error = error.message ?: "Unable to retrieve playback status."
                )
            }
        }
    }

    fun sendPlaybackCommand(
        deviceId: String,
        type: String,
        args: JsonObject = buildJsonObject {}
    ) {
        scope.launch {
            playbackCommandMutex.withLock {
                _state.value = _state.value.copy(
                    playbackCommandInFlight = true,
                    error = null,
                    message = null
                )

                try {
                    repository.sendPlaybackCommand(deviceId, type, args)

                    val updatedStatus =
                        repository.loadPlaybackStatus(deviceId)

                    _state.value = _state.value.copy(
                        playbackStatus = updatedStatus,
                        message = "Command acknowledged."
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    _state.value = _state.value.copy(
                        error = error.message
                            ?: "Playback command failed."
                    )
                } finally {
                    _state.value = _state.value.copy(
                        playbackCommandInFlight = false
                    )
                }
            }
        }
    }

    fun playTrack(deviceId: String, trackId: String) {
        sendPlaybackCommand(
            deviceId,
            "playTrack",
            buildJsonObject { put("trackId", trackId) }
        )
    }

    fun playAlbum(deviceId: String, albumId: String) {
        sendPlaybackCommand(
            deviceId,
            "playAlbum",
            buildJsonObject { put("albumId", albumId) }
        )
    }

    fun setPlaybackLoop(deviceId: String, enabled: Boolean) {
        sendPlaybackCommand(
            deviceId,
            "setLoop",
            buildJsonObject { put("enabled", enabled) }
        )
    }

    fun setPlaybackAutoplay(deviceId: String, enabled: Boolean) {
        sendPlaybackCommand(
            deviceId,
            "setAutoplay",
            buildJsonObject { put("enabled", enabled) }
        )
    }

    fun seekPlayback(deviceId: String, seconds: Double) {
        sendPlaybackCommand(
            deviceId,
            "seekBy",
            buildJsonObject { put("seconds", seconds) }
        )
    }

    fun setDeviceVolume(deviceId: String, level: Int) {
        sendPlaybackCommand(
            deviceId,
            "setVolume",
            buildJsonObject { put("level", level) }
        )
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
