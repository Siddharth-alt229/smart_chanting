package com.smartchanting.tab.audio

import android.content.Context
import android.database.ContentObserver
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

data class VolumeSnapshot(
    val volume: Int,
    val volumeStep: Int,
    val volumeSteps: Int
)

sealed interface VolumeApplyResult {
    data class Applied(val snapshot: VolumeSnapshot) : VolumeApplyResult
    data class Blocked(
        val snapshot: VolumeSnapshot,
        val reason: String = "VOLUME_BLOCKED"
    ) : VolumeApplyResult
}

interface MusicVolumeBackend {
    fun maxStep(): Int
    fun currentStep(): Int
    fun setStep(step: Int)
}

class AndroidMusicVolumeBackend(
    context: Context
) : MusicVolumeBackend {

    private val audioManager: AudioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    override fun maxStep(): Int {
        return audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    }

    override fun currentStep(): Int {
        val max = maxStep()
        return audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max)
    }

    override fun setStep(step: Int) {
        val max = maxStep()
        val bounded = step.coerceIn(0, max)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, bounded, 0)
    }
}

/**
 * Controls and observes STREAM_MUSIC volume only.
 * Always reads back the actual hardware/framework step after setting.
 */
class VolumeController(
    private val backend: MusicVolumeBackend,
    private val observerScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
) {
    private val _volumeChanges = MutableSharedFlow<VolumeSnapshot>(extraBufferCapacity = 8)
    val volumeChanges: SharedFlow<VolumeSnapshot> = _volumeChanges.asSharedFlow()

    private var debounceJob: Job? = null

    fun readSnapshot(): VolumeSnapshot {
        val max = backend.maxStep()
        val step = backend.currentStep().coerceIn(0, max)
        val level = VolumeMath.levelFromStep(step, max)
        return VolumeSnapshot(
            volume = level,
            volumeStep = step,
            volumeSteps = max
        )
    }

    fun setVolumeLevel(level: Int): VolumeApplyResult {
        val max = backend.maxStep()
        val requestedStep = VolumeMath.stepFromLevel(level, max)
        backend.setStep(requestedStep)
        val actual = readSnapshot()
        return if (actual.volumeStep != requestedStep) {
            VolumeApplyResult.Blocked(snapshot = actual, reason = "VOLUME_BLOCKED")
        } else {
            VolumeApplyResult.Applied(snapshot = actual)
        }
    }

    fun adjustVolume(delta: Int): VolumeApplyResult {
        val current = readSnapshot()
        val max = current.volumeSteps
        val requestedStep = VolumeMath.targetStepForAdjust(
            currentLevel = current.volume,
            delta = delta,
            maxStep = max
        )
        backend.setStep(requestedStep)
        val actual = readSnapshot()
        return if (actual.volumeStep != requestedStep) {
            VolumeApplyResult.Blocked(snapshot = actual, reason = "VOLUME_BLOCKED")
        } else {
            VolumeApplyResult.Applied(snapshot = actual)
        }
    }

    fun notifyExternalVolumeChanged() {
        debounceJob?.cancel()
        debounceJob = observerScope.launch {
            delay(DEBOUNCE_MS)
            _volumeChanges.tryEmit(readSnapshot())
        }
    }

    fun registerHardwareObserver(context: Context): ContentObserver {
        val handler = Handler(Looper.getMainLooper())
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                notifyExternalVolumeChanged()
            }
        }
        context.applicationContext.contentResolver.registerContentObserver(
            Settings.System.CONTENT_URI,
            true,
            observer
        )
        return observer
    }

    fun unregisterHardwareObserver(context: Context, observer: ContentObserver) {
        debounceJob?.cancel()
        runCatching {
            context.applicationContext.contentResolver.unregisterContentObserver(observer)
        }
    }

    fun close() {
        debounceJob?.cancel()
        observerScope.cancel()
    }

    companion object {
        const val DEBOUNCE_MS = 200L
    }
}