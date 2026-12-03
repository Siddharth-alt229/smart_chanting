package com.smartchanting.tab.data

import com.smartchanting.tab.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

class ApiClient(
    baseUrl: String = BuildConfig.API_BASE_URL,
    private val httpClient: OkHttpClient = defaultOkHttpClient()
) {
    private val normalizedBaseUrl = baseUrl.trimEnd('/')

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun requestChallenge(publicKey: String): ChallengeResponse = withContext(Dispatchers.IO) {
        val payload = json.encodeToString(ChallengeRequest(publicKey = publicKey))
        val request = Request.Builder()
            .url("$normalizedBaseUrl/tab/challenge")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        execute(request, FailureKind.LOGIN) { rawBody ->
            decodeOrServerFault(rawBody)
        }
    }

    suspend fun loginTab(requestBody: TabLoginRequest): TabLoginResponse = withContext(Dispatchers.IO) {
        val payload = json.encodeToString(requestBody)
        val request = Request.Builder()
            .url("$normalizedBaseUrl/tab/login")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        execute(request, FailureKind.LOGIN) { rawBody ->
            decodeOrServerFault(rawBody)
        }
    }

    suspend fun refreshToken(refreshToken: String): RefreshResponse = withContext(Dispatchers.IO) {
        val payload = json.encodeToString(RefreshRequest(refreshToken = refreshToken))
        val request = Request.Builder()
            .url("$normalizedBaseUrl/auth/refresh")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        execute(request, FailureKind.REFRESH) { rawBody ->
            decodeOrServerFault(rawBody)
        }
    }

    suspend fun getMe(accessToken: String): UserProfile = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$normalizedBaseUrl/me")
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        execute(request, FailureKind.AUTHENTICATED) { rawBody ->
            decodeOrServerFault(rawBody)
        }
    }

    suspend fun getDevice(deviceId: String, accessToken: String): DeviceDetails = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$normalizedBaseUrl/devices/$deviceId")
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        execute(request, FailureKind.AUTHENTICATED) { rawBody ->
            decodeOrServerFault(rawBody)
        }
    }

    suspend fun logout(accessToken: String): LogoutResponse = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$normalizedBaseUrl/tab/logout")
            .header("Authorization", "Bearer $accessToken")
            .post("{}".toRequestBody(JSON_MEDIA_TYPE))
            .build()

        execute(request, FailureKind.AUTHENTICATED) { rawBody ->
            decodeOrServerFault(rawBody)
        }
    }

    private enum class FailureKind {
        LOGIN,
        REFRESH,
        AUTHENTICATED
    }

    private inline fun <T> execute(
        request: Request,
        failureKind: FailureKind,
        parser: (String) -> T
    ): T {
        return try {
            httpClient.newCall(request).execute().use { response ->
                val rawBody = response.body.string()
                if (!response.isSuccessful) {
                    throw when (failureKind) {
                        FailureKind.LOGIN -> ApiErrorMapper.mapLoginFailure(response.code, rawBody)
                        FailureKind.REFRESH -> ApiErrorMapper.mapRefreshFailure(response.code, rawBody)
                        FailureKind.AUTHENTICATED -> ApiErrorMapper.mapAuthenticatedFailure(response.code, rawBody)
                    }
                }
                parser(rawBody)
            }
        } catch (f: ApiFailure) {
            throw f
        } catch (t: Throwable) {
            throw ApiErrorMapper.fromThrowable(t)
        }
    }

    private inline fun <reified T> decodeOrServerFault(rawBody: String): T {
        return try {
            json.decodeFromString<T>(rawBody)
        } catch (_: Throwable) {
            // Unreadable response or missing required fields is treated as a server fault.
            throw ApiFailure.ServerUnavailable("Server returned an invalid response")
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultOkHttpClient(): OkHttpClient {
            // Do not attach HttpLoggingInterceptor with BODY/HEADERS so passwords,
            // access_tokens, and refresh_tokens are never logged.
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .build()
        }
    }
}