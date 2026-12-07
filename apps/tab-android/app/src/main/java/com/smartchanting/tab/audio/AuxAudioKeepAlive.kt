
package com.smartchanting.tab.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.smartchanting.tab.remote.ExternalMediaSessionMonitor
import com.smartchanting.tab.sanctum.playback.SanctumPlaybackRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.random.Random

class AuxAudioKeepAlive(
    context: Context,
    private val scope: CoroutineScope
) {
    private val appContext = context.applicationContext

    private var monitorJob: Job? = null
    private var writerJob: Job? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    fun start() {
        if (monitorJob?.isActive == true) return

        monitorJob = scope.launch {
            while (isActive) {
                val sanctumPlaying =
                    SanctumPlaybackRegistry.snapshot()?.state == "playing"

                val notificationAccess =
                    ExternalMediaSessionMonitor.hasNotificationAccess(appContext)

                val externalPlaying =
                    notificationAccess &&
                            ExternalMediaSessionMonitor
                                .isExternalPlaybackActive(appContext)

                if (
                    !notificationAccess ||
                    sanctumPlaying ||
                    externalPlaying
                ) {
                    stopNoise()
                } else {
                    startNoise()
                }

                delay(500L)
            }
        }
    }

    private fun startNoise() {
        if (audioTrack != null) return

        try {
            val minBuffer = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )

            if (minBuffer <= 0) {
                Log.e(TAG, "Unable to determine AudioTrack buffer size")
                return
            }

            val bufferSize = maxOf(
                minBuffer,
                SAMPLE_RATE / 5 * 2
            )

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufferSize)
                .build()

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                track.release()
                Log.e(TAG, "AudioTrack initialization failed")
                return
            }

            audioTrack = track
            track.play()

            writerJob = scope.launch(Dispatchers.IO) {
                try {
                    val samples = ShortArray(BUFFER_FRAMES)

                    while (isActive && audioTrack === track) {
                        // Generate fresh, low-amplitude white noise.
                        for (i in samples.indices) {
                            samples[i] = Random.nextInt(
                                -NOISE_PEAK_AMPLITUDE,
                                NOISE_PEAK_AMPLITUDE + 1
                            ).toShort()
                        }

                        val written = track.write(
                            samples,
                            0,
                            samples.size,
                            AudioTrack.WRITE_BLOCKING
                        )

                        if (written < 0) {
                            Log.e(TAG, "AudioTrack write failed: $written")
                            break
                        }
                    }
                } catch (error: Exception) {
                    Log.e(TAG, "White-noise generation failed", error)
                } finally {
                    if (audioTrack === track) {
                        audioTrack = null
                        runCatching { track.release() }
                    }
                }
            }

            Log.i(TAG, "AUX keep-alive started")

        } catch (error: Exception) {
            audioTrack = null
            Log.e(TAG, "Unable to start AUX keep-alive", error)
        }
    }

    private suspend fun stopNoise() {
        val track = audioTrack ?: return

        audioTrack = null

        val writer = writerJob
        writerJob = null

        writer?.cancelAndJoin()

        runCatching { track.pause() }
        runCatching { track.flush() }
        runCatching { track.stop() }
        runCatching { track.release() }

        Log.i(TAG, "AUX keep-alive stopped")
    }

    fun close() {
        monitorJob?.cancel()
        monitorJob = null

        writerJob?.cancel()
        writerJob = null

        val track = audioTrack
        audioTrack = null

        track?.let {
            runCatching { it.pause() }
            runCatching { it.flush() }
            runCatching { it.stop() }
            runCatching { it.release() }
        }
    }

    companion object {
        private const val TAG = "AuxAudioKeepAlive"

        private const val SAMPLE_RATE = 48_000

        // 100 ms of audio per write.
        private const val BUFFER_FRAMES = 4_800

        // Approximately -47 dBFS RMS for uniform white noise.
        private const val NOISE_PEAK_AMPLITUDE = 260
    }
}
