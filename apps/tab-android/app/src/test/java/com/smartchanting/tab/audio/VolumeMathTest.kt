package com.smartchanting.tab.audio

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeMusicBackend(
    private val maxStepsValue: Int,
    initialStep: Int,
    private val capStepOnSet: Int? = null
) : MusicVolumeBackend {
    private var stepValue: Int = initialStep

    override fun maxStep(): Int = maxStepsValue

    override fun currentStep(): Int = stepValue

    override fun setStep(step: Int) {
        val bounded = step.coerceIn(0, maxStepsValue)
        stepValue = if (capStepOnSet != null && bounded > capStepOnSet) {
            capStepOnSet
        } else {
            bounded
        }
    }
}

class VolumeMathTest {

    @Test
    fun briefTestVectorsForMax15Match() {
        // Set 60 -> step 9, reports 60
        assertEquals(9, VolumeMath.stepFromLevel(60, 15))
        assertEquals(60, VolumeMath.levelFromStep(9, 15))

        // Set 50 -> step 8, reports 53
        assertEquals(8, VolumeMath.stepFromLevel(50, 15))
        assertEquals(53, VolumeMath.levelFromStep(8, 15))

        // From 60, adjust +1 -> step 10, reports 67
        val nextStep = VolumeMath.targetStepForAdjust(currentLevel = 60, delta = 1, maxStep = 15)
        assertEquals(10, nextStep)
        assertEquals(67, VolumeMath.levelFromStep(nextStep, 15))
    }

    @Test
    fun adjustVolumeMovesByStepWhenRoundingWouldStall() {
        // At step 9 (60), delta -5 gives 55 -> round(55*15/100) = round(8.25) = 8 (changes step to 8 -> 53)
        val backend = FakeMusicBackend(maxStepsValue = 15, initialStep = 9)
        val controller = VolumeController(backend)

        val res = controller.adjustVolume(-5)
        assertTrue(res is VolumeApplyResult.Applied)
        val snap = (res as VolumeApplyResult.Applied).snapshot
        assertEquals(8, snap.volumeStep)
        assertEquals(53, snap.volume)
    }

    @Test
    fun safeVolumeCapReturnsVolumeBlockedWithActualLevel() {
        // Suppose safe volume caps step at 7 (47%) when trying to set level 80 (step 12)
        val backend = FakeMusicBackend(maxStepsValue = 15, initialStep = 5, capStepOnSet = 7)
        val controller = VolumeController(backend)

        val res = controller.setVolumeLevel(80)
        assertTrue(res is VolumeApplyResult.Blocked)
        val blocked = res as VolumeApplyResult.Blocked
        assertEquals("VOLUME_BLOCKED", blocked.reason)
        assertEquals(7, blocked.snapshot.volumeStep)
        assertEquals(47, blocked.snapshot.volume)
    }

    @Test
    fun hardwareChangeDebounceEmitsSnapshot() = runBlocking {
        val backend = FakeMusicBackend(maxStepsValue = 15, initialStep = 6)
        val controller = VolumeController(backend, observerScope = this)

        val emitted = async { controller.volumeChanges.first() }
        backend.setStep(11)
        controller.notifyExternalVolumeChanged()

        val snap = emitted.await()
        assertEquals(11, snap.volumeStep)
        assertEquals(73, snap.volume)
    }
}