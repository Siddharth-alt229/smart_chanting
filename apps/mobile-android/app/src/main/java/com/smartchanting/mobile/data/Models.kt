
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