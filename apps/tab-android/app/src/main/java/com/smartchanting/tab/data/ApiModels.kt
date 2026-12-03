package com.smartchanting.tab.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class ApiErrorEnvelope(
    val error: ApiErrorBody? = null
)

@Serializable
data class ApiErrorBody(
    val code: String? = null,
    val message: String? = null,
    val details: JsonElement? = null
)

@Serializable
data class ChallengeRequest(
    @SerialName("public_key") val publicKey: String
)

@Serializable
data class ChallengeResponse(
    val nonce: String,
    @SerialName("expires_at") val expiresAt: String
)

@Serializable
data class TabLoginRequest(
    val username: String,
    val password: String,
    @SerialName("public_key") val publicKey: String,
    val nonce: String,
    val signature: String,
    @SerialName("device_name") val deviceName: String
)

@Serializable
data class DeviceSummary(
    val id: String,
    @SerialName("device_name") val deviceName: String,
    val role: String,
    @SerialName("membership_version") val membershipVersion: Int = 1
)

@Serializable
data class TabLoginResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("expires_in") val expiresIn: Long,
    val device: DeviceSummary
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
data class LogoutResponse(
    @SerialName("logged_out") val loggedOut: Boolean = true
)

@Serializable
data class UserProfile(
    val id: String,
    @SerialName("first_name") val firstName: String? = null,
    @SerialName("last_name") val lastName: String? = null,
    val username: String,
    val email: String? = null
)

@Serializable
data class DeviceDetails(
    val id: String? = null,
    @SerialName("device_name") val deviceName: String,
    val role: String,
    @SerialName("membership_version") val membershipVersion: Int
)

fun isAllowedTabRole(role: String?): Boolean {
    return role == "admin" || role == "root_admin"
}