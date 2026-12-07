package com.smartchanting.tab.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.smartchanting.tab.R
import com.smartchanting.tab.SmartChantingApp
import com.smartchanting.tab.audio.AndroidMusicVolumeBackend
import com.smartchanting.tab.audio.VolumeController
import com.smartchanting.tab.data.SessionState
import com.smartchanting.tab.remote.CommandRouter
import com.smartchanting.tab.remote.HubSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import com.smartchanting.tab.audio.AuxAudioKeepAlive

class TabConnectionService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var volumeController: VolumeController? = null
    private var volumeObserver: ContentObserver? = null
    private var sessionWatchJob: Job? = null
    private var hubSocket: HubSocket? = null
    private var auxAudioKeepAlive: AuxAudioKeepAlive? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        startForegroundCompat(buildNotification())

        val app = application as SmartChantingApp
        if (app.authRepository.sessionState.value is SessionState.Locked) {
            if (app.authRepository.hasStoredRefreshToken()) {
                app.authRepository.restoreCachedSession()
            }
            if (app.authRepository.sessionState.value is SessionState.Locked) {
                stopSelf()
                return
            }
        }

        val controller = VolumeController(AndroidMusicVolumeBackend(this))
        val router = CommandRouter(
            context = applicationContext,
            volumeController = controller
        )
        val socket = HubSocket(
            context = applicationContext,
            scope = serviceScope,
            authRepository = app.authRepository,
            volumeController = controller,
            commandRouter = router
        )

        volumeController = controller
        hubSocket = socket
        volumeObserver = controller.registerHardwareObserver(this)

        socket.start()

        val keepAlive = AuxAudioKeepAlive(
            context = applicationContext,
            scope = serviceScope
        )

        auxAudioKeepAlive = keepAlive
        keepAlive.start()

        sessionWatchJob = serviceScope.launch {
            app.authRepository.sessionState.collect { state ->
                if (state is SessionState.Locked) {
                    socket.stop()
                    stopSelf()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as SmartChantingApp
        if (app.authRepository.sessionState.value is SessionState.Locked) {
            if (app.authRepository.hasStoredRefreshToken()) {
                app.authRepository.restoreCachedSession()
            }
            if (app.authRepository.sessionState.value is SessionState.Locked) {
                hubSocket?.stop()
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
        }
        hubSocket?.start()
        return START_STICKY
    }

    override fun onDestroy() {
        auxAudioKeepAlive?.close()
        auxAudioKeepAlive = null
        sessionWatchJob?.cancel()
        hubSocket?.stop()
        volumeObserver?.let { obs ->
            volumeController?.unregisterHardwareObserver(this, obs)
        }
        volumeController?.close()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Smart Chanting Hub Connection",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Maintains control connection with the chanting hub"
                setShowBadge(false)
            }
            manager?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Smart Chanting Tab")
            .setContentText("Hub link active")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "sc_hub_connection_channel"
        private const val NOTIFICATION_ID = 1042

        fun startService(context: Context) {
            val intent = Intent(context.applicationContext, TabConnectionService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.applicationContext.startForegroundService(intent)
            } else {
                context.applicationContext.startService(intent)
            }
        }

        fun stopService(context: Context) {
            val intent = Intent(context.applicationContext, TabConnectionService::class.java)
            context.applicationContext.stopService(intent)
        }
    }
}