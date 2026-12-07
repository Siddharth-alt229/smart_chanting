
package com.smartchanting.mobile.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

class ApiClient(
    @PublishedApi internal val baseUrl: String
) {
    @PublishedApi
    internal val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @PublishedApi
    internal val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend inline fun <reified T> get(
        path: String,
        token: String? = null
    ): T = execute("GET", path, null, token)

    suspend inline fun <reified T> post(
        path: String,
        body: JsonElement,
        token: String? = null
    ): T = execute("POST", path, body, token)

    suspend inline fun <reified T> patch(
        path: String,
        body: JsonElement,
        token: String? = null
    ): T = execute("PATCH", path, body, token)

    suspend inline fun <reified T> put(
        path: String,
        body: JsonElement,
        token: String? = null
    ): T = execute("PUT", path, body, token)

    suspend inline fun <reified T> delete(
        path: String,
        body: JsonElement? = null,
        token: String? = null
    ): T = execute("DELETE", path, body, token)

    @PublishedApi
    internal suspend inline fun <reified T> execute(
        method: String,
        path: String,
        body: JsonElement?,
        token: String?
    ): T = withContext(Dispatchers.IO) {
        val builder = Request.Builder()
            .url("${baseUrl.trimEnd('/')}$path")
            .header("Accept", "application/json")

        token?.let {
            builder.header("Authorization", "Bearer $it")
        }

        val payload = body?.let {
            json.encodeToString(JsonElement.serializer(), it)
                .toRequestBody(JSON_MEDIA_TYPE)
        }

        when (method) {
            "GET" -> builder.get()
            "POST" -> builder.post(
                payload ?: "{}".toRequestBody(JSON_MEDIA_TYPE)
            )
            "PATCH" -> builder.patch(
                payload ?: "{}".toRequestBody(JSON_MEDIA_TYPE)
            )
            "PUT" -> builder.put(
                payload ?: "{}".toRequestBody(JSON_MEDIA_TYPE)
            )
            "DELETE" -> {
                if (payload != null) builder.delete(payload)
                else builder.delete()
            }
            else -> error("Unsupported HTTP method: $method")
        }

        client.newCall(builder.build()).execute().use { response ->
            val raw = response.body.string()

            if (!response.isSuccessful) {
                val message = runCatching {
                    json.decodeFromString<ApiErrorEnvelope>(raw)
                        .error?.message
                }.getOrNull()

                throw ApiException(
                    response.code,
                    message ?: "Request failed (${response.code})"
                )
            }

            if (raw.isBlank()) {
                throw ApiException(response.code, "Empty server response")
            }

            json.decodeFromString<T>(raw)
        }
    }

    companion object {
        @PublishedApi
        internal val JSON_MEDIA_TYPE =
            "application/json; charset=utf-8".toMediaType()
    }
}

class ApiException(
    val status: Int,
    override val message: String
) : Exception(message)
