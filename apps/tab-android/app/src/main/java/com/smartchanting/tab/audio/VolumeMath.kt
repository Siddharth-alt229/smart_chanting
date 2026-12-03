package com.smartchanting.tab.audio

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Pure volume conversion and adjustment calculations for STREAM_MUSIC.
 * Level is normalized on 0..100; step is discrete on 0..maxStep.
 */
object VolumeMath {

    fun clampLevel(level: Int): Int = level.coerceIn(0, 100)

    fun clampDelta(delta: Int): Int = delta.coerceIn(-100, 100)

    /**
     * step = round(level * maxStep / 100), half-up.
     */
    fun stepFromLevel(level: Int, maxStep: Int): Int {
        if (maxStep <= 0) return 0
        val clampedLevel = clampLevel(level)
        val scaled = BigDecimal.valueOf(clampedLevel.toLong() * maxStep.toLong())
            .divide(BigDecimal.valueOf(100L), 0, RoundingMode.HALF_UP)
        return scaled.toInt().coerceIn(0, maxStep)
    }

    /**
     * reported volume = round(step * 100 / maxStep), rounding half up.
     */
    fun levelFromStep(step: Int, maxStep: Int): Int {
        if (maxStep <= 0) return 0
        val clampedStep = step.coerceIn(0, maxStep)
        val scaled = BigDecimal.valueOf(clampedStep.toLong() * 100L)
            .divide(BigDecimal.valueOf(maxStep.toLong()), 0, RoundingMode.HALF_UP)
        return scaled.toInt().coerceIn(0, 100)
    }

    /**
     * Computes target step for adjustVolume:
     * targetLevel = clamp(currentLevel + delta, 0..100).
     * If step(targetLevel) == step(currentLevel) and a further step exists in delta's direction,
     * moves by 1 step in delta's direction.
     */
    fun targetStepForAdjust(
        currentLevel: Int,
        delta: Int,
        maxStep: Int
    ): Int {
        if (maxStep <= 0) return 0
        val clampedDelta = clampDelta(delta)
        if (clampedDelta == 0) {
            return stepFromLevel(currentLevel, maxStep)
        }

        val currentStep = stepFromLevel(currentLevel, maxStep)
        val adjustedLevel = clampLevel(currentLevel + clampedDelta)
        var targetStep = stepFromLevel(adjustedLevel, maxStep)

        if (targetStep == currentStep) {
            if (clampedDelta > 0 && currentStep < maxStep) {
                targetStep = currentStep + 1
            } else if (clampedDelta < 0 && currentStep > 0) {
                targetStep = currentStep - 1
            }
        }

        return targetStep.coerceIn(0, maxStep)
    }
}