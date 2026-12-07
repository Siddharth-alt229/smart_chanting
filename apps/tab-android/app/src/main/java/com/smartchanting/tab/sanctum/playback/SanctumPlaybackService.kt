
package com.smartchanting.tab.sanctum.playback

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.smartchanting.tab.SmartChantingApp
import com.smartchanting.tab.media.library.LocalMediaResult
import com.smartchanting.tab.media.library.MediaLibraryRepository
import com.smartchanting.tab.media.library.Track
import com.smartchanting.tab.remote.ExternalMediaSessionMonitor
import com.smartchanting.tab.remote.HubCommandMessage
import com.smartchanting.tab.remote.RemoteCommandOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch


class SanctumPlaybackService : MediaSessionService() {

    private var player: ExoPlayer? = null
    private val serviceScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mediaSession: MediaSession? = null
    private lateinit var repository: MediaLibraryRepository

    private var albumTrackIds: List<String> = emptyList()
    private var albumIndex: Int = 0
    private var currentAlbumId: String? = null
    private var currentAlbumName: String? = null
    private var currentTrackTitle: String? = null

    private var currentIsAlbum = false
    private var loopEnabled = false
    private var autoplayEnabled = true

    private var endedHandled = false

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(
            mediaItem: MediaItem?,
            reason: Int
        ) {
            endedHandled = false

            val activePlayer = player ?: return
            val id = mediaItem?.mediaId?.takeIf { it.isNotBlank() }

            currentTrackTitle =
                mediaItem?.mediaMetadata?.title?.toString()

            if (currentIsAlbum && mediaItem != null) {
                val index = id?.let { albumTrackIds.indexOf(it) } ?: -1

                if (index >= 0) {
                    albumIndex = index
                } else {
                    // A different item was loaded outside the service's album queue.
                    currentIsAlbum = false
                    albumTrackIds = emptyList()
                    albumIndex = 0
                    currentAlbumId = null
                    currentAlbumName = null
                    loopEnabled = false
                    autoplayEnabled = false
                }
            }

            publishSnapshot()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            publishSnapshot()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                handleTrackEnded()
            }
            publishSnapshot()
        }
    }

    override fun onCreate() {
        super.onCreate()

        val app = application as SmartChantingApp
        val session = app.authRepository.currentSnapshot(isOnline = false)

        repository = app.createMediaLibrary(
            session?.deviceId ?: ""
        )

        val exoPlayer = ExoPlayer.Builder(this).build()
        player = exoPlayer
        exoPlayer.addListener(playerListener)

        SanctumPlaybackRegistry.attachPlayer(exoPlayer)

        mediaSession = MediaSession.Builder(this, exoPlayer).build()

        instance = this
        ready.complete(Unit)
    }

    override fun onGetSession(
        controllerInfo: MediaSession.ControllerInfo
    ): MediaSession? = mediaSession

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {
        super.onStartCommand(intent, flags, startId)
        return START_NOT_STICKY
    }

    private fun publishSnapshot() {
        val activePlayer = player ?: return
        val item = activePlayer.currentMediaItem

        SanctumPlaybackRegistry.updateMetadata(
            trackId = item?.mediaId,
            trackTitle = currentTrackTitle
                ?: item?.mediaMetadata?.title?.toString(),
            isAlbum = currentIsAlbum,
            albumId = currentAlbumId,
            albumName = currentAlbumName,
            loop = loopEnabled,
            autoplay = autoplayEnabled,
            albumTrackIds = albumTrackIds,
            albumIndex = albumIndex
        )
    }

    private suspend fun buildMediaItem(trackId: String): Pair<Track, MediaItem>? {
        val track = repository.getTrack(trackId) ?: return null

        val result = repository.getLocalMedia(trackId)
        if (result !is LocalMediaResult.Playable) return null

        val item = MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(android.net.Uri.fromFile(result.localFile))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist("Smart Chanting")
                    .build()
            )
            .build()

        return track to item
    }

    private suspend fun playTrack(trackId: String): RemoteCommandOutcome {
        if (isExternalPlaybackActive()) {
            return RemoteCommandOutcome(false, "PLAYER_BUSY")
        }

        val track = repository.getTrack(trackId)
            ?: repository.getTrackByCloudId(trackId)
            ?: return RemoteCommandOutcome(false, "TRACK_UNAVAILABLE")

        val resolved = buildMediaItem(track.id)
            ?: return RemoteCommandOutcome(false, "TRACK_UNAVAILABLE")

        val activePlayer = player
            ?: return RemoteCommandOutcome(false, "SANCTUM_NOT_READY")

        albumTrackIds = emptyList()
        albumIndex = 0
        currentAlbumId = null
        currentAlbumName = null
        currentTrackTitle = resolved.first.title
        currentIsAlbum = false
        loopEnabled = false
        autoplayEnabled = false
        endedHandled = false

        activePlayer.stop()
        activePlayer.clearMediaItems()
        activePlayer.setMediaItem(resolved.second)
        activePlayer.repeatMode = Player.REPEAT_MODE_OFF
        activePlayer.prepare()
        activePlayer.play()

        publishSnapshot()
        return RemoteCommandOutcome(true)
    }

    private suspend fun playAlbum(albumId: String): RemoteCommandOutcome {
        if (isExternalPlaybackActive()) {
            return RemoteCommandOutcome(false, "PLAYER_BUSY")
        }

        val album = repository.getAlbum(albumId)
            ?: repository.getAlbumByCloudId(albumId)
            ?: return RemoteCommandOutcome(false, "ALBUM_NOT_FOUND")

        val playable = mutableListOf<Pair<Track, MediaItem>>()

        for (trackId in album.trackIds) {
            buildMediaItem(trackId)?.let(playable::add)
        }

        if (playable.isEmpty()) {
            return RemoteCommandOutcome(false, "ALBUM_UNAVAILABLE")
        }

        val activePlayer = player
            ?: return RemoteCommandOutcome(false, "SANCTUM_NOT_READY")

        albumTrackIds = playable.map { it.first.id }
        albumIndex = 0
        currentAlbumId = albumId
        currentAlbumName = album.name
        currentTrackTitle = playable.first().first.title
        currentIsAlbum = true
        loopEnabled = false
        autoplayEnabled = true
        endedHandled = false

        activePlayer.stop()
        activePlayer.clearMediaItems()
        activePlayer.setMediaItem(playable.first().second)
        activePlayer.repeatMode = Player.REPEAT_MODE_OFF
        activePlayer.prepare()
        activePlayer.play()

        publishSnapshot()
        return RemoteCommandOutcome(true)
    }

    private fun handleTrackEnded() {
        if (!currentIsAlbum || !autoplayEnabled || endedHandled) return

        endedHandled = true

        serviceScope.launch {
            val count = albumTrackIds.size
            if (count == 0) return@launch

            var candidate = albumIndex + 1

            repeat(count) {
                if (candidate >= count) {
                    if (!loopEnabled) return@launch
                    candidate = 0
                }

                val trackId = albumTrackIds[candidate]
                val resolved = buildMediaItem(trackId)

                if (resolved != null) {
                    val activePlayer = player ?: return@launch

                    albumIndex = candidate
                    currentTrackTitle = resolved.first.title

                    activePlayer.setMediaItem(resolved.second)
                    activePlayer.prepare()
                    activePlayer.play()

                    endedHandled = false
                    publishSnapshot()
                    return@launch
                }

                candidate++
            }

            // No playable entries remain.
            currentIsAlbum = false
            albumTrackIds = emptyList()
            currentAlbumId = null
            currentAlbumName = null
            loopEnabled = false
            autoplayEnabled = false
            publishSnapshot()
        }
    }

    private fun serviceScopeLaunch(block: suspend () -> Unit) {
        serviceScope.launch {
            block()
        }
    }

    private fun isExternalPlaybackActive(): Boolean =
        ExternalMediaSessionMonitor.isExternalPlaybackActive(applicationContext)

    private suspend fun execute(
        command: HubCommandMessage
    ): RemoteCommandOutcome {
        val activePlayer = player
            ?: return RemoteCommandOutcome(false, "SANCTUM_NOT_READY")

        if (command.type == "playTrack") {
            val id = command.args["trackId"]
                ?.jsonPrimitive
                ?.contentOrNull
                ?: return RemoteCommandOutcome(false, "INVALID_ARGS")
            return playTrack(id)
        }

        if (command.type == "playAlbum") {
            val id = command.args["albumId"]
                ?.jsonPrimitive
                ?.contentOrNull
                ?: return RemoteCommandOutcome(false, "INVALID_ARGS")
            return playAlbum(id)
        }

        val externalPlaying = isExternalPlaybackActive()

        if (externalPlaying) {
            return RemoteCommandOutcome(false, "PLAYER_BUSY")
        }

        return when (command.type) {
            "play" -> {
                if (activePlayer.currentMediaItem == null) {
                    RemoteCommandOutcome(false, "SANCTUM_NOT_PLAYING")
                } else {
                    if (activePlayer.playbackState == Player.STATE_ENDED) {
                        activePlayer.seekTo(0L)
                    }
                    activePlayer.play()
                    RemoteCommandOutcome(true)
                }
            }

            "pause" -> {
                if (activePlayer.currentMediaItem == null) {
                    RemoteCommandOutcome(false, "SANCTUM_NOT_PLAYING")
                } else {
                    activePlayer.pause()
                    RemoteCommandOutcome(true)
                }
            }

            "seekBy" -> {
                val seconds = command.args["seconds"]
                    ?.jsonPrimitive
                    ?.doubleOrNull
                    ?: return RemoteCommandOutcome(false, "INVALID_ARGS")

                if (!seconds.isFinite() || seconds == 0.0 || abs(seconds) > 3600.0) {
                    return RemoteCommandOutcome(false, "INVALID_ARGS")
                }

                if (activePlayer.currentMediaItem == null) {
                    return RemoteCommandOutcome(false, "SANCTUM_NOT_PLAYING")
                }

                val target = (
                        activePlayer.currentPosition + seconds * 1000.0
                        ).toLong().coerceAtLeast(0L)

                val duration = activePlayer.duration.takeIf { it > 0L }
                activePlayer.seekTo(
                    if (duration == null) target else target.coerceAtMost(duration)
                )

                RemoteCommandOutcome(true)
            }

            "setLoop" -> {
                val enabled = command.args["enabled"]
                    ?.jsonPrimitive
                    ?.booleanOrNull
                    ?: return RemoteCommandOutcome(false, "INVALID_ARGS")

                if (activePlayer.currentMediaItem == null) {
                    return RemoteCommandOutcome(false, "SANCTUM_NOT_PLAYING")
                }

                loopEnabled = enabled

                if (!currentIsAlbum) {
                    activePlayer.repeatMode = if (enabled) {
                        Player.REPEAT_MODE_ONE
                    } else {
                        Player.REPEAT_MODE_OFF
                    }
                }

                publishSnapshot()
                RemoteCommandOutcome(true)
            }

            "setAutoplay" -> {
                val enabled = command.args["enabled"]
                    ?.jsonPrimitive
                    ?.booleanOrNull
                    ?: return RemoteCommandOutcome(false, "INVALID_ARGS")

                if (!currentIsAlbum || albumTrackIds.isEmpty()) {
                    return RemoteCommandOutcome(false, "NOT_ALBUM_PLAYING")
                }

                autoplayEnabled = enabled
                publishSnapshot()
                RemoteCommandOutcome(true)
            }

            "skipPrevious", "skipNext" -> {
                if (!currentIsAlbum || albumTrackIds.isEmpty()) {
                    return RemoteCommandOutcome(false, "NOT_ALBUM_PLAYING")
                }

                val offset = if (command.type == "skipNext") 1 else -1
                val nextIndex = Math.floorMod(
                    albumIndex + offset,
                    albumTrackIds.size
                )

                val nextId = albumTrackIds[nextIndex]
                val resolved = buildMediaItem(nextId)
                    ?: return RemoteCommandOutcome(false, "TRACK_UNAVAILABLE")

                albumIndex = nextIndex
                currentTrackTitle = resolved.first.title
                endedHandled = false

                activePlayer.setMediaItem(resolved.second)
                activePlayer.prepare()
                activePlayer.play()

                publishSnapshot()
                RemoteCommandOutcome(true)
            }

            else -> RemoteCommandOutcome(false, "UNSUPPORTED_COMMAND")
        }
    }

    override fun onDestroy() {
        instance = null
        ready = CompletableDeferred()

        player?.removeListener(playerListener)
        mediaSession?.release()
        mediaSession = null

        SanctumPlaybackRegistry.clear()

        player?.release()
        player = null

        albumTrackIds = emptyList()
        serviceScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "SanctumPlaybackService"

        @Volatile
        private var instance: SanctumPlaybackService? = null

        @Volatile
        private var ready = CompletableDeferred<Unit>()

        suspend fun executeRemoteCommand(
            context: Context,
            command: HubCommandMessage
        ): RemoteCommandOutcome {
            val existing = instance

            if (existing != null) {
                return existing.execute(command)
            }

            val intent = Intent(
                context.applicationContext,
                SanctumPlaybackService::class.java
            )

            try {
                context.applicationContext.startService(intent)
            } catch (error: Exception) {
                Log.e(TAG, "Unable to start playback service", error)
                return RemoteCommandOutcome(false, "SANCTUM_NOT_READY")
            }

            return try {
                withTimeout(8_000L) {
                    ready.await()
                    instance?.execute(command)
                        ?: RemoteCommandOutcome(false, "SANCTUM_NOT_READY")
                }
            } catch (error: Exception) {
                Log.e(TAG, "Playback service did not become ready", error)
                RemoteCommandOutcome(false, "SANCTUM_NOT_READY")
            }
        }
    }
}
