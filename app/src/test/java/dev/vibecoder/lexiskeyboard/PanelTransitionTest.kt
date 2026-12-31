package dev.vibecoder.lexiskeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelTransitionTest {

    @Test
    fun keyboardStateActivePanelFollowsPriorityOrder() {
        val state = KeyboardState()
        assertEquals(ImePanel.KEYPAD, state.activePanel)

        state.toggleClipboardPanel()
        assertEquals(ImePanel.CLIPBOARD, state.activePanel)

        state.toggleTemplatesPanel()
        assertEquals(ImePanel.TEMPLATES, state.activePanel)

        state.updateVoiceUiState(visible = true, phase = VoicePhase.LISTENING)
        assertEquals(ImePanel.VOICE, state.activePanel)

        state.hideVoicePanel()
        assertEquals(ImePanel.KEYPAD, state.activePanel)
    }

    @Test
    fun animatedTransitionCrossfadesBodyAndVoiceScopeCorrectly() {
        val transition = PanelTransitionState(ImePanel.KEYPAD)
        assertFalse(transition.isTransitioning)
        assertEquals(255, transition.incomingAlpha)
        assertEquals(0, transition.outgoingAlpha)

        assertTrue(transition.transitionTo(ImePanel.CLIPBOARD, animate = true))
        assertTrue(transition.isTransitioning)
        assertFalse(transition.involvesVoice)
        assertEquals(ImePanel.CLIPBOARD, transition.current)
        assertEquals(ImePanel.KEYPAD, transition.outgoing)
        assertEquals(0, transition.incomingAlpha)
        assertEquals(255, transition.outgoingAlpha)
        assertEquals(260L, transition.remainingDurationMs(260L))

        // Fade-through midpoint: outgoing already faded out (at 40%), incoming smoothly rising
        transition.onProgress(0.2f)
        assertEquals(128, transition.outgoingAlpha)
        assertEquals(0, transition.incomingAlpha)

        transition.onProgress(0.4f)
        assertEquals(0, transition.outgoingAlpha)
        assertTrue(transition.incomingAlpha in 100..160)

        transition.onProgress(1f)
        assertFalse(transition.isTransitioning)
        assertNull(transition.outgoing)
        assertEquals(255, transition.incomingAlpha)
        assertEquals(0, transition.outgoingAlpha)

        assertTrue(transition.transitionTo(ImePanel.VOICE, animate = true))
        assertTrue(transition.involvesVoice)
        transition.onProgress(1f)

        assertTrue(transition.transitionTo(ImePanel.KEYPAD, animate = true))
        assertTrue(transition.involvesVoice)
    }

    @Test
    fun redundantTransitionToSameTargetDoesNotRestartRunningAnimation() {
        val transition = PanelTransitionState(ImePanel.KEYPAD)
        assertTrue(transition.transitionTo(ImePanel.VOICE, animate = true))
        transition.onProgress(0.4f)

        assertFalse(transition.transitionTo(ImePanel.VOICE, animate = true))
        assertTrue(transition.isTransitioning)
        assertEquals(0.4f, transition.progress, 0.0001f)
        assertEquals(ImePanel.KEYPAD, transition.outgoing)
    }

    @Test
    fun midFlightReversalScalesRemainingDuration() {
        val transition = PanelTransitionState(ImePanel.KEYPAD)
        assertTrue(transition.transitionTo(ImePanel.CLIPBOARD, animate = true))
        transition.onProgress(0.25f)

        assertTrue(transition.transitionTo(ImePanel.KEYPAD, animate = true))
        assertEquals(ImePanel.KEYPAD, transition.current)
        assertEquals(ImePanel.CLIPBOARD, transition.outgoing)
        assertEquals(0.75f, transition.progress, 0.0001f)
        assertEquals(65L, transition.remainingDurationMs(260L))
    }

    @Test
    fun immediateReversalBeforeFirstFrameSnapsWithoutAnimation() {
        val transition = PanelTransitionState(ImePanel.KEYPAD)
        assertTrue(transition.transitionTo(ImePanel.CLIPBOARD, animate = true))

        assertFalse(transition.transitionTo(ImePanel.KEYPAD, animate = true))
        assertFalse(transition.isTransitioning)
        assertEquals(ImePanel.KEYPAD, transition.current)
        assertNull(transition.outgoing)
        assertEquals(1f, transition.progress, 0.0001f)
    }

    @Test
    fun midFlightRedirectToThirdPanelUsesVisuallyDominantOutgoing() {
        val early = PanelTransitionState(ImePanel.KEYPAD)
        assertTrue(early.transitionTo(ImePanel.CLIPBOARD, animate = true))
        early.onProgress(0.2f)
        assertTrue(early.transitionTo(ImePanel.TEMPLATES, animate = true))
        assertEquals(ImePanel.TEMPLATES, early.current)
        assertEquals(ImePanel.KEYPAD, early.outgoing)
        assertEquals(0f, early.progress, 0.0001f)

        val late = PanelTransitionState(ImePanel.KEYPAD)
        assertTrue(late.transitionTo(ImePanel.CLIPBOARD, animate = true))
        late.onProgress(0.7f)
        assertTrue(late.transitionTo(ImePanel.TEMPLATES, animate = true))
        assertEquals(ImePanel.TEMPLATES, late.current)
        assertEquals(ImePanel.CLIPBOARD, late.outgoing)
        assertEquals(0f, late.progress, 0.0001f)
    }

    @Test
    fun nonAnimatedTransitionAndSnapCancelActiveTransitionImmediately() {
        val transition = PanelTransitionState(ImePanel.KEYPAD)
        assertTrue(transition.transitionTo(ImePanel.CLIPBOARD, animate = true))
        transition.onProgress(0.5f)

        assertFalse(transition.transitionTo(ImePanel.CLIPBOARD, animate = false))
        assertFalse(transition.isTransitioning)
        assertNull(transition.outgoing)
        assertEquals(1f, transition.progress, 0.0001f)

        assertTrue(transition.transitionTo(ImePanel.VOICE, animate = true))
        transition.onProgress(0.3f)
        transition.snapTo(ImePanel.KEYPAD)
        assertFalse(transition.isTransitioning)
        assertEquals(ImePanel.KEYPAD, transition.current)
        assertNull(transition.outgoing)
        assertEquals(1f, transition.progress, 0.0001f)
    }
}
