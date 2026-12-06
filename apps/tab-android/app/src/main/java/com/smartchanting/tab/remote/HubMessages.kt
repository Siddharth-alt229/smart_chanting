
package com.smartchanting.tab.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@Serializable
data class HubHelloMessage(
    val kind: String = "hello",
    val protocol: Int = 1,
    val appVersion: String
)

@Serializable
data class HubPlaybackStatusMessage(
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
data class HubStatusMessage(
    val kind: String = "status",
    val player: String,
    val playback: HubPlaybackStatusMessage? = null,
    val volume: Int,
    val volumeStep: Int,
    val volumeSteps: Int,
    val reportedAt: String
)

@Serializable
data class HubAckMessage(
    val kind: String = "ack",
    val commandId: String,
    val seq: Long,
    val ok: Boolean,
    val reason: String? = null,
    val volume: Int
)

@Serializable
data class HubInboundEnvelope(
    val kind: String? = null,
    val seq: Long? = null,
    val commandId: String? = null,
    val type: String? = null,
    val args: JsonObject? = null
)

@Serializable
data class HubCommandMessage(
    val kind: String,
    val seq: Long,
    val commandId: String,
    val type: String,
    @SerialName("args") val args: JsonObject = JsonObject(emptyMap())
)

fun formatIsoUtcNow(epochMillis: Long = System.currentTimeMillis()): String {
    val formatter = SimpleDateFormat(
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        Locale.US
    ).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    return formatter.format(Date(epochMillis))
}
