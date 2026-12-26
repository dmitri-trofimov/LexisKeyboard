package dev.vibecoder.lexiskeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardControllerTest {

    @Test
    fun freshTextClipShowsQuickPasteUntilThreeMinuteTtlAndStaysInHistory() {
        var now = 10_000L
        val controller = ClipboardController(clockMs = { now })

        assertFalse(controller.isQuickPasteVisible())
        assertTrue(controller.entries.isEmpty())

        controller.onTextSystemClip(
            rawText = "https://example.com/invite",
            clipTimestampMs = 10_000L,
            isChangeEvent = true,
        )

        assertTrue(controller.isQuickPasteVisible())
        assertEquals(Theme.QUICK_PASTE_TTL_MS, controller.remainingQuickPasteMs())
        assertEquals(listOf("https://example.com/invite"), controller.entries.map { it.text })

        // Just before 3-minute expiry -> still visible
        now = 10_000L + Theme.QUICK_PASTE_TTL_MS
        assertTrue(controller.isQuickPasteVisible())
        assertEquals(0L, controller.remainingQuickPasteMs())

        // 1 ms past 3-minute TTL -> quick paste hides, history entry remains available
        now = 10_000L + Theme.QUICK_PASTE_TTL_MS + 1L
        assertFalse(controller.isQuickPasteVisible())
        assertEquals(listOf("https://example.com/invite"), controller.entries.map { it.text })
    }

    @Test
    fun consumingQuickPasteHidesPillDoesNotResurrectOnPassiveSyncAndRecopyBumpsToTop() {
        var now = 5_000L
        val controller = ClipboardController(clockMs = { now })

        controller.onTextSystemClip("first", clipTimestampMs = 5_000L, isChangeEvent = true)
        val firstId = controller.entries.single().id

        now = 6_000L
        controller.onTextSystemClip("second", clipTimestampMs = 6_000L, isChangeEvent = true)
        assertEquals(listOf("second", "first"), controller.entries.map { it.text })
        assertTrue(controller.isQuickPasteVisible())

        // User taps the compact Paste button once -> pill hides immediately
        controller.consumeQuickPaste()
        assertFalse(controller.isQuickPasteVisible())

        // Switching input fields triggers passive sync with the same system timestamp -> stays hidden
        assertFalse(controller.shouldInspectPassiveTextClip(6_000L))
        controller.onTextSystemClip("second", clipTimestampMs = 6_000L, isChangeEvent = false)
        assertFalse(controller.isQuickPasteVisible())

        // User explicitly copies "first" again -> bumped to index 0 with preserved id, pill reappears
        now = 7_500L
        controller.onTextSystemClip("first", clipTimestampMs = 7_500L, isChangeEvent = true)
        assertTrue(controller.isQuickPasteVisible())
        assertEquals(listOf("first", "second"), controller.entries.map { it.text })
        assertEquals(firstId, controller.entries.first().id)
    }

    @Test
    fun sensitiveClipEnablesQuickPasteWithoutRecordingIntoHistory() {
        var now = 20_000L
        val controller = ClipboardController(clockMs = { now })

        controller.onTextSystemClip("public snippet", clipTimestampMs = 20_000L, isChangeEvent = true)
        controller.consumeQuickPaste()
        assertFalse(controller.isQuickPasteVisible())

        // Password copied with EXTRA_IS_SENSITIVE
        now = 25_000L
        controller.onSensitiveSystemClip(clipTimestampMs = 25_000L, isChangeEvent = true)

        assertTrue(controller.isQuickPasteVisible())
        assertEquals(listOf("public snippet"), controller.entries.map { it.text })

        controller.consumeQuickPaste()
        assertFalse(controller.isQuickPasteVisible())

        // Passive sync of the same sensitive clip does not re-trigger quick paste
        controller.onSensitiveSystemClip(clipTimestampMs = 25_000L, isChangeEvent = false)
        assertFalse(controller.isQuickPasteVisible())
    }

    @Test
    fun staleClipOnColdStartSeedsHistoryWithoutShowingQuickPaste() {
        val now = 600_000L
        val controller = ClipboardController(clockMs = { now })

        // Clip was copied 8 minutes ago (> 3 min TTL)
        controller.onTextSystemClip(
            rawText = "copied earlier today",
            clipTimestampMs = 120_000L,
            isChangeEvent = false,
        )

        assertFalse(controller.isQuickPasteVisible())
        assertEquals(listOf("copied earlier today"), controller.entries.map { it.text })
    }

    @Test
    fun enforcesHistoryCapacityLengthLimitDeletionAndClearWithoutZombieReingest() {
        var now = 1_000L
        val controller = ClipboardController(clockMs = { now })

        for (i in 1..12) {
            now += 100L
            controller.onTextSystemClip("item-$i", clipTimestampMs = now, isChangeEvent = true)
        }
        assertEquals(10, controller.entries.size)
        assertEquals("item-12", controller.entries.first().text)
        assertEquals("item-3", controller.entries.last().text)

        // Long text is capped to MAX_ENTRY_CHARS
        now += 100L
        val huge = "x".repeat(ClipboardController.MAX_ENTRY_CHARS + 500)
        controller.onTextSystemClip(huge, clipTimestampMs = now, isChangeEvent = true)
        assertEquals(ClipboardController.MAX_ENTRY_CHARS, controller.entries.first().text.length)
        assertTrue(controller.isQuickPasteVisible())

        // Deleting the active top item also dismisses quick paste and prevents passive re-ingestion
        val topId = controller.entries.first().id
        assertTrue(controller.removeEntry(topId))
        assertFalse(controller.isQuickPasteVisible())
        assertEquals(9, controller.entries.size)
        controller.onTextSystemClip(huge, clipTimestampMs = now, isChangeEvent = false)
        assertEquals(9, controller.entries.size)

        // Pasting the active clip from history dismisses quick paste
        now += 100L
        controller.onTextSystemClip("fresh", clipTimestampMs = now, isChangeEvent = true)
        assertTrue(controller.isQuickPasteVisible())
        controller.onHistoryEntryPasted("fresh")
        assertFalse(controller.isQuickPasteVisible())

        // Clearing history wipes all entries and hides quick paste; system clipboard clear keeps prior history
        now += 100L
        controller.onTextSystemClip("keep-in-ram", clipTimestampMs = now, isChangeEvent = true)
        controller.onSystemClipboardCleared()
        assertFalse(controller.isQuickPasteVisible())
        assertTrue(controller.entries.any { it.text == "keep-in-ram" })

        controller.clearHistory()
        assertTrue(controller.entries.isEmpty())
        assertFalse(controller.isQuickPasteVisible())
    }
}
