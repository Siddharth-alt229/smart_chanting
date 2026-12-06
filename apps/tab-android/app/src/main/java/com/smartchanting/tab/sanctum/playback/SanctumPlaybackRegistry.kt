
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
    val durationMs: Long,
    val albumTrackIds: List<String>,
    val albumIndex: Int
)

object SanctumPlaybackRegistry {

    @Volatile
    private var player: Player? = null

    @Volatile
    private var trackId: String? = null

    @Volatile
    private var trackTitle: String? = null

    @Volatile
    private var isAlbum = false

    @Volatile
    private var albumId: String? = null

    @Volatile
    private var albumName: String? = null

    @Volatile
    private var loop = false

    @Volatile
    private var autoplay = false
    @Volatile
    private var albumTrackIds: List<String> = emptyList()

    @Volatile
    private var albumIndex: Int = 0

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
        autoplay: Boolean,
        albumTrackIds: List<String> = emptyList(),
        albumIndex: Int = 0
    ) {
        this.trackId = trackId
        this.trackTitle = trackTitle
        this.isAlbum = isAlbum
        this.albumId = albumId
        this.albumName = albumName
        this.loop = loop
        this.autoplay = autoplay
        this.albumTrackIds = albumTrackIds.toList()
        this.albumIndex = albumIndex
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
            autoplay = false,
            albumTrackIds = emptyList(),
            albumIndex = 0
        )
    }

    fun snapshot(): SanctumPlaybackSnapshot? {
        val activePlayer = player ?: return null
        val item = activePlayer.currentMediaItem ?: return null

        val resolvedTrackId = trackId
            ?: item.mediaId.takeIf { it.isNotBlank() }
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
            autoplay = isAlbum && autoplay,
            albumTrackIds = albumTrackIds,
            albumIndex = albumIndex,
            positionMs = activePlayer.currentPosition.coerceAtLeast(0L),
            durationMs = activePlayer.duration.takeIf { it > 0L } ?: 0L
        )
    }
}
