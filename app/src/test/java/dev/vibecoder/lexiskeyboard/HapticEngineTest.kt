package dev.vibecoder.lexiskeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HapticEngineTest {

    private class FakeBackend(
        override val hasVibrator: Boolean = true,
        var systemVibrationEnabled: Boolean = true,
    ) : HapticEngine.Backend {
        val played = mutableListOf<Pair<HapticFeedbackPreset, HapticEvent>>()

        override fun isSystemVibrationEnabled(): Boolean = systemVibrationEnabled

        override fun play(preset: HapticFeedbackPreset, event: HapticEvent) {
            played.add(preset to event)
        }
    }

    @Test
    fun offPresetAndMissingVibratorSuppressAllEvents() {
        val backend = FakeBackend(hasVibrator = true)
        val engine = HapticEngine(backend, initialPreset = HapticFeedbackPreset.OFF, clockMs = { 100L })

        HapticEvent.entries.forEach { engine.perform(it) }
        engine.preview(HapticFeedbackPreset.OFF)
        assertTrue(backend.played.isEmpty())

        // Previewing LIGHT or CRISP still plays a sample click when hardware exists
        engine.preview(HapticFeedbackPreset.LIGHT)
        engine.preview(HapticFeedbackPreset.CRISP)
        assertEquals(
            listOf(
                HapticFeedbackPreset.LIGHT to HapticEvent.KEY_TAP,
                HapticFeedbackPreset.CRISP to HapticEvent.KEY_TAP,
            ),
            backend.played,
        )

        val noMotor = FakeBackend(hasVibrator = false)
        val noMotorEngine = HapticEngine(noMotor, initialPreset = HapticFeedbackPreset.CRISP, clockMs = { 100L })
        assertFalse(noMotorEngine.hasVibrator)
        HapticEvent.entries.forEach { noMotorEngine.perform(it) }
        noMotorEngine.preview(HapticFeedbackPreset.CRISP)
        assertTrue(noMotor.played.isEmpty())
    }

    @Test
    fun rateLimitsScrubTicksAndBackspaceRepeatIndependentlyFromKeyTaps() {
        var nowMs = 1_000L
        val backend = FakeBackend(hasVibrator = true)
        val engine = HapticEngine(
            backend = backend,
            initialPreset = HapticFeedbackPreset.CRISP,
            clockMs = { nowMs },
        )

        // Rapid key taps are never throttled
        engine.perform(HapticEvent.KEY_TAP)
        nowMs += 4L
        engine.perform(HapticEvent.KEY_TAP)
        assertEquals(2, backend.played.size)

        // Scrub ticks enforce >= 14 ms spacing
        engine.perform(HapticEvent.SCRUB_TICK)
        nowMs += 8L
        engine.perform(HapticEvent.SCRUB_TICK) // dropped
        nowMs += 5L
        engine.perform(HapticEvent.SCRUB_TICK) // 13 ms total -> dropped
        nowMs += 1L
        engine.perform(HapticEvent.SCRUB_TICK) // 14 ms total -> allowed
        assertEquals(
            2,
            backend.played.count { it.second == HapticEvent.SCRUB_TICK },
        )

        // Boundary thud and picker step are not suppressed by scrub throttle
        engine.perform(HapticEvent.BOUNDARY_THUD)
        engine.perform(HapticEvent.PICKER_STEP)
        assertEquals(1, backend.played.count { it.second == HapticEvent.BOUNDARY_THUD })
        assertEquals(1, backend.played.count { it.second == HapticEvent.PICKER_STEP })

        // Backspace repeat ticks enforce >= 35 ms spacing
        engine.preset = HapticFeedbackPreset.LIGHT
        engine.perform(HapticEvent.BACKSPACE_REPEAT)
        nowMs += 20L
        engine.perform(HapticEvent.BACKSPACE_REPEAT) // dropped
        nowMs += 14L
        engine.perform(HapticEvent.BACKSPACE_REPEAT) // 34 ms total -> dropped
        nowMs += 1L
        engine.perform(HapticEvent.BACKSPACE_REPEAT) // 35 ms total -> allowed
        assertEquals(
            listOf(
                HapticFeedbackPreset.LIGHT to HapticEvent.BACKSPACE_REPEAT,
                HapticFeedbackPreset.LIGHT to HapticEvent.BACKSPACE_REPEAT,
            ),
            backend.played.filter { it.second == HapticEvent.BACKSPACE_REPEAT },
        )
    }

    @Test
    fun hapticFeedbackPresetParsesStorageWithCrispDefault() {
        assertEquals(HapticFeedbackPreset.OFF, HapticFeedbackPreset.fromStorage("OFF"))
        assertEquals(HapticFeedbackPreset.LIGHT, HapticFeedbackPreset.fromStorage("light"))
        assertEquals(HapticFeedbackPreset.CRISP, HapticFeedbackPreset.fromStorage("CRISP"))
        assertEquals(HapticFeedbackPreset.CRISP, HapticFeedbackPreset.fromStorage(null))
        assertEquals(HapticFeedbackPreset.CRISP, HapticFeedbackPreset.fromStorage("unknown"))
    }

    @Test
    fun disabledSystemVibrationSuppressesPerformAndPreviewWithoutAdvancingThrottle() {
        var nowMs = 1_000L
        val backend = FakeBackend(hasVibrator = true, systemVibrationEnabled = false)
        val engine = HapticEngine(
            backend = backend,
            initialPreset = HapticFeedbackPreset.CRISP,
            clockMs = { nowMs },
        )

        HapticEvent.entries.forEach { engine.perform(it) }
        engine.preview(HapticFeedbackPreset.LIGHT)
        engine.preview(HapticFeedbackPreset.CRISP)
        assertTrue(backend.played.isEmpty())

        // Re-enabling system vibration immediately allows events at the same timestamp
        backend.systemVibrationEnabled = true
        engine.perform(HapticEvent.SCRUB_TICK)
        engine.perform(HapticEvent.BACKSPACE_REPEAT)
        engine.preview(HapticFeedbackPreset.CRISP)
        assertEquals(
            listOf(
                HapticFeedbackPreset.CRISP to HapticEvent.SCRUB_TICK,
                HapticFeedbackPreset.CRISP to HapticEvent.BACKSPACE_REPEAT,
                HapticFeedbackPreset.CRISP to HapticEvent.KEY_TAP,
            ),
            backend.played,
        )
    }

    @Test
    fun systemVibrationPolicyRespectsGlobalTouchAndKeyboardToggles() {
        fun eval(values: Map<String, Int>): Boolean =
            HapticEngine.isSystemVibrationEnabled { key, defaultValue -> values[key] ?: defaultValue }

        // Absent keys default to enabled
        assertTrue(eval(emptyMap()))
        assertTrue(
            eval(
                mapOf(
                    HapticEngine.SETTING_VIBRATE_ON to 1,
                    HapticEngine.SETTING_HAPTIC_FEEDBACK_ENABLED to 1,
                    HapticEngine.SETTING_KEYBOARD_VIBRATION_ENABLED to 1,
                ),
            ),
        )
        assertFalse(eval(mapOf(HapticEngine.SETTING_VIBRATE_ON to 0)))
        assertFalse(eval(mapOf(HapticEngine.SETTING_HAPTIC_FEEDBACK_ENABLED to 0)))
        assertFalse(eval(mapOf(HapticEngine.SETTING_KEYBOARD_VIBRATION_ENABLED to 0)))
    }
}
