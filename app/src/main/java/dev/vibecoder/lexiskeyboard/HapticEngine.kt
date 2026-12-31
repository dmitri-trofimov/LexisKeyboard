package dev.vibecoder.lexiskeyboard

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings

enum class HapticEvent {
    KEY_TAP,
    MODIFIER_TAP,
    LONG_PRESS,
    PICKER_STEP,
    SCRUB_TICK,
    BOUNDARY_THUD,
    BACKSPACE_REPEAT,
}

/**
 * Pure-SDK mechanical haptic engine for the IME and Settings preview.
 *
 * Precomputes and caches all [VibrationEffect] waveforms and hardware attributes once at
 * initialization so typing hot paths perform zero allocations. Uses calibrated short-duration
 * amplitude-controlled waveforms on LRA devices (`hasAmplitudeControl`) for crisp, unmistakably
 * distinct key/modifier/detent/wall-stop feel, and predefined / default-amplitude fallbacks on
 * fixed-amplitude motors.
 */
class HapticEngine(
    private val backend: Backend,
    initialPreset: HapticFeedbackPreset = HapticFeedbackPreset.CRISP,
    private val clockMs: () -> Long = SystemClock::uptimeMillis,
) {
    interface Backend {
        val hasVibrator: Boolean
        fun isSystemVibrationEnabled(): Boolean = true
        fun play(preset: HapticFeedbackPreset, event: HapticEvent)
    }

    @Volatile
    var preset: HapticFeedbackPreset = initialPreset

    private var lastScrubTickMs: Long = Long.MIN_VALUE
    private var lastBackspaceRepeatMs: Long = Long.MIN_VALUE

    val hasVibrator: Boolean
        get() = backend.hasVibrator

    fun perform(event: HapticEvent) {
        val activePreset = preset
        if (activePreset == HapticFeedbackPreset.OFF ||
            !backend.hasVibrator ||
            !backend.isSystemVibrationEnabled()
        ) {
            return
        }

        val now = clockMs()
        when (event) {
            HapticEvent.SCRUB_TICK -> {
                if (lastScrubTickMs != Long.MIN_VALUE && (now - lastScrubTickMs) < SCRUB_TICK_MIN_INTERVAL_MS) {
                    return
                }
                lastScrubTickMs = now
            }
            HapticEvent.BACKSPACE_REPEAT -> {
                if (lastBackspaceRepeatMs != Long.MIN_VALUE &&
                    (now - lastBackspaceRepeatMs) < BACKSPACE_REPEAT_MIN_INTERVAL_MS
                ) {
                    return
                }
                lastBackspaceRepeatMs = now
            }
            else -> Unit
        }
        backend.play(activePreset, event)
    }

    /** Plays a live sample click for [samplePreset] (used in Settings on preset selection). */
    fun preview(samplePreset: HapticFeedbackPreset) {
        if (samplePreset == HapticFeedbackPreset.OFF ||
            !backend.hasVibrator ||
            !backend.isSystemVibrationEnabled()
        ) {
            return
        }
        backend.play(samplePreset, HapticEvent.KEY_TAP)
    }

    companion object {
        const val SCRUB_TICK_MIN_INTERVAL_MS: Long = 14L
        const val BACKSPACE_REPEAT_MIN_INTERVAL_MS: Long = 35L
        internal const val SETTING_VIBRATE_ON: String = "vibrate_on"
        internal const val SETTING_HAPTIC_FEEDBACK_ENABLED: String = "haptic_feedback_enabled"
        internal const val SETTING_KEYBOARD_VIBRATION_ENABLED: String = "keyboard_vibration_enabled"

        internal fun isSystemVibrationEnabled(readSystemInt: (String, Int) -> Int): Boolean {
            if (readSystemInt(SETTING_VIBRATE_ON, 1) == 0) return false
            if (readSystemInt(SETTING_HAPTIC_FEEDBACK_ENABLED, 1) == 0) return false
            if (readSystemInt(SETTING_KEYBOARD_VIBRATION_ENABLED, 1) == 0) return false
            return true
        }

        val NO_OP_BACKEND: Backend = object : Backend {
            override val hasVibrator: Boolean = false
            override fun play(preset: HapticFeedbackPreset, event: HapticEvent) = Unit
        }

        fun create(
            context: Context,
            initialPreset: HapticFeedbackPreset = KeyboardSettings.getHapticFeedbackPreset(context),
        ): HapticEngine = HapticEngine(
            backend = AndroidBackend(context.applicationContext),
            initialPreset = initialPreset,
        )

        fun hasVibrator(context: Context): Boolean = resolveVibrator(context)?.let {
            runCatching { it.hasVibrator() }.getOrDefault(false)
        } ?: false

        private fun resolveVibrator(context: Context): Vibrator? = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                manager?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        }.getOrNull()
    }

    private class AndroidBackend(context: Context) : Backend {
        private val contentResolver = context.contentResolver
        private val vibrator: Vibrator? = resolveVibrator(context)
        override val hasVibrator: Boolean =
            runCatching { vibrator?.hasVibrator() == true }.getOrDefault(false)

        override fun isSystemVibrationEnabled(): Boolean =
            isSystemVibrationEnabled { key, defaultValue ->
                runCatching { Settings.System.getInt(contentResolver, key, defaultValue) }
                    .getOrDefault(defaultValue)
            }

        private val touchAttributes: VibrationAttributes? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_TOUCH)
                    .build()
            } else {
                null
            }

        @Suppress("DEPRECATION")
        private val legacyAudioAttributes: AudioAttributes? =
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            } else {
                null
            }

        private val lightEffects: Array<VibrationEffect?>
        private val crispEffects: Array<VibrationEffect?>

        init {
            val hasAmp = hasVibrator && runCatching { vibrator?.hasAmplitudeControl() == true }.getOrDefault(false)
            val events = HapticEvent.entries
            lightEffects = Array(events.size) { idx ->
                if (!hasVibrator) null else buildEffect(HapticFeedbackPreset.LIGHT, events[idx], hasAmp)
            }
            crispEffects = Array(events.size) { idx ->
                if (!hasVibrator) null else buildEffect(HapticFeedbackPreset.CRISP, events[idx], hasAmp)
            }
        }

        override fun play(preset: HapticFeedbackPreset, event: HapticEvent) {
            val vib = vibrator ?: return
            if (!hasVibrator) return
            val effect = when (preset) {
                HapticFeedbackPreset.OFF -> return
                HapticFeedbackPreset.LIGHT -> lightEffects[event.ordinal]
                HapticFeedbackPreset.CRISP -> crispEffects[event.ordinal]
            } ?: return

            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val attrs = touchAttributes
                    if (attrs != null) {
                        vib.vibrate(effect, attrs)
                    } else {
                        vib.vibrate(effect)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val attrs = legacyAudioAttributes
                    if (attrs != null) {
                        @Suppress("DEPRECATION")
                        vib.vibrate(effect, attrs)
                    } else {
                        @Suppress("DEPRECATION")
                        vib.vibrate(effect)
                    }
                }
            }
        }

        private fun predefined(effectId: Int): VibrationEffect? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
            return runCatching { VibrationEffect.createPredefined(effectId) }.getOrNull()
        }

        private fun buildEffect(
            preset: HapticFeedbackPreset,
            event: HapticEvent,
            hasAmplitudeControl: Boolean,
        ): VibrationEffect? {
            val isCrisp = preset == HapticFeedbackPreset.CRISP
            if (hasAmplitudeControl) {
                return when (event) {
                    HapticEvent.KEY_TAP -> if (isCrisp) {
                        VibrationEffect.createOneShot(8L, 140)
                    } else {
                        VibrationEffect.createOneShot(6L, 94)
                    }
                    HapticEvent.MODIFIER_TAP -> if (isCrisp) {
                        VibrationEffect.createOneShot(10L, 168)
                    } else {
                        VibrationEffect.createOneShot(7L, 115)
                    }
                    HapticEvent.LONG_PRESS -> if (isCrisp) {
                        VibrationEffect.createWaveform(
                            longArrayOf(0L, 10L, 16L, 8L),
                            intArrayOf(0, 170, 0, 132),
                            -1,
                        )
                    } else {
                        VibrationEffect.createOneShot(10L, 128)
                    }
                    HapticEvent.PICKER_STEP -> if (isCrisp) {
                        VibrationEffect.createOneShot(7L, 115)
                    } else {
                        VibrationEffect.createOneShot(5L, 80)
                    }
                    HapticEvent.SCRUB_TICK -> if (isCrisp) {
                        VibrationEffect.createOneShot(7L, 120)
                    } else {
                        VibrationEffect.createOneShot(5L, 80)
                    }
                    HapticEvent.BOUNDARY_THUD -> if (isCrisp) {
                        VibrationEffect.createOneShot(15L, 178)
                    } else {
                        VibrationEffect.createOneShot(11L, 128)
                    }
                    HapticEvent.BACKSPACE_REPEAT -> if (isCrisp) {
                        VibrationEffect.createOneShot(6L, 106)
                    } else {
                        VibrationEffect.createOneShot(5L, 72)
                    }
                }
            }

            // Fixed-amplitude / ERM fallback (e.g. tablets without amplitude control)
            return when (event) {
                HapticEvent.KEY_TAP -> if (isCrisp) {
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) predefined(VibrationEffect.EFFECT_CLICK) else null)
                        ?: VibrationEffect.createOneShot(18L, VibrationEffect.DEFAULT_AMPLITUDE)
                } else {
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) predefined(VibrationEffect.EFFECT_TICK) else null)
                        ?: VibrationEffect.createOneShot(12L, VibrationEffect.DEFAULT_AMPLITUDE)
                }
                HapticEvent.MODIFIER_TAP -> if (isCrisp) {
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) predefined(VibrationEffect.EFFECT_HEAVY_CLICK) else null)
                        ?: VibrationEffect.createOneShot(24L, VibrationEffect.DEFAULT_AMPLITUDE)
                } else {
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) predefined(VibrationEffect.EFFECT_CLICK) else null)
                        ?: VibrationEffect.createOneShot(16L, VibrationEffect.DEFAULT_AMPLITUDE)
                }
                HapticEvent.LONG_PRESS -> if (isCrisp) {
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) predefined(VibrationEffect.EFFECT_HEAVY_CLICK) else null)
                        ?: VibrationEffect.createOneShot(30L, VibrationEffect.DEFAULT_AMPLITUDE)
                } else {
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) predefined(VibrationEffect.EFFECT_CLICK) else null)
                        ?: VibrationEffect.createOneShot(20L, VibrationEffect.DEFAULT_AMPLITUDE)
                }
                HapticEvent.PICKER_STEP, HapticEvent.SCRUB_TICK -> if (isCrisp) {
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) predefined(VibrationEffect.EFFECT_CLICK) else null)
                        ?: VibrationEffect.createOneShot(12L, VibrationEffect.DEFAULT_AMPLITUDE)
                } else {
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) predefined(VibrationEffect.EFFECT_TICK) else null)
                        ?: VibrationEffect.createOneShot(9L, VibrationEffect.DEFAULT_AMPLITUDE)
                }
                HapticEvent.BOUNDARY_THUD -> if (isCrisp) {
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) predefined(VibrationEffect.EFFECT_HEAVY_CLICK) else null)
                } else {
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) predefined(VibrationEffect.EFFECT_CLICK) else null)
                }
                HapticEvent.BACKSPACE_REPEAT -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    predefined(VibrationEffect.EFFECT_TICK)
                } else {
                    null
                }
            }
        }
    }
}
