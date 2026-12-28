package dev.vibecoder.lexiskeyboard

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputControllerTest {

    private class FakeSwipeTarget(
        initialText: String,
        initialCursor: Int = initialText.length,
        private val initialSelStart: Int = initialCursor,
        private val supportCursorResolution: Boolean = true,
        private val honorSetSelection: Boolean = true,
    ) : InputController.BackspaceSwipeTarget {
        val text = StringBuilder(initialText)
        var selStart: Int = initialSelStart
        var selEnd: Int = initialCursor
        var setSelectionCalls: Int = 0
        var commitEmptyCalls: Int = 0
        var deleteSurroundingCalls: Int = 0

        override fun selectedText(): CharSequence? =
            if (selStart < selEnd) text.substring(selStart, selEnd) else ""

        override fun textBeforeCursor(maxChars: Int): CharSequence {
            val start = (selStart - maxChars).coerceAtLeast(0)
            return text.substring(start, selStart)
        }

        override fun resolveCursorPosition(): Int =
            if (supportCursorResolution && selStart == selEnd) selEnd else -1

        override fun setSelection(start: Int, end: Int): Boolean {
            setSelectionCalls++
            if (!honorSetSelection) return false
            selStart = start.coerceIn(0, text.length)
            selEnd = end.coerceIn(selStart, text.length)
            return true
        }

        override fun commitEmptyToDeleteSelection() {
            commitEmptyCalls++
            if (selStart < selEnd) {
                text.delete(selStart, selEnd)
                selEnd = selStart
            }
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
            deleteSurroundingCalls++
            val delStart = (selStart - beforeLength).coerceAtLeast(0)
            text.delete(delStart, selStart)
            selStart = delStart
            selEnd = delStart
        }

        override fun beginBatchEdit() = Unit
        override fun endBatchEdit() = Unit
    }

    @Test
    fun computeDeleteLengthHandlesAsciiCyrillicAndSurrogatePairs() {
        assertEquals(0, InputController.computeDeleteLength(null))
        assertEquals(0, InputController.computeDeleteLength(""))
        assertEquals(1, InputController.computeDeleteLength("hello"))
        assertEquals(1, InputController.computeDeleteLength("приветё"))
        // Single surrogate-pair emoji (2 UTF-16 code units)
        assertEquals(2, InputController.computeDeleteLength("hi 😀"))
        // ZWJ family emoji cluster deleted as one unit
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        assertEquals(family.length, InputController.computeDeleteLength("ok $family"))
    }

    @Test
    fun computeMultiDeleteLengthRespectsGraphemeAndEmojiBoundaries() {
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        assertEquals(2, InputController.computeMultiDeleteLength("hello", 2))
        assertEquals(2 + family.length, InputController.computeMultiDeleteLength("ok 😀$family", 2))
        assertEquals(5, InputController.computeMultiDeleteLength("hello", 10))
        assertEquals(0, InputController.computeMultiDeleteLength("", 2))
    }

    @Test
    fun computeBackspaceRepeatStepAcceleratesMonotonically() {
        val s1 = InputController.computeBackspaceRepeatStep(1)
        val s8 = InputController.computeBackspaceRepeatStep(8)
        val s12 = InputController.computeBackspaceRepeatStep(12)
        val s25 = InputController.computeBackspaceRepeatStep(25)
        val s35 = InputController.computeBackspaceRepeatStep(35)

        assertEquals(Theme.BACKSPACE_REPEAT_INTERVAL_MS, s1.delayMs)
        assertEquals(1, s1.graphemeCount)
        assertEquals(s1, s8)
        assertTrue(s12.delayMs < s8.delayMs)
        assertEquals(1, s12.graphemeCount)
        assertTrue(s25.delayMs < s12.delayMs)
        assertEquals(1, s25.graphemeCount)
        assertTrue(s35.delayMs <= s25.delayMs)
        assertEquals(2, s35.graphemeCount)
    }

    @Test
    fun computeWordDeletionOffsetsCoversSpacesPunctuationNewlinesAndEmojis() {
        assertArrayEquals(intArrayOf(0), InputController.computeWordDeletionOffsets(null))
        assertArrayEquals(intArrayOf(0), InputController.computeWordDeletionOffsets(""))

        // No trailing space: step 1 deletes "world" leaving "Hello ", step 2 deletes "Hello world"
        assertArrayEquals(
            intArrayOf(0, 5, 11),
            InputController.computeWordDeletionOffsets("Hello world"),
        )
        // With trailing space: step 1 deletes "world " leaving "Hello ", step 2 deletes all
        assertArrayEquals(
            intArrayOf(0, 6, 12),
            InputController.computeWordDeletionOffsets("Hello world "),
        )
        // Punctuation attached to words stays grouped with the word
        assertArrayEquals(
            intArrayOf(0, 4, 12),
            InputController.computeWordDeletionOffsets("Привет, мир!"),
        )
        // Newline acts as its own stopping boundary
        assertArrayEquals(
            intArrayOf(0, 3, 8, 9, 12, 17),
            InputController.computeWordDeletionOffsets("Line one\nLine two"),
        )
        // CRLF deleted as a single newline step
        assertArrayEquals(
            intArrayOf(0, 1, 3, 4),
            InputController.computeWordDeletionOffsets("a\r\nb"),
        )
        // Trailing spaces after newline pause at newline before crossing to prior line
        assertArrayEquals(
            intArrayOf(0, 3, 4, 7, 12),
            InputController.computeWordDeletionOffsets("Line one\n   "),
        )
        // Contractions and emojis stay intact
        assertArrayEquals(
            intArrayOf(0, 2, 7, 13),
            InputController.computeWordDeletionOffsets("don't stop 😀"),
        )
        // Truncated lookback drops partial leftmost word
        assertArrayEquals(
            intArrayOf(0, 3, 6),
            InputController.computeWordDeletionOffsets("partial is fun", isTruncated = true),
        )
    }

    @Test
    fun computeSwipeDeleteStepAppliesHysteresisAndBounds() {
        val act = 16f
        val stepW = 30f
        val hyst = 6f

        // Below activation stays at 0
        assertEquals(0, InputController.computeSwipeDeleteStep(15.9f, 0, 5, act, stepW, hyst))
        // Crossing activation enters step 1
        assertEquals(1, InputController.computeSwipeDeleteStep(16f, 0, 5, act, stepW, hyst))
        // Small rightward jitter (12f > 16f - 6f = 10f) holds step 1 cleanly
        assertEquals(1, InputController.computeSwipeDeleteStep(12f, 1, 5, act, stepW, hyst))
        // Dragging right past hysteresis drops back to 0
        assertEquals(0, InputController.computeSwipeDeleteStep(9.9f, 1, 5, act, stepW, hyst))
        // Fast leftward drag jumps directly to step 3
        assertEquals(3, InputController.computeSwipeDeleteStep(80f, 0, 5, act, stepW, hyst))
        // Clamped at maxStep
        assertEquals(5, InputController.computeSwipeDeleteStep(500f, 3, 5, act, stepW, hyst))
        // Rightward drag from 3 back past boundary (16 + 2*30 - 6 = 70) drops to 2
        assertEquals(3, InputController.computeSwipeDeleteStep(71f, 3, 5, act, stepW, hyst))
        assertEquals(2, InputController.computeSwipeDeleteStep(69f, 3, 5, act, stepW, hyst))
    }

    @Test
    fun swipeDeleteSessionHighlightsShrinksCommitsAndCancelsCleanly() {
        val controller = InputController()
        val target = FakeSwipeTarget("Hello brave world ")

        assertEquals(3, controller.startBackspaceSwipe(target))
        assertTrue(controller.isBackspaceSwipeActive)

        // Step 1 selects "world "
        assertTrue(controller.updateBackspaceSwipe(target, 1))
        assertEquals("world ", target.selectedText())
        // Duplicate step update is a no-op
        assertFalse(controller.updateBackspaceSwipe(target, 1))

        // Step 2 expands to "brave world "
        assertTrue(controller.updateBackspaceSwipe(target, 2))
        assertEquals("brave world ", target.selectedText())

        // Dragging back to step 1 shrinks back to "world "
        assertTrue(controller.updateBackspaceSwipe(target, 1))
        assertEquals("world ", target.selectedText())

        // Committing deletes "world " leaving "Hello brave "
        val deleted = controller.finishBackspaceSwipe(target, commit = true)
        assertEquals(6, deleted)
        assertFalse(controller.isBackspaceSwipeActive)
        assertEquals("Hello brave ", target.text.toString())
        assertEquals(1, target.commitEmptyCalls)
        assertEquals(12, target.selStart)
        assertEquals(12, target.selEnd)

        // Start a second swipe and cancel -> restores caret without deleting
        assertEquals(2, controller.startBackspaceSwipe(target))
        assertTrue(controller.updateBackspaceSwipe(target, 2))
        assertEquals("Hello brave ", target.selectedText())
        assertEquals(0, controller.finishBackspaceSwipe(target, commit = false))
        assertEquals("Hello brave ", target.text.toString())
        assertEquals(12, target.selStart)
        assertEquals(12, target.selEnd)
    }

    @Test
    fun swipeDeleteGuardsExistingSelectionEmptyFieldAndFallbackEditors() {
        val controller = InputController()

        // Existing selection is never hijacked
        val preSelected = FakeSwipeTarget("Hello world", initialSelStart = 6, initialCursor = 11)
        assertEquals(-1, controller.startBackspaceSwipe(preSelected))
        assertFalse(controller.isBackspaceSwipeActive)

        // Empty field starts with 0 selectable steps and deletes nothing on commit
        val empty = FakeSwipeTarget("")
        assertEquals(0, controller.startBackspaceSwipe(empty))
        assertFalse(controller.updateBackspaceSwipe(empty, 1))
        assertEquals(0, controller.finishBackspaceSwipe(empty, commit = true))

        // Editor without cursor position still deletes exact words via deleteSurroundingText
        val noCursor = FakeSwipeTarget("alpha beta", supportCursorResolution = false)
        assertEquals(2, controller.startBackspaceSwipe(noCursor))
        assertTrue(controller.updateBackspaceSwipe(noCursor, 1))
        assertEquals(0, noCursor.setSelectionCalls)
        assertEquals(4, controller.finishBackspaceSwipe(noCursor, commit = true))
        assertEquals("alpha ", noCursor.text.toString())
        assertEquals(1, noCursor.deleteSurroundingCalls)

        // Editor that refuses setSelection still deletes via deleteSurroundingText
        val noSelect = FakeSwipeTarget("alpha beta", honorSetSelection = false)
        assertEquals(2, controller.startBackspaceSwipe(noSelect))
        assertTrue(controller.updateBackspaceSwipe(noSelect, 1))
        assertEquals(4, controller.finishBackspaceSwipe(noSelect, commit = true))
        assertEquals("alpha ", noSelect.text.toString())
        assertEquals(1, noSelect.deleteSurroundingCalls)
    }
}
