package com.smartchanting.tab.sanctum.playback

import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.smartchanting.tab.sanctum.playback.SanctumPlaybackRegistry

class SanctumPlaybackService : MediaSessionService() {

    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()

        val exoPlayer = ExoPlayer.Builder(this)
            .build()

        player = exoPlayer
        SanctumPlaybackRegistry.attachPlayer(exoPlayer)

        mediaSession = MediaSession.Builder(this, exoPlayer)
            .build()
    }

    override fun onGetSession(
        controllerInfo: MediaSession.ControllerInfo
    ): MediaSession? = mediaSession

    override fun onDestroy() {
        mediaSession?.release()
        mediaSession = null

        SanctumPlaybackRegistry.clear()

        player?.release()
        player = null

        super.onDestroy()
    }
}