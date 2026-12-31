package dev.vibecoder.lexiskeyboard

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    private class FakeTrackpadTarget(
        initialText: String,
        initialCursor: Int = initialText.length,
        initialSelStart: Int = initialCursor,
        private val startOffset: Int = 0,
        private val supportExtractedText: Boolean = true,
        private val honorSetSelection: Boolean = true,
    ) : InputController.SpaceTrackpadTarget {
        val text: String = initialText
        var selStart: Int = initialSelStart
        var selEnd: Int = initialCursor
        var setSelectionCalls: Int = 0
        val dpadEvents = mutableListOf<Pair<Boolean, Boolean>>()

        override fun extractedTextSnapshot(): InputController.ExtractedSnapshot? =
            if (supportExtractedText) {
                InputController.ExtractedSnapshot(
                    text = text,
                    selectionStart = selStart,
                    selectionEnd = selEnd,
                    startOffset = startOffset,
                )
            } else {
                null
            }

        override fun selectedText(): CharSequence? {
            val lo = minOf(selStart, selEnd)
            val hi = maxOf(selStart, selEnd)
            return if (lo < hi) text.substring(lo, hi) else ""
        }

        override fun textBeforeCursor(maxChars: Int): CharSequence {
            val lo = minOf(selStart, selEnd)
            val start = (lo - maxChars).coerceAtLeast(0)
            return text.substring(start, lo)
        }

        override fun textAfterCursor(maxChars: Int): CharSequence {
            val hi = maxOf(selStart, selEnd)
            val end = (hi + maxChars).coerceAtMost(text.length)
            return text.substring(hi, end)
        }

        override fun setSelection(start: Int, end: Int): Boolean {
            setSelectionCalls++
            if (!honorSetSelection) return false
            assertTrue("InputConnection.setSelection must receive normalized start <= end", start <= end)
            val relStart = (start - startOffset).coerceIn(0, text.length)
            val relEnd = (end - startOffset).coerceIn(relStart, text.length)
            selStart = relStart
            selEnd = relEnd
            return true
        }

        override fun sendDpadHorizontal(moveRight: Boolean, select: Boolean) {
            dpadEvents.add(moveRight to select)
            if (select) {
                if (moveRight && selEnd < text.length) {
                    selEnd++
                } else if (!moveRight && selStart > 0) {
                    selStart--
                }
            } else if (selStart < selEnd) {
                val edge = if (moveRight) selEnd else selStart
                selStart = edge
                selEnd = edge
            } else if (moveRight && selEnd < text.length) {
                selEnd++
                selStart = selEnd
            } else if (!moveRight && selStart > 0) {
                selStart--
                selEnd = selStart
            }
        }
    }

    @Test
    fun computeForwardClusterLengthHandlesAsciiCyrillicCrlfFlagsAndZwjEmojis() {
        assertEquals(0, InputController.computeForwardClusterLength(null))
        assertEquals(0, InputController.computeForwardClusterLength(""))
        assertEquals(1, InputController.computeForwardClusterLength("hello"))
        assertEquals(1, InputController.computeForwardClusterLength("ёжик"))
        assertEquals(2, InputController.computeForwardClusterLength("\r\nabc"))
        // Single surrogate-pair emoji (2 UTF-16 code units)
        assertEquals(2, InputController.computeForwardClusterLength("😀 ok"))
        // Regional indicator flag emoji (🇪🇪 = 4 UTF-16 code units)
        val estoniaFlag = "\uD83C\uDDEA\uD83C\uDDEA"
        assertEquals(estoniaFlag.length, InputController.computeForwardClusterLength("${estoniaFlag}Tallinn"))
        // ZWJ family emoji cluster stepped atomically
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        assertEquals(family.length, InputController.computeForwardClusterLength("${family} end"))
    }

    @Test
    fun spaceTrackpadStepsGraphemeSafelyCollapsesSelectionAndStopsAtBoundaries() {
        val controller = InputController()
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        val sample = "a${family}\r\n😀b"
        val target = FakeTrackpadTarget(sample, initialCursor = sample.length, startOffset = 10)

        controller.startSpaceTrackpad(target)
        assertTrue(controller.isSpaceTrackpadActive)

        // At end of text -> stepping right is a no-op (no haptic, no setSelection)
        assertFalse(controller.stepSpaceTrackpad(target, +1))
        assertEquals(0, target.setSelectionCalls)

        // Step left across 'b', '😀', '\r\n', family ZWJ, 'a'
        assertTrue(controller.stepSpaceTrackpad(target, -1))
        assertEquals(sample.length - 1, target.selEnd)
        assertTrue(controller.stepSpaceTrackpad(target, -1))
        assertEquals(sample.length - 3, target.selEnd)
        assertTrue(controller.stepSpaceTrackpad(target, -1))
        assertEquals(1 + family.length, target.selEnd)
        assertTrue(controller.stepSpaceTrackpad(target, -1))
        assertEquals(1, target.selEnd)
        assertTrue(controller.stepSpaceTrackpad(target, -1))
        assertEquals(0, target.selEnd)

        // At start of text -> stepping left returns false
        assertFalse(controller.stepSpaceTrackpad(target, -1))

        // Step right back across 'a' -> family -> '\r\n' -> '😀' -> 'b'
        assertTrue(controller.stepSpaceTrackpad(target, +1))
        assertEquals(1, target.selEnd)
        assertTrue(controller.stepSpaceTrackpad(target, +1))
        assertEquals(1 + family.length, target.selEnd)
        assertTrue(controller.stepSpaceTrackpad(target, +1))
        assertEquals(1 + family.length + 2, target.selEnd)
        assertTrue(controller.stepSpaceTrackpad(target, +1))
        assertEquals(sample.length - 1, target.selEnd)
        assertTrue(controller.stepSpaceTrackpad(target, +1))
        assertEquals(sample.length, target.selEnd)
        assertFalse(controller.stepSpaceTrackpad(target, +1))

        controller.finishSpaceTrackpad()
        assertFalse(controller.isSpaceTrackpadActive)

        // Existing selection collapses cleanly toward drag direction on first step
        val selLeft = FakeTrackpadTarget("Hello world", initialSelStart = 6, initialCursor = 11)
        controller.startSpaceTrackpad(selLeft)
        assertTrue(controller.stepSpaceTrackpad(selLeft, -1))
        assertEquals(6, selLeft.selStart)
        assertEquals(6, selLeft.selEnd)
        controller.finishSpaceTrackpad()

        val selRight = FakeTrackpadTarget("Hello world", initialSelStart = 0, initialCursor = 5)
        controller.startSpaceTrackpad(selRight)
        assertTrue(controller.stepSpaceTrackpad(selRight, +1))
        assertEquals(5, selRight.selStart)
        assertEquals(5, selRight.selEnd)
        controller.finishSpaceTrackpad()
    }

    @Test
    fun spaceTrackpadFallbackUsesDpadAndNeverEscapesFieldBoundaries() {
        val controller = InputController()
        val fallback = FakeTrackpadTarget(
            initialText = "ab",
            initialCursor = 2,
            supportExtractedText = false,
        )

        controller.startSpaceTrackpad(fallback)
        // Right at end of text must NOT send DPAD_RIGHT (prevents focus escape)
        assertFalse(controller.stepSpaceTrackpad(fallback, +1))
        assertTrue(fallback.dpadEvents.isEmpty())

        // Stepping left twice reaches index 0 cleanly
        assertTrue(controller.stepSpaceTrackpad(fallback, -1))
        assertTrue(controller.stepSpaceTrackpad(fallback, -1))
        assertEquals(listOf(false to false, false to false), fallback.dpadEvents)

        // Left at start of text must NOT send DPAD_LEFT
        assertFalse(controller.stepSpaceTrackpad(fallback, -1))
        assertEquals(2, fallback.dpadEvents.size)

        // Stepping right works again
        assertTrue(controller.stepSpaceTrackpad(fallback, +1))
        assertEquals(listOf(false to false, false to false, true to false), fallback.dpadEvents)
        controller.finishSpaceTrackpad()

        // Editor returning snapshot but rejecting setSelection falls back smoothly
        val rejectSelect = FakeTrackpadTarget(
            initialText = "hi",
            initialCursor = 1,
            supportExtractedText = true,
            honorSetSelection = false,
        )
        controller.startSpaceTrackpad(rejectSelect)
        assertTrue(controller.stepSpaceTrackpad(rejectSelect, -1))
        assertEquals(listOf(false to false), rejectSelect.dpadEvents)
        assertFalse(controller.stepSpaceTrackpad(rejectSelect, -1))
        controller.finishSpaceTrackpad()
    }

    @Test
    fun spaceTrackpadScrollerEnforcesReversalHysteresisAndWallClamping() {
        val scroller = InputController.SpaceTrackpadScroller()
        val stepPx = 10f
        val hystPx = 3f
        var cursor = 2
        val maxCursor = 2

        fun step(dir: Int): Boolean {
            val next = cursor + dir
            if (next !in 0..maxCursor) return false
            cursor = next
            return true
        }

        // Activate moving left: firstMoveX = 89f from downX = 100f -> immediate 1st step left (2 -> 1)
        scroller.onActivated(downX = 100f, firstMoveX = 89f, stepPx = stepPx)
        assertEquals(1, scroller.update(89f, stepPx, hystPx, executeStep = ::step))
        assertEquals(1, cursor)

        // Small rightward jitter (e.g. 11f < stepPx + hystPx = 13f) must NOT reverse step
        assertEquals(0, scroller.update(100f, stepPx, hystPx, executeStep = ::step))
        assertEquals(1, cursor)

        // Crossing stepPx + hystPx (89 + 13 = 102f) reverses cleanly (1 -> 2)
        assertEquals(1, scroller.update(102f, stepPx, hystPx, executeStep = ::step))
        assertEquals(2, cursor)

        // Pushing 50 px past the right wall locks visual ruler offset and emits 0 steps
        val offsetAtWall = scroller.visualRulerOffsetPx(102f, stepPx)
        assertEquals(0, scroller.update(112f, stepPx, hystPx, executeStep = ::step))
        assertEquals(0, scroller.update(160f, stepPx, hystPx, executeStep = ::step))
        assertEquals(2, cursor)
        assertEquals(offsetAtWall, scroller.visualRulerOffsetPx(160f, stepPx), 0.01f)

        // Reversing left from x=160f responds immediately within 1 reversed threshold (160 - 13 = 147f)
        // with zero dead slack from the 50 px overscroll past the wall
        assertEquals(0, scroller.update(148f, stepPx, hystPx, executeStep = ::step))
        assertEquals(1, scroller.update(147f, stepPx, hystPx, executeStep = ::step))
        assertEquals(1, cursor)
    }

    @Test
    fun emptyFieldLocksBothTrackpadWallsWithoutRulerSnapBack() {
        val controller = InputController()
        val emptyTarget = FakeTrackpadTarget(initialText = "", initialCursor = 0)
        val bounds = controller.startSpaceTrackpad(emptyTarget)
        assertTrue(bounds.blockedLeft)
        assertTrue(bounds.blockedRight)

        val scroller = InputController.SpaceTrackpadScroller()
        val stepPx = 10f
        val hystPx = 3f
        scroller.onActivated(downX = 100f, firstMoveX = 89f, stepPx = stepPx, initialBounds = bounds)
        assertEquals(0, scroller.update(89f, stepPx, hystPx) { dir -> controller.stepSpaceTrackpad(emptyTarget, dir) })
        assertEquals(0f, scroller.visualRulerOffsetPx(89f, stepPx), 0.001f)

        // Dragging right then left repeatedly on an empty field never creeps or snaps back
        for (x in listOf(94f, 105f, 125f, 118f, 70f)) {
            assertEquals(0, scroller.update(x, stepPx, hystPx) { dir -> controller.stepSpaceTrackpad(emptyTarget, dir) })
            assertEquals(0f, scroller.visualRulerOffsetPx(x, stepPx), 0.001f)
        }
        controller.finishSpaceTrackpad()
    }

    @Test
    fun shiftSpaceTrackpadSelectsBidirectionallyAcrossAnchorAndHandlesMidScrubTransitions() {
        val controller = InputController()
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        val sample = "a${family}bc"
        val anchorIdx = 1 + family.length // between family and 'b'
        val target = FakeTrackpadTarget(sample, initialCursor = anchorIdx, startOffset = 5)

        // 1. Pre-held Shift from collapsed caret selects left across ZWJ cluster, shrinks, then crosses anchor right
        val bounds = controller.startSpaceTrackpad(target, selectMode = true)
        assertFalse(bounds.blockedLeft)
        assertFalse(bounds.blockedRight)

        assertTrue(controller.stepSpaceTrackpad(target, -1))
        assertEquals(1, target.selStart)
        assertEquals(anchorIdx, target.selEnd)
        assertEquals(family, target.selectedText())

        assertTrue(controller.stepSpaceTrackpad(target, -1))
        assertEquals(0, target.selStart)
        assertEquals(anchorIdx, target.selEnd)
        assertFalse(controller.stepSpaceTrackpad(target, -1)) // hit start wall

        // Reverse right: shrinks back across 'a', collapses at anchor, then extends right across 'b'
        assertTrue(controller.stepSpaceTrackpad(target, +1))
        assertEquals(1, target.selStart)
        assertEquals(anchorIdx, target.selEnd)

        assertTrue(controller.stepSpaceTrackpad(target, +1))
        assertEquals(anchorIdx, target.selStart)
        assertEquals(anchorIdx, target.selEnd)

        assertTrue(controller.stepSpaceTrackpad(target, +1))
        assertEquals(anchorIdx, target.selStart)
        assertEquals(anchorIdx + 1, target.selEnd)
        assertEquals("b", target.selectedText())

        // Releasing Shift mid-scrub returns to collapsed cursor mode: next step collapses toward edge
        controller.setSpaceTrackpadSelectMode(false)
        assertTrue(controller.stepSpaceTrackpad(target, +1))
        assertEquals(anchorIdx + 1, target.selStart)
        assertEquals(anchorIdx + 1, target.selEnd)

        // Engaging Shift again mid-scrub locks anchor at current caret (anchorIdx + 1)
        val midBounds = controller.setSpaceTrackpadSelectMode(true)
        assertFalse(midBounds.blockedRight)
        assertTrue(controller.stepSpaceTrackpad(target, +1))
        assertEquals("c", target.selectedText())
        assertFalse(controller.stepSpaceTrackpad(target, +1))
        controller.finishSpaceTrackpad()

        // 2. Pre-existing normalized selection [6, 11] ("world") extends left on initial left drag and right on initial right drag
        val extendLeft = FakeTrackpadTarget("Hello world!", initialSelStart = 6, initialCursor = 11)
        controller.startSpaceTrackpad(extendLeft, selectMode = true)
        assertTrue(controller.stepSpaceTrackpad(extendLeft, -1))
        assertEquals(" world", extendLeft.selectedText())
        // Reversing right shrinks back toward anchor (11)
        assertTrue(controller.stepSpaceTrackpad(extendLeft, +1))
        assertEquals("world", extendLeft.selectedText())
        controller.finishSpaceTrackpad()

        val extendRight = FakeTrackpadTarget("Hello world!", initialSelStart = 6, initialCursor = 11)
        controller.startSpaceTrackpad(extendRight, selectMode = true)
        assertTrue(controller.stepSpaceTrackpad(extendRight, +1))
        assertEquals("world!", extendRight.selectedText())
        controller.finishSpaceTrackpad()

        // 3. Explicit backward selection reported by editor (selectionStart > selectionEnd) preserves anchor & focus
        val backward = FakeTrackpadTarget("abcdef", initialSelStart = 4, initialCursor = 2)
        controller.startSpaceTrackpad(backward, selectMode = true)
        assertTrue(controller.stepSpaceTrackpad(backward, +1))
        assertEquals(3, backward.selStart)
        assertEquals(4, backward.selEnd)
        controller.finishSpaceTrackpad()

        // 4. Fallback editor without ExtractedText sends Shift-modified DPAD events and clamps at walls
        val dpadSelect = FakeTrackpadTarget("hi", initialCursor = 2, supportExtractedText = false)
        controller.startSpaceTrackpad(dpadSelect, selectMode = true)
        assertTrue(controller.stepSpaceTrackpad(dpadSelect, -1))
        assertTrue(controller.stepSpaceTrackpad(dpadSelect, -1))
        // At start wall with "hi" selected, further left Shift-DPAD must stop cleanly
        assertFalse(controller.stepSpaceTrackpad(dpadSelect, -1))
        assertEquals(listOf(false to true, false to true), dpadSelect.dpadEvents)
        // Reversing right while selection is non-empty is still allowed
        assertTrue(controller.stepSpaceTrackpad(dpadSelect, +1))
        assertEquals(listOf(false to true, false to true, true to true), dpadSelect.dpadEvents)
        controller.finishSpaceTrackpad()
    }

    @Test
    fun spaceTrackpadScrollerFiresWallHitOncePerContactAndRespectsSyncBounds() {
        val scroller = InputController.SpaceTrackpadScroller()
        val stepPx = 10f
        val hystPx = 3f
        var cursor = 1
        val maxCursor = 2
        var wallHits = 0

        fun step(dir: Int): Boolean {
            val next = cursor + dir
            if (next !in 0..maxCursor) return false
            cursor = next
            return true
        }

        scroller.onActivated(downX = 100f, firstMoveX = 111f, stepPx = stepPx)
        assertEquals(1, scroller.update(111f, stepPx, hystPx, onWallHit = { wallHits++ }, executeStep = ::step))
        assertEquals(2, cursor)
        assertEquals(0, wallHits)

        // Pushing into right wall triggers onWallHit exactly once, even across repeated overscroll moves
        assertEquals(0, scroller.update(122f, stepPx, hystPx, onWallHit = { wallHits++ }, executeStep = ::step))
        assertEquals(1, wallHits)
        assertEquals(0, scroller.update(140f, stepPx, hystPx, onWallHit = { wallHits++ }, executeStep = ::step))
        assertEquals(0, scroller.update(170f, stepPx, hystPx, onWallHit = { wallHits++ }, executeStep = ::step))
        assertEquals(1, wallHits)

        // Moving away clears the wall so hitting it again fires one new thud
        assertEquals(1, scroller.update(157f, stepPx, hystPx, onWallHit = { wallHits++ }, executeStep = ::step))
        assertEquals(1, cursor)
        assertEquals(1, scroller.update(170f, stepPx, hystPx, onWallHit = { wallHits++ }, executeStep = ::step))
        assertEquals(2, cursor)
        assertEquals(0, scroller.update(181f, stepPx, hystPx, onWallHit = { wallHits++ }, executeStep = ::step))
        assertEquals(2, wallHits)

        // Syncing mid-scrub bounds immediately locks/unlocks wall clamping
        scroller.syncBounds(InputController.TrackpadBounds(blockedLeft = true, blockedRight = false))
        assertEquals(0, scroller.update(160f, stepPx, hystPx, onWallHit = { wallHits++ }, executeStep = ::step))
        assertEquals(2, wallHits)
    }

    @Test
    fun computeDeleteLengthDoesNotOverDeletePrecedingCharOnNonEmojiZwj() {
        // Under UAX #29 GB9, "a\u200D" is already a single cluster before "b"; deleting must keep 'x'
        assertEquals(3, InputController.computeDeleteLength("xa\u200Db"))
    }

    @Test
    fun cycleSelectionCaseHandlesSingleWordMultiWordDiacriticsAndGuards() {
        // Single-word 3-step ring across RU (ё), ET (diacritics), and EN
        assertEquals("Слово", InputController.cycleSelectionCase("слово"))
        assertEquals("СЛОВО", InputController.cycleSelectionCase("Слово"))
        assertEquals("слово", InputController.cycleSelectionCase("СЛОВО"))

        assertEquals("Ёж", InputController.cycleSelectionCase("ёж"))
        assertEquals("ЁЖ", InputController.cycleSelectionCase("Ёж"))
        assertEquals("ёж", InputController.cycleSelectionCase("ЁЖ"))

        assertEquals("Õismäe", InputController.cycleSelectionCase("õismäe"))
        assertEquals("ÕISMÄE", InputController.cycleSelectionCase("Õismäe"))
        assertEquals("õismäe", InputController.cycleSelectionCase("ÕISMÄE"))

        // Multi-word 4-step ring: lowercase -> Sentence case -> Title Case -> UPPERCASE -> lowercase
        assertEquals("Доброе утро", InputController.cycleSelectionCase("доброе утро"))
        assertEquals("Доброе Утро", InputController.cycleSelectionCase("Доброе утро"))
        assertEquals("ДОБРОЕ УТРО", InputController.cycleSelectionCase("Доброе Утро"))
        assertEquals("доброе утро", InputController.cycleSelectionCase("ДОБРОЕ УТРО"))

        // Multi-sentence & opening quote/wrapper support + internal apostrophe preservation in Title Case
        assertEquals("«Привет». Как дела?", InputController.cycleSelectionCase("«привет». как дела?"))
        assertEquals("Don't Stop", InputController.cycleSelectionCase("Don't stop"))
        assertEquals("Don't", InputController.cycleSelectionCase("don't"))

        // Mixed-case input starts cleanly from lowercase
        assertEquals("iphone", InputController.cycleSelectionCase("iPhone"))
        assertEquals("привет", InputController.cycleSelectionCase("ПрИвЕт"))

        // Guards: empty, non-cased, or oversized (> 1,000 chars) return null
        assertNull(InputController.cycleSelectionCase(""))
        assertNull(InputController.cycleSelectionCase("12345 — !?"))
        assertNull(InputController.cycleSelectionCase("a".repeat(InputController.MAX_CASE_CYCLE_CHARS + 1)))
        assertEquals(
            "A" + "a".repeat(InputController.MAX_CASE_CYCLE_CHARS - 1),
            InputController.cycleSelectionCase("a".repeat(InputController.MAX_CASE_CYCLE_CHARS)),
        )
    }
}
