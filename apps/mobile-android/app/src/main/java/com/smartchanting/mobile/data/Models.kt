
package com.smartchanting.mobile.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable


@Serializable
data class UserProfile(
    val id: String,
    @SerialName("first_name") val firstName: String,
    @SerialName("last_name") val lastName: String,
    val username: String,
    val email: String,
    @SerialName("email_verified") val emailVerified: Boolean = false,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null
)

@Serializable
data class UpdateProfileRequest(
    @SerialName("first_name") val firstName: String,
    @SerialName("last_name") val lastName: String,
    val email: String
)

@Serializable
data class ChangePasswordRequest(
    @SerialName("current_password") val currentPassword: String,
    @SerialName("new_password") val newPassword: String
)

@Serializable
data class SimpleSuccessResponse(
    val updated: Boolean = false,
    val revoked: Boolean = false,
    val deleted: Boolean = false
)

@Serializable
data class SessionItem(
    val id: String,
    val client: String,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("user_agent") val userAgent: String = "",
    @SerialName("last_used_at") val lastUsedAt: String,
    @SerialName("expires_at") val expiresAt: String
)

@Serializable
data class SessionsResponse(
    val sessions: List<SessionItem>
)

@Serializable
data class LinkedDevice(
    @SerialName("device_ID") val deviceId: String,
    val role: String,
    @SerialName("device_name") val deviceName: String? = null,
    @SerialName("membership_version") val membershipVersion: Int = 0
)

@Serializable
data class LinkedDevicesResponse(
    val devices: List<LinkedDevice>
)

@Serializable
data class DeviceDetail(
    val id: String,
    @SerialName("device_name") val deviceName: String,
    val role: String,
    @SerialName("membership_version") val membershipVersion: Int,
    @SerialName("library_revision") val libraryRevision: Int,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String
)

@Serializable
data class RenameDeviceRequest(
    @SerialName("device_name") val deviceName: String
)

@Serializable
data class DeleteAccountRequest(
    val password: String
)


@Serializable
data class LoginRequest(
    val identifier: String,
    val password: String,
    val client: String = "mobile"
)

@Serializable
data class LoginResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("expires_in") val expiresIn: Long,
    val user: UserProfile
)

@Serializable
data class RegisterRequest(
    @SerialName("first_name") val firstName: String,
    @SerialName("last_name") val lastName: String,
    val username: String,
    val email: String,
    val password: String
)

@Serializable
data class RegisterResponse(
    val user: UserProfile
)

@Serializable
data class RefreshRequest(
    @SerialName("refresh_token") val refreshToken: String
)

@Serializable
data class RefreshResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("expires_in") val expiresIn: Long
)

@Serializable
data class ApiErrorEnvelope(
    val error: ApiErrorBody? = null
)

@Serializable
data class ApiErrorBody(
    val code: String? = null,
    val message: String? = null
)

@Serializable
data class LogoutRequest(
    @SerialName("refresh_token") val refreshToken: String
)

@Serializable
data class LogoutResponse(
    @SerialName("logged_out") val loggedOut: Boolean = true
)

@Serializable
data class RenameDeviceResponse(
    val id: String,
    @SerialName("device_name") val deviceName: String,
    @SerialName("updated_at") val updatedAt: String
)

@Serializable
data class DeleteDeviceRequest(
    val password: String
)

@Serializable
data class MediaTrack(
    val id: String,
    @SerialName("tab_local_id") val tabLocalId: String? = null,
    @SerialName("media_type") val mediaType: String,
    val title: String,
    @SerialName("voice_aliases") val voiceAliases: List<String> = emptyList(),
    val format: String,
    @SerialName("size_bytes") val sizeBytes: Long,
    @SerialName("duration_ms") val durationMs: Long,
    val sha256: String,
    val lyrics: List<TrackLyric> = emptyList(),
    val state: String,
    val revision: Int,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String
)

@Serializable
data class TrackLyric(
    val lang: String,
    val filename: String,
    val sha256: String
)

data class LyricsDraft(
    val lang: String,
    val filename: String,
    val sha256: String,
    val content: ByteArray? = null
)

@Serializable
data class TracksResponse(
    val tracks: List<MediaTrack>
)

@Serializable
data class MediaAlbum(
    val id: String,
    val name: String,
    val description: String = "",
    @SerialName("media_type") val mediaType: String,
    @SerialName("track_ids") val trackIds: List<String>,
    val revision: Int,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String
)

@Serializable
data class AlbumsResponse(
    val albums: List<MediaAlbum>
)

@Serializable
data class CreateAlbumRequest(
    val name: String,
    val description: String,
    @SerialName("media_type") val mediaType: String,
    @SerialName("track_ids") val trackIds: List<String>
)

@Serializable
data class UpdateAlbumRequest(
    val name: String? = null,
    val description: String? = null,
    @SerialName("track_ids") val trackIds: List<String>? = null
)

@Serializable
data class AlbumMutationResponse(
    val id: String,
    val name: String,
    val description: String,
    @SerialName("media_type") val mediaType: String,
    @SerialName("track_ids") val trackIds: List<String>,
    val revision: Int
)

@Serializable
data class IncomingInvite(
    val id: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("invited_by") val invitedBy: String,
    val role: String,
    val status: String,
    @SerialName("expires_at") val expiresAt: String,
    @SerialName("created_at") val createdAt: String
)

@Serializable
data class IncomingInvitesResponse(
    val invites: List<IncomingInvite>
)

@Serializable
data class DeviceInvite(
    val id: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("invitee_user_id") val inviteeUserId: String,
    @SerialName("invited_by") val invitedBy: String,
    val role: String,
    val status: String,
    @SerialName("expires_at") val expiresAt: String
)

@Serializable
data class DeviceInvitesResponse(
    val invites: List<DeviceInvite>
)

@Serializable
data class CreateInviteRequest(
    val identifier: String,
    val role: String
)

@Serializable
data class CreateInviteResponse(
    val id: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("invitee_user_id") val inviteeUserId: String,
    @SerialName("invited_by") val invitedBy: String,
    val role: String,
    val status: String,
    @SerialName("expires_at") val expiresAt: String
)

@Serializable
data class DeviceMember(
    @SerialName("user_id") val userId: String,
    val username: String? = null,
    @SerialName("first_name") val firstName: String? = null,
    @SerialName("last_name") val lastName: String? = null,
    val role: String,
    @SerialName("added_by") val addedBy: String,
    @SerialName("added_at") val addedAt: String
)

@Serializable
data class DeviceMembersResponse(
    @SerialName("membership_version") val membershipVersion: Int,
    val members: List<DeviceMember>
)

@Serializable
data class PlaybackSnapshot(
    val online: Boolean,
    val locked: Boolean,
    val player: String,
    val playback: SanctumPlayback? = null,
    val volume: Int? = null,
    @SerialName("volumeStep") val volumeStep: Int? = null,
    @SerialName("volumeSteps") val volumeSteps: Int? = null,
    val reportedAt: String? = null
)

@Serializable
data class ServiceTokenItem(
    @SerialName("token_id") val tokenId: String,
    @SerialName("service_name") val serviceName: String,
    val scopes: List<String>,
    val kind: String,
    @SerialName("generated_by") val generatedBy: String,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("revoked_at") val revokedAt: String? = null,
    @SerialName("last_used_at") val lastUsedAt: String? = null
)

@Serializable
data class ServiceTokensResponse(
    val tokens: List<ServiceTokenItem>
)

@Serializable
data class CreatedServiceToken(
    @SerialName("token_id") val tokenId: String,
    val token: String,
    @SerialName("service_name") val serviceName: String,
    val scopes: List<String>,
    @SerialName("expires_at") val expiresAt: String? = null
)

@Serializable
data class SanctumPlayback(
    val state: String,
    val trackId: String,
    val trackTitle: String,
    val isAlbum: Boolean,
    val albumId: String? = null,
    val albumName: String? = null,
    val loop: Boolean,
    val autoplay: Boolean,
    val positionMs: Long,
    val durationMs: Long
)

@Serializable
data class PlaybackCommandRequest(
    val commandId: String,
    val type: String,
    val args: kotlinx.serialization.json.JsonObject
)

@Serializable
data class CreateTransferResponse(
    @SerialName("track_id") val trackId: String,
    @SerialName("transfer_id") val transferId: String,
    @SerialName("expires_at") val expiresAt: String
)

@Serializable
data class TransferFileDescriptor(
    val name: String,
    @SerialName("size_bytes") val sizeBytes: Long,
    val sha256: String,
    @SerialName("part_count") val partCount: Int
)

@Serializable
data class TransferPartDescriptor(
    @SerialName("file_name") val fileName: String,
    val n: Int,
    @SerialName("size_bytes") val sizeBytes: Long,
    val sha256: String
)

@Serializable
data class TransferPartsRequest(
    val parts: List<TransferPartDescriptor>
)

@Serializable
data class CloudinaryUploadSignature(
    @SerialName("file_name") val fileName: String,
    val n: Int,
    @SerialName("cloud_name") val cloudName: String,
    @SerialName("api_key") val apiKey: String,
    val timestamp: Long,
    val signature: String,
    @SerialName("public_id") val publicId: String,
    @SerialName("resource_type") val resourceType: String,
    val type: String
)

@Serializable
data class TransferPartsResponse(
    val uploads: List<CloudinaryUploadSignature>
)