package com.smartchanting.tab.data.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class LyricsTransferFileRequest(
    val lang: String,
    val filename: String,
    @SerialName("size_bytes")
    val sizeBytes: Long,
    val sha256: String
)

@Serializable
data class CreateLyricsTransferRequest(
    val files: List<LyricsTransferFileRequest>
)

@Serializable
data class CreateLyricsTransferResponse(
    @SerialName("track_id")
    val trackId: String,
    @SerialName("transfer_id")
    val transferId: String,
    @SerialName("expires_at")
    val expiresAt: String,
    val uploads: List<LyricsUploadSignature>
)

@Serializable
data class LyricsUploadSignature(
    val lang: String,
    val filename: String,
    @SerialName("cloud_name")
    val cloudName: String,
    @SerialName("api_key")
    val apiKey: String,
    val timestamp: Long,
    val signature: String,
    @SerialName("public_id")
    val publicId: String,
    @SerialName("resource_type")
    val resourceType: String,
    val type: String
)

@Serializable
data class CompleteLyricsTransferResponse(
    @SerialName("transfer_id")
    val transferId: String,
    val status: String
)

@Serializable
data class SyncPushOperation(
    @SerialName("op_id")
    val opId: String,
    val type: String,
    val payload: JsonObject
)

@Serializable
data class SyncPushRequest(
    val operations: List<SyncPushOperation>
)

@Serializable
data class SyncPushResponse(
    val results: List<SyncPushResult>
)

@Serializable
data class SyncPushResult(
    @SerialName("op_id")
    val opId: String,
    val seq: Long? = null,
    @SerialName("track_id")
    val trackId: String? = null,
    @SerialName("tab_local_id")
    val tabLocalId: String? = null,
    val revision: Long? = null,
    val duplicate: Boolean = false,
    val ignored: Boolean = false,
    val deleted: Boolean = false
)

@Serializable
data class SyncPullOperation(
    val seq: Long,
    val type: String,
    val payload: JsonObject
)

@Serializable
data class SyncPullResponse(
    val operations: List<SyncPullOperation>,
    @SerialName("current_revision")
    val currentRevision: Long,
    @SerialName("has_more")
    val hasMore: Boolean
)