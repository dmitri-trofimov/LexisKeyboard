package dev.vibecoder.lexiskeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class InlineAutofillTest {

    @Test
    fun negotiatesUiVersionV1OnlyWhenAdvertised() {
        assertFalse(InlineAutofillController.supportsVersionV1(null))
        assertFalse(InlineAutofillController.supportsVersionV1(emptyList()))
        assertFalse(
            InlineAutofillController.supportsVersionV1(
                listOf("androidx.autofill.inline.ui.version:v2"),
            ),
        )
        assertTrue(
            InlineAutofillController.supportsVersionV1(
                listOf(
                    "androidx.autofill.inline.ui.version:v2",
                    InlineAutofillController.INLINE_UI_VERSION_1,
                ),
            ),
        )
    }

    @Test
    fun computesTopBarAutofillStripAndChipBoundsNextToRightCapsule() {
        val density = 2.625f
        val widthPx = 1080f

        val autofillStrip = LayoutEngine.computeTopBarAutofillStrip(
            totalWidthPx = widthPx,
            density = density,
        )

        // Autofill strip spans from left edge margin up to the collapsed right-anchored ( ‹ ) capsule
        val expectedLeft = Theme.TOP_BAR_EDGE_MARGIN_DP * density
        val expectedRight = widthPx -
            (Theme.TOP_BAR_EDGE_MARGIN_DP + Theme.TOP_BAR_CAPSULE_TOGGLE_WIDTH_DP + 6f) * density
        assertEquals(expectedLeft, autofillStrip.left, 0.01f)
        assertEquals(expectedRight, autofillStrip.right, 0.01f)
        assertTrue(autofillStrip.width > 340f * density)

        val bounds = InlineAutofillController.computeChipBounds(autofillStrip.width, density)
        val expectedPillH = (Theme.TOP_BAR_PILL_HEIGHT_DP * density).roundToInt()
        assertEquals(expectedPillH, bounds.heightPx)
        assertEquals(expectedPillH, bounds.minWidthPx)
        assertEquals((autofillStrip.width - 8f * density).roundToInt(), bounds.maxWidthPx)
        assertTrue(bounds.maxWidthPx > bounds.minWidthPx)

        // Very narrow container still guarantees valid min <= max bounds
        val tinyBounds = InlineAutofillController.computeChipBounds(10f, density)
        assertTrue(tinyBounds.maxWidthPx >= tinyBounds.minWidthPx)
    }

    @Test
    fun computesSurfaceHorizontalClipBoundsAcrossScrollPositions() {
        // Chip at [100, 350] (width 250) inside a 700 px viewport
        val full = InlineAutofillController.computeHorizontalClip(
            childLeftPx = 100,
            childWidthPx = 250,
            scrollXPx = 0,
            viewportWidthPx = 700,
        )
        assertTrue(full.visible)
        assertEquals(0, full.clipLeftPx)
        assertEquals(250, full.clipRightPx)

        // Scrolled 180 px right -> left 80 px of chip clipped so it never overlaps Settings icon
        val leftClipped = InlineAutofillController.computeHorizontalClip(
            childLeftPx = 100,
            childWidthPx = 250,
            scrollXPx = 180,
            viewportWidthPx = 700,
        )
        assertTrue(leftClipped.visible)
        assertEquals(80, leftClipped.clipLeftPx)
        assertEquals(250, leftClipped.clipRightPx)

        // Chip near right edge [600, 850] at scrollX=0 -> right 150 px clipped before Clipboard/Mic icons
        val rightClipped = InlineAutofillController.computeHorizontalClip(
            childLeftPx = 600,
            childWidthPx = 250,
            scrollXPx = 0,
            viewportWidthPx = 700,
        )
        assertTrue(rightClipped.visible)
        assertEquals(0, rightClipped.clipLeftPx)
        assertEquals(100, rightClipped.clipRightPx)

        // Completely scrolled off left edge -> hidden with empty clip
        val offLeft = InlineAutofillController.computeHorizontalClip(
            childLeftPx = 100,
            childWidthPx = 250,
            scrollXPx = 350,
            viewportWidthPx = 700,
        )
        assertFalse(offLeft.visible)
        assertEquals(0, offLeft.clipLeftPx)
        assertEquals(0, offLeft.clipRightPx)

        // Completely off right edge -> hidden with empty clip
        val offRight = InlineAutofillController.computeHorizontalClip(
            childLeftPx = 750,
            childWidthPx = 200,
            scrollXPx = 0,
            viewportWidthPx = 700,
        )
        assertFalse(offRight.visible)
    }

    @Test
    fun coordinatesGenerationRacesPanelExclusivityAndQuickPasteCoexistence() {
        var now = 1_000L
        val state = KeyboardState(clockMs = { now })
        val clipboard = ClipboardController(clockMs = { now })
        val autofill = InlineAutofillController()

        // Fresh clip activates standalone Quick-Paste while no inline autofill exists
        clipboard.onTextSystemClip("OTP-482910", clipTimestampMs = 1_000L, isChangeEvent = true)
        assertTrue(clipboard.isQuickPasteVisible())
        assertFalse(autofill.isStripVisible(state.voiceUiState.visible, state.clipboardPanelVisible))

        // Start async inflation gen 1, then immediately start gen 2 before gen 1 finishes
        val gen1 = autofill.nextGeneration()
        val gen2 = autofill.nextGeneration()
        assertFalse(autofill.onSuggestionsReady(gen1, count = 2))
        assertFalse(autofill.hasSuggestions)

        // Gen 2 completes -> inline autofill strip becomes active alongside unconsumed Quick-Paste
        assertTrue(autofill.onSuggestionsReady(gen2, count = 2))
        assertTrue(autofill.hasSuggestions)
        assertTrue(autofill.isStripVisible(state.voiceUiState.visible, state.clipboardPanelVisible))
        assertTrue(clipboard.isQuickPasteVisible())

        // Opening Clipboard History or Templates hides inline strip temporarily; closing restores it on same field
        state.toggleClipboardPanel()
        assertFalse(autofill.isStripVisible(state.voiceUiState.visible, state.clipboardPanelVisible, state.templatesPanelVisible))
        state.hideClipboardPanel()
        assertTrue(autofill.isStripVisible(state.voiceUiState.visible, state.clipboardPanelVisible, state.templatesPanelVisible))

        state.toggleTemplatesPanel()
        assertFalse(autofill.isStripVisible(state.voiceUiState.visible, state.clipboardPanelVisible, state.templatesPanelVisible))
        state.hideTemplatesPanel()
        assertTrue(autofill.isStripVisible(state.voiceUiState.visible, state.clipboardPanelVisible, state.templatesPanelVisible))

        // Entering Voice Dictation hides inline strip; finishing voice restores it
        state.updateVoiceUiState(visible = true, phase = VoicePhase.LISTENING)
        assertFalse(autofill.isStripVisible(state.voiceUiState.visible, state.clipboardPanelVisible))
        state.hideVoicePanel()
        assertTrue(autofill.isStripVisible(state.voiceUiState.visible, state.clipboardPanelVisible))

        // Expanding the right tools capsule hides inline autofill temporarily; collapsing restores it
        state.toggleToolbarExpanded(hasInlineAutofill = autofill.hasSuggestions)
        assertTrue(state.toolbarExpanded)
        assertFalse(
            autofill.isStripVisible(
                state.voiceUiState.visible,
                state.clipboardPanelVisible,
                toolbarExpanded = state.toolbarExpanded,
            ),
        )
        state.collapseToolbar()
        assertTrue(
            autofill.isStripVisible(
                state.voiceUiState.visible,
                state.clipboardPanelVisible,
                toolbarExpanded = state.toolbarExpanded,
            ),
        )

        // System clears inline suggestions after typing/selection -> standalone Quick-Paste remains available
        autofill.clear()
        assertFalse(autofill.hasSuggestions)
        assertFalse(autofill.isStripVisible(state.voiceUiState.visible, state.clipboardPanelVisible))
        assertTrue(clipboard.isQuickPasteVisible())

        // Pinned action docking: docks separately only when unpinned credential chips also exist
        assertTrue(InlineAutofillController.shouldDockPinnedSeparately(unpinnedCount = 2, pinnedCount = 1))
        assertFalse(InlineAutofillController.shouldDockPinnedSeparately(unpinnedCount = 0, pinnedCount = 1))
        assertFalse(InlineAutofillController.shouldDockPinnedSeparately(unpinnedCount = 2, pinnedCount = 0))

        // Active selection actions hide inline autofill surfaces cleanly
        assertFalse(
            autofill.isStripVisible(
                voicePanelVisible = false,
                clipboardPanelVisible = false,
                wordSuggestionsVisible = false,
                selectionActionsVisible = true,
            ),
        )
    }
}
