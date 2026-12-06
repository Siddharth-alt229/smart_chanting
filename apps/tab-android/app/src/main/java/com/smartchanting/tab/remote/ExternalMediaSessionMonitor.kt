package com.smartchanting.tab.remote

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaSessionManager
import android.provider.Settings
import android.text.TextUtils

object ExternalMediaSessionMonitor {

    fun hasNotificationAccess(context: Context): Boolean {
        val enabledListeners = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false

        val expected = ComponentName(
            context,
            ExternalMediaNotificationListener::class.java
        )

        return enabledListeners.split(":").any { flattened ->
            ComponentName.unflattenFromString(flattened) == expected
        }
    }

    fun isExternalPlaybackActive(context: Context): Boolean {
        if (!hasNotificationAccess(context)) return false

        return try {
            val manager = context.getSystemService(
                Context.MEDIA_SESSION_SERVICE
            ) as MediaSessionManager

            val listenerComponent = ComponentName(
                context,
                ExternalMediaNotificationListener::class.java
            )

            manager.getActiveSessions(listenerComponent).any { controller ->
                if (controller.packageName == context.packageName) {
                    return@any false
                }

                val state = controller.playbackState?.state ?: return@any false

                state == android.media.session.PlaybackState.STATE_PLAYING ||
                        state == android.media.session.PlaybackState.STATE_BUFFERING ||
                        state == android.media.session.PlaybackState.STATE_CONNECTING
            }
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }
}
