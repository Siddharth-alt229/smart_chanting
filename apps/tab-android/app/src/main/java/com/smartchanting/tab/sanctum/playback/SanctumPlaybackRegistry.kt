
package com.smartchanting.tab.sanctum.playback

import androidx.media3.common.Player

data class SanctumPlaybackSnapshot(
    val state: String,
    val trackId: String,
    val trackTitle: String,
    val isAlbum: Boolean,
    val albumId: String?,
    val albumName: String?,
    val loop: Boolean,
    val autoplay: Boolean,
    val positionMs: Long,
    val durationMs: Long
)

object SanctumPlaybackRegistry {

    @Volatile
    private var player: Player? = null

    @Volatile
    private var trackId: String? = null

    @Volatile
    private var trackTitle: String? = null

    @Volatile
    private var isAlbum: Boolean = false

    @Volatile
    private var albumId: String? = null

    @Volatile
    private var albumName: String? = null

    @Volatile
    private var loop: Boolean = false

    @Volatile
    private var autoplay: Boolean = false

    fun attachPlayer(value: Player?) {
        player = value
    }

    @Synchronized
    fun updateMetadata(
        trackId: String?,
        trackTitle: String?,
        isAlbum: Boolean,
        albumId: String?,
        albumName: String?,
        loop: Boolean,
        autoplay: Boolean
    ) {
        this.trackId = trackId
        this.trackTitle = trackTitle
        this.isAlbum = isAlbum
        this.albumId = albumId
        this.albumName = albumName
        this.loop = loop
        this.autoplay = autoplay
    }

    fun clear() {
        player = null
        updateMetadata(
            trackId = null,
            trackTitle = null,
            isAlbum = false,
            albumId = null,
            albumName = null,
            loop = false,
            autoplay = false
        )
    }

    fun snapshot(): SanctumPlaybackSnapshot? {
        val activePlayer = player ?: return null
        val item = activePlayer.currentMediaItem ?: return null

        val resolvedTrackId = trackId
            ?: item.mediaId.takeIf { it.isNotBlank() }
            ?: item.localConfiguration?.uri?.toString()
                ?.let { "file:$it" }
            ?: "unknown"

        val resolvedTitle = trackTitle
            ?: item.mediaMetadata.title?.toString()
            ?: "Untitled media"

        return SanctumPlaybackSnapshot(
            state = if (activePlayer.isPlaying) "playing" else "paused",
            trackId = resolvedTrackId,
            trackTitle = resolvedTitle,
            isAlbum = isAlbum,
            albumId = if (isAlbum) albumId else null,
            albumName = if (isAlbum) albumName else null,
            loop = loop,
            autoplay = if (isAlbum) autoplay else false,
            positionMs = activePlayer.currentPosition.coerceAtLeast(0L),
            durationMs = activePlayer.duration.takeIf { it > 0L } ?: 0L
        )
    }
}
