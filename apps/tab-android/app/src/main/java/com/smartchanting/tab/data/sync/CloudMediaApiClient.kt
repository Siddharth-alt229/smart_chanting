package com.smartchanting.tab.data.sync

import com.smartchanting.tab.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit
import android.net.Uri

class CloudApiException(
    val statusCode: Int,
    val responseBody: String
) : Exception("Cloud API request failed ($statusCode)")

class CloudMediaApiClient(
    baseUrl: String = BuildConfig.API_BASE_URL,
    private val httpClient: OkHttpClient = defaultClient()
) {
    private val baseUrl = baseUrl.trimEnd('/')

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun getTransferDownloadUrls(
        transferId: String,
        cursor: Int?,
        accessToken: String
    ): TransferDownloadUrlsResponse {
        val cursorQuery = cursor?.let { "?cursor=$it" } ?: ""

        val request = Request.Builder()
            .url("$baseUrl/tab/transfers/$transferId/urls$cursorQuery")
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        return executeJson(request)
    }

    suspend fun getLyricsDownloadUrl(
        deviceId: String,
        trackId: String,
        filename: String,
        accessToken: String
    ): LyricsFileDownloadUrlResponse {
        val encodedDeviceId = Uri.encode(deviceId)
        val encodedTrackId = Uri.encode(trackId)
        val encodedFilename = Uri.encode(filename)

        val request = Request.Builder()
            .url(
                "$baseUrl/devices/$encodedDeviceId/tracks/" +
                        "$encodedTrackId/lyrics/$encodedFilename/url"
            )
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        return executeJson(request)
    }

    suspend fun getDeviceTracks(
        deviceId: String,
        accessToken: String
    ): DeviceTracksResponse {
        val encodedDeviceId = Uri.encode(deviceId)

        val request = Request.Builder()
            .url("$baseUrl/devices/$encodedDeviceId/tracks")
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        return executeJson(request)
    }

    suspend fun acknowledgeTransfer(
        transferId: String,
        files: List<TransferAckFile>,
        accessToken: String
    ): TransferAckResponse {
        val body = json.encodeToString(TransferAckRequest(files))

        val request = Request.Builder()
            .url("$baseUrl/tab/transfers/$transferId/ack")
            .header("Authorization", "Bearer $accessToken")
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return executeJson(request)
    }

    /**
     * Downloads a signed Cloudinary URL directly to a staging file.
     * The caller is responsible for checking the expected size and SHA-256.
     */
    suspend fun downloadSignedFile(
        url: String,
        destination: File
    ) = withContext(Dispatchers.IO) {
        require(url.startsWith("https://")) {
            "Signed download URL must use HTTPS."
        }

        destination.parentFile?.let { parent ->
            require(parent.exists() || parent.mkdirs()) {
                "Could not create download staging directory."
            }
        }

        val request = Request.Builder()
            .url(url)
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw CloudApiException(
                    response.code,
                    response.body.string()
                )
            }

            val body = response.body
            destination.outputStream().buffered().use { output ->
                body.byteStream().use { input ->
                    input.copyTo(output)
                    output.flush()
                }
            }
        }
    }

    suspend fun createLyricsTransfer(
        trackId: String,
        files: List<LyricsTransferFileRequest>,
        accessToken: String
    ): CreateLyricsTransferResponse {
        require(files.size in 1..3)

        val requestBody = json.encodeToString(
            CreateLyricsTransferRequest(files)
        )

        val request = Request.Builder()
            .url("$baseUrl/tab/tracks/$trackId/lyrics-transfers")
            .header("Authorization", "Bearer $accessToken")
            .post(requestBody.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return executeJson(request)
    }

    suspend fun uploadLyricsFile(
        signature: LyricsUploadSignature,
        file: File
    ) = withContext(Dispatchers.IO) {
        require(file.isFile) { "Lyrics file does not exist: ${file.name}" }
        require(signature.resourceType == "raw") {
            "Unexpected Cloudinary resource type."
        }
        require(signature.cloudName.matches(Regex("[A-Za-z0-9_-]+"))) {
            "Invalid Cloudinary cloud name."
        }

        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                signature.filename,
                file.asRequestBody(BINARY_MEDIA_TYPE)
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
            .post(multipart)
            .build()

        val uploadClient = httpClient.newBuilder()
            .writeTimeout(2, TimeUnit.MINUTES)
            .readTimeout(2, TimeUnit.MINUTES)
            .build()

        uploadClient.newCall(request).execute().use { response ->
            val body = response.body.string()

            if (!response.isSuccessful) {
                throw CloudApiException(response.code, body)
            }
        }
    }

    suspend fun completeLyricsTransfer(
        transferId: String,
        accessToken: String
    ): CompleteLyricsTransferResponse {
        val request = Request.Builder()
            .url("$baseUrl/tab/lyrics-transfers/$transferId/complete")
            .header("Authorization", "Bearer $accessToken")
            .post(ByteArray(0).toRequestBody(null))
            .build()

        return executeJson(request)
    }

    suspend fun pushOperations(
        operations: List<SyncPushOperation>,
        accessToken: String
    ): SyncPushResponse {
        val body = json.encodeToString(
            SyncPushRequest(operations)
        )

        val request = Request.Builder()
            .url("$baseUrl/tab/sync")
            .header("Authorization", "Bearer $accessToken")
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return executeJson(request)
    }

    suspend fun createAlbum(
        deviceId: String,
        requestBody: CloudAlbumCreateRequest,
        idempotencyKey: String,
        accessToken: String
    ): CloudAlbumResponse {
        val body = json.encodeToString(requestBody)
        val encodedDeviceId = Uri.encode(deviceId)

        val request = Request.Builder()
            .url("$baseUrl/devices/$encodedDeviceId/albums")
            .header("Authorization", "Bearer $accessToken")
            .header("Idempotency-Key", idempotencyKey)
            .header("X-Sync-Origin", "tab")
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return executeJson(request)
    }

    suspend fun updateAlbum(
        deviceId: String,
        cloudAlbumId: String,
        requestBody: CloudAlbumUpdateRequest,
        accessToken: String
    ): CloudAlbumResponse {
        val body = json.encodeToString(requestBody)
        val encodedDeviceId = Uri.encode(deviceId)
        val encodedAlbumId = Uri.encode(cloudAlbumId)

        val request = Request.Builder()
            .url(
                "$baseUrl/devices/$encodedDeviceId/albums/$encodedAlbumId"
            )
            .header("Authorization", "Bearer $accessToken")
            .header("X-Sync-Origin", "tab")
            .patch(body.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return executeJson(request)
    }

    suspend fun deleteAlbum(
        deviceId: String,
        cloudAlbumId: String,
        accessToken: String
    ): CloudAlbumDeleteResponse {
        val encodedDeviceId = Uri.encode(deviceId)
        val encodedAlbumId = Uri.encode(cloudAlbumId)

        val request = Request.Builder()
            .url(
                "$baseUrl/devices/$encodedDeviceId/albums/$encodedAlbumId"
            )
            .header("Authorization", "Bearer $accessToken")
            .header("X-Sync-Origin", "tab")
            .delete()
            .build()

        return executeJson(request)
    }

    suspend fun pullOperations(
        since: Long,
        accessToken: String
    ): SyncPullResponse {
        val request = Request.Builder()
            .url("$baseUrl/tab/sync?since=$since")
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        return executeJson(request)
    }

    private suspend inline fun <reified T> executeJson(
        request: Request
    ): T = withContext(Dispatchers.IO) {
        httpClient.newCall(request).execute().use { response ->
            val body = response.body.string()

            if (!response.isSuccessful) {
                throw CloudApiException(response.code, body)
            }

            json.decodeFromString<T>(body)
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE =
            "application/json; charset=utf-8".toMediaType()

        private val BINARY_MEDIA_TYPE =
            "application/octet-stream".toMediaType()

        private fun defaultClient(): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()
    }
}