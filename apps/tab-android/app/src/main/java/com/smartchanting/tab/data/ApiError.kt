package com.smartchanting.tab.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException

sealed class ApiFailure(
    val userMessage: String,
    val code: String? = null,
    val httpStatus: Int? = null
) : Exception(userMessage) {

    class ValidationFailed(message: String, code: String = "VALIDATION_FAILED", status: Int = 400) :
        ApiFailure(message, code, status)

    class Unauthenticated(
        message: String = "Invalid username or password",
        code: String = "UNAUTHENTICATED"
    ) : ApiFailure(message, code, 401)

    class BadSignature(
        message: String = "Device signature rejected by server",
        code: String = "BAD_SIGNATURE"
    ) : ApiFailure(message, code, 401)

    class TokenExpired(
        message: String = "Session expired",
        code: String = "TOKEN_EXPIRED"
    ) : ApiFailure(message, code, 401)

    class Forbidden(
        message: String = "Only admins of this tablet can log in",
        code: String = "TAB_LOGIN_FORBIDDEN"
    ) : ApiFailure(message, code, 403)

    class ConcurrentLogin(
        message: String = "Another login is already in progress. Please retry.",
        code: String = "VALIDATION_FAILED"
    ) : ApiFailure(message, code, 409)

    class DeviceDeleted(
        message: String = "This device was removed.",
        code: String = "DEVICE_DELETED"
    ) : ApiFailure(message, code, 410)

    class RateLimited(
        val retryAfterSeconds: Int,
        message: String = "Too many attempts. Try again in ${retryAfterSeconds}s.",
        code: String = "RATE_LIMITED"
    ) : ApiFailure(message, code, 429)

    class ServerUnavailable(
        message: String = "Server unavailable",
        code: String? = null,
        status: Int? = null
    ) : ApiFailure(message, code, status)

    class NetworkFailure(
        message: String = "Server unavailable"
    ) : ApiFailure(message, null, null)

    class UnexpectedResponse(
        message: String,
        code: String? = null,
        status: Int? = null
    ) : ApiFailure(message, code, status)
}

object ApiErrorMapper {
    private val json = Json { ignoreUnknownKeys = true }

    fun mapLoginFailure(status: Int, rawBody: String): ApiFailure {
        val parsed = parseEnvelope(rawBody)
        val code = parsed?.code
        val serverMsg = parsed?.message?.takeIf { it.isNotBlank() }
        val detailMsg = extractValidationDetail(parsed)

        return when {
            status >= 500 -> ApiFailure.ServerUnavailable("Server unavailable", code, status)
            status == 400 && code == "VALIDATION_FAILED" -> {
                val combined = when {
                    serverMsg != null && detailMsg != null && !serverMsg.contains(detailMsg) ->
                        "$serverMsg: $detailMsg"
                    detailMsg != null -> detailMsg
                    serverMsg != null -> serverMsg
                    else -> "Invalid login input"
                }
                ApiFailure.ValidationFailed(combined, code, 400)
            }
            status == 401 && code == "BAD_SIGNATURE" ->
                ApiFailure.BadSignature(serverMsg ?: "Device signature verification failed", code)
            status == 401 && code == "UNAUTHENTICATED" ->
                ApiFailure.Unauthenticated("Invalid username or password", code)
            status == 401 ->
                ApiFailure.Unauthenticated("Invalid username or password", code ?: "UNAUTHENTICATED")
            status == 403 && code == "TAB_LOGIN_FORBIDDEN" ->
                ApiFailure.Forbidden("Only admins of this tablet can log in", code)
            status == 403 ->
                ApiFailure.Forbidden("Only admins of this tablet can log in", code ?: "TAB_LOGIN_FORBIDDEN")
            status == 409 && code == "VALIDATION_FAILED" ->
                ApiFailure.ConcurrentLogin(serverMsg ?: "Concurrent login in progress. Please retry.", code)
            status == 429 && code == "RATE_LIMITED" -> {
                val retryAfter = extractRetryAfterSeconds(parsed) ?: 60
                ApiFailure.RateLimited(retryAfterSeconds = retryAfter)
            }
            status == 429 -> {
                val retryAfter = extractRetryAfterSeconds(parsed) ?: 60
                ApiFailure.RateLimited(retryAfterSeconds = retryAfter, code = code ?: "RATE_LIMITED")
            }
            else -> ApiFailure.UnexpectedResponse(
                message = serverMsg ?: "Request failed (HTTP $status)",
                code = code,
                status = status
            )
        }
    }

    fun mapRefreshFailure(status: Int, rawBody: String): ApiFailure {
        val parsed = parseEnvelope(rawBody)
        val code = parsed?.code
        val serverMsg = parsed?.message?.takeIf { it.isNotBlank() }

        return when {
            status >= 500 -> ApiFailure.ServerUnavailable("Server unavailable", code, status)
            status == 410 -> ApiFailure.DeviceDeleted("This device was removed.", code ?: "DEVICE_DELETED")
            status == 401 && (code == "TOKEN_EXPIRED" || code == "UNAUTHENTICATED") ->
                ApiFailure.TokenExpired(serverMsg ?: "Session expired", code)
            status == 401 ->
                ApiFailure.TokenExpired(serverMsg ?: "Session expired", code ?: "UNAUTHENTICATED")
            else -> ApiFailure.UnexpectedResponse(
                message = serverMsg ?: "Refresh failed (HTTP $status)",
                code = code,
                status = status
            )
        }
    }

    fun mapAuthenticatedFailure(status: Int, rawBody: String): ApiFailure {
        val parsed = parseEnvelope(rawBody)
        val code = parsed?.code
        val serverMsg = parsed?.message?.takeIf { it.isNotBlank() }

        return when {
            status >= 500 -> ApiFailure.ServerUnavailable("Server unavailable", code, status)
            status == 410 -> ApiFailure.DeviceDeleted("This device was removed.", code ?: "DEVICE_DELETED")
            status == 401 ->
                ApiFailure.TokenExpired(serverMsg ?: "Session expired", code ?: "UNAUTHENTICATED")
            status == 403 ->
                ApiFailure.Forbidden("Only admins of this tablet can log in", code ?: "FORBIDDEN")
            else -> ApiFailure.UnexpectedResponse(
                message = serverMsg ?: "Request failed (HTTP $status)",
                code = code,
                status = status
            )
        }
    }

    fun fromThrowable(t: Throwable): ApiFailure {
        return when (t) {
            is ApiFailure -> t
            is IOException -> ApiFailure.NetworkFailure("Server unavailable")
            else -> ApiFailure.ServerUnavailable("Server unavailable")
        }
    }

    private fun parseEnvelope(rawBody: String): ApiErrorBody? {
        if (rawBody.isBlank()) return null
        return runCatching {
            json.decodeFromString<ApiErrorEnvelope>(rawBody).error
        }.getOrNull()
    }

    private fun extractRetryAfterSeconds(errorBody: ApiErrorBody?): Int? {
        val detailsObj = runCatching { errorBody?.details?.jsonObject }.getOrNull() ?: return null
        val raw = detailsObj["retry_after_seconds"]?.jsonPrimitive?.intOrNull ?: return null
        return raw.coerceAtLeast(1)
    }

    private fun extractValidationDetail(errorBody: ApiErrorBody?): String? {
        val details = errorBody?.details ?: return null
        return when (details) {
            is JsonPrimitive -> details.content.takeIf { it.isNotBlank() }
            is JsonObject -> {
                details.entries.joinToString("; ") { (field, value) ->
                    val rendered = when (value) {
                        is JsonPrimitive -> value.content
                        is JsonArray -> value.joinToString(", ") { elem ->
                            (elem as? JsonPrimitive)?.content ?: elem.toString()
                        }
                        else -> value.toString()
                    }
                    "$field: $rendered"
                }.takeIf { it.isNotBlank() }
            }
            is JsonArray -> details.joinToString(", ") { elem ->
                (elem as? JsonPrimitive)?.content ?: elem.toString()
            }.takeIf { it.isNotBlank() }
        }
    }
}