package dev.vibecoder.lexiskeyboard

import kotlin.math.exp
import kotlin.math.pow

/**
 * Pure-Kotlin voice visualization physics engine (zero per-frame allocations).
 *
 * Tracks an adaptive speech peak ceiling to prevent flatline saturation during loud continuous
 * speech, splits a fast syllable envelope from a slower rolling baseline to detect syllable
 * accents, and drives a fixed pool of outward-propagating sonic ripples.
 */
internal class VoicePulseVisualizer {

    private var peakTracker: Float = 0f
    private var fastEnv: Float = 0f
    private var slowEnv: Float = 0f
    private var timeSinceLastSpawnMs: Float = INITIAL_SPAWN_READY_MS

    var coreLevel: Float = 0f
        private set
    var auraLevel: Float = 0f
        private set

    // Fixed-size ripple pool: progress < 0f means inactive; 0f..1f travels outward from mic rim.
    private val rippleProgress = FloatArray(MAX_RIPPLES) { -1f }
    private val rippleStrength = FloatArray(MAX_RIPPLES)
    private val rippleDurationMs = FloatArray(MAX_RIPPLES)

    val rippleCapacity: Int
        get() = MAX_RIPPLES

    val activeRippleCount: Int
        get() {
            var count = 0
            for (i in 0 until MAX_RIPPLES) {
                if (rippleProgress[i] >= 0f) count++
            }
            return count
        }

    fun step(
        dtMs: Float,
        rawAmplitude: Float,
        canSpawnRipples: Boolean,
        isTablet: Boolean,
    ) {
        val dt = dtMs.coerceIn(1f, MAX_STEP_MS)
        val minPeak = if (isTablet) BASE_PEAK_TABLET else BASE_PEAK_PHONE
        if (peakTracker <= 0f || peakTracker < minPeak) {
            peakTracker = minPeak
        }

        // 1. Noise gate + adaptive peak tracking (fast attack, slow decay back to device floor)
        val aboveFloor = (rawAmplitude - NOISE_FLOOR).coerceAtLeast(0f)
        val peakTarget = maxOf(aboveFloor, minPeak)
        val peakTau = if (peakTarget > peakTracker) PEAK_ATTACK_TAU_MS else PEAK_DECAY_TAU_MS
        peakTracker += (peakTarget - peakTracker) * expAlpha(dt, peakTau)

        // Soft-knee compression keeps syllable dips prominent instead of pegging flat at 1.0
        val ratio = aboveFloor / peakTracker
        val target = ((ratio / (ratio + SOFT_KNEE_K)) * (1f + SOFT_KNEE_K)).coerceIn(0f, 1f)

        // 2. Fast syllable envelope + slower baseline for accent detection during fluent speech
        val fastTau = if (target > fastEnv) FAST_ATTACK_TAU_MS else FAST_DECAY_TAU_MS
        fastEnv += (target - fastEnv) * expAlpha(dt, fastTau)

        val slowTau = if (target > slowEnv) SLOW_ATTACK_TAU_MS else SLOW_DECAY_TAU_MS
        slowEnv += (target - slowEnv) * expAlpha(dt, slowTau)

        val onset = ((fastEnv - slowEnv) * ONSET_GAIN).coerceIn(0f, 1f)
        coreLevel = (fastEnv * 0.78f + onset * 0.32f).coerceIn(0f, 1f)
        auraLevel = (fastEnv * 0.45f + slowEnv * 0.55f).coerceIn(0f, 1f)

        // 3. Advance active outward ripples
        for (i in 0 until MAX_RIPPLES) {
            val p = rippleProgress[i]
            if (p >= 0f) {
                val next = p + dt / rippleDurationMs[i]
                rippleProgress[i] = if (next >= 1f) -1f else next
            }
        }

        // 4. Spawn new ripples on syllable accents or steady cadence during continuous speech
        timeSinceLastSpawnMs = (timeSinceLastSpawnMs + dt).coerceAtMost(MAX_COOLDOWN_MS)
        if (canSpawnRipples) {
            val accentTrigger = fastEnv >= ACCENT_MIN_ENV &&
                onset >= ACCENT_MIN_ONSET &&
                timeSinceLastSpawnMs >= ACCENT_COOLDOWN_MS
            val sustainedTrigger = fastEnv >= SUSTAINED_MIN_ENV &&
                timeSinceLastSpawnMs >= SUSTAINED_COOLDOWN_MS
            if (accentTrigger || sustainedTrigger) {
                val energy = if (accentTrigger) maxOf(fastEnv, onset) else fastEnv
                val strength = (0.38f + 0.62f * energy).coerceAtMost(1f)
                val durationMs = RIPPLE_BASE_DURATION_MS - RIPPLE_SPEEDUP_MS * strength
                spawnRipple(strength = strength, durationMs = durationMs)
                timeSinceLastSpawnMs = 0f
            }
        }
    }

    fun isRippleActive(index: Int): Boolean = rippleProgress[index] >= 0f

    fun rippleProgress(index: Int): Float = rippleProgress[index]

    fun rippleStrength(index: Int): Float = rippleStrength[index]

    fun rippleEasedProgress(index: Int): Float {
        val p = rippleProgress[index]
        if (p < 0f) return 0f
        return 1f - (1f - p).pow(EASE_OUT_POWER)
    }

    fun rippleAlphaFraction(index: Int): Float {
        val p = rippleProgress[index]
        if (p < 0f) return 0f
        val fadeIn = (p / RIPPLE_FADE_IN_FRACTION).coerceAtMost(1f)
        val fadeOut = (1f - p).pow(FADE_OUT_POWER)
        return (fadeIn * fadeOut * rippleStrength[index]).coerceIn(0f, 1f)
    }

    fun reset() {
        peakTracker = 0f
        fastEnv = 0f
        slowEnv = 0f
        coreLevel = 0f
        auraLevel = 0f
        timeSinceLastSpawnMs = INITIAL_SPAWN_READY_MS
        for (i in 0 until MAX_RIPPLES) {
            rippleProgress[i] = -1f
            rippleStrength[i] = 0f
            rippleDurationMs[i] = 0f
        }
    }

    private fun spawnRipple(strength: Float, durationMs: Float) {
        var slot = -1
        var oldestSlot = 0
        var maxProgress = -1f
        for (i in 0 until MAX_RIPPLES) {
            val p = rippleProgress[i]
            if (p < 0f) {
                slot = i
                break
            }
            if (p > maxProgress) {
                maxProgress = p
                oldestSlot = i
            }
        }
        val targetSlot = if (slot >= 0) slot else oldestSlot
        rippleProgress[targetSlot] = 0f
        rippleStrength[targetSlot] = strength
        rippleDurationMs[targetSlot] = durationMs
    }

    private fun expAlpha(dtMs: Float, tauMs: Float): Float = 1f - exp(-dtMs / tauMs)

    companion object {
        internal const val MAX_RIPPLES = 4
        private const val MAX_STEP_MS = 64f
        private const val NOISE_FLOOR = 0.012f
        private const val BASE_PEAK_PHONE = 0.22f
        private const val BASE_PEAK_TABLET = 0.14f
        private const val PEAK_ATTACK_TAU_MS = 90f
        private const val PEAK_DECAY_TAU_MS = 1_800f
        private const val SOFT_KNEE_K = 0.80f

        private const val FAST_ATTACK_TAU_MS = 24f
        private const val FAST_DECAY_TAU_MS = 95f
        private const val SLOW_ATTACK_TAU_MS = 140f
        private const val SLOW_DECAY_TAU_MS = 280f
        private const val ONSET_GAIN = 2.2f

        private const val ACCENT_MIN_ENV = 0.22f
        private const val ACCENT_MIN_ONSET = 0.14f
        private const val ACCENT_COOLDOWN_MS = 190f
        private const val SUSTAINED_MIN_ENV = 0.18f
        private const val SUSTAINED_COOLDOWN_MS = 280f
        private const val INITIAL_SPAWN_READY_MS = 1_000f
        private const val MAX_COOLDOWN_MS = 10_000f

        private const val RIPPLE_BASE_DURATION_MS = 780f
        private const val RIPPLE_SPEEDUP_MS = 160f
        private const val EASE_OUT_POWER = 2.4f
        private const val RIPPLE_FADE_IN_FRACTION = 0.10f
        private const val FADE_OUT_POWER = 1.65f
    }
}
