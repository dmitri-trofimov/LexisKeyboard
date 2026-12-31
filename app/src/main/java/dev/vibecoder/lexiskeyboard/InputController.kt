package dev.vibecoder.lexiskeyboard

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class InputController {

    data class TextPrefix(
        val text: CharSequence,
        val truncated: Boolean,
        val deleted: Boolean = true,
    )

    data class BackspaceRepeatStep(
        val delayMs: Long,
        val graphemeCount: Int,
    )

    interface BackspaceSwipeTarget {
        fun selectedText(): CharSequence?
        fun textBeforeCursor(maxChars: Int): CharSequence?
        fun resolveCursorPosition(): Int
        fun setSelection(start: Int, end: Int): Boolean
        fun commitEmptyToDeleteSelection()
        fun deleteSurroundingText(beforeLength: Int, afterLength: Int)
        fun beginBatchEdit()
        fun endBatchEdit()
    }

    data class ExtractedSnapshot(
        val text: String,
        val selectionStart: Int,
        val selectionEnd: Int,
        val startOffset: Int = 0,
    )

    data class TrackpadBounds(
        val blockedLeft: Boolean = false,
        val blockedRight: Boolean = false,
    )

    interface SpaceTrackpadTarget {
        fun extractedTextSnapshot(): ExtractedSnapshot?
        fun selectedText(): CharSequence?
        fun textBeforeCursor(maxChars: Int): CharSequence?
        fun textAfterCursor(maxChars: Int): CharSequence?
        fun setSelection(start: Int, end: Int): Boolean
        fun sendDpadHorizontal(moveRight: Boolean, select: Boolean = false)
    }

    /**
     * Pure 1D horizontal touch-to-step accumulator for the spacebar cursor trackpad.
     * Supports direction-reversal hysteresis, immediate mechanical wall clamping (no dead slack
     * when reversing off start/end of text), and smooth fractional ruler offsets.
     */
    class SpaceTrackpadScroller {
        private var anchorX: Float = 0f
        private var lastStepDir: Int = 0
        private var rulerCommittedPx: Float = 0f
        private var blockedLeft: Boolean = false
        private var blockedRight: Boolean = false

        fun reset() {
            anchorX = 0f
            lastStepDir = 0
            rulerCommittedPx = 0f
            blockedLeft = false
            blockedRight = false
        }

        fun onActivated(
            downX: Float,
            firstMoveX: Float,
            stepPx: Float,
            initialBounds: TrackpadBounds = TrackpadBounds(),
        ) {
            val initDir = if (firstMoveX >= downX) 1 else -1
            anchorX = firstMoveX - initDir * stepPx
            lastStepDir = 0
            rulerCommittedPx = 0f
            blockedLeft = initialBounds.blockedLeft
            blockedRight = initialBounds.blockedRight
        }

        fun syncBounds(bounds: TrackpadBounds) {
            blockedLeft = bounds.blockedLeft
            blockedRight = bounds.blockedRight
        }

        fun update(
            x: Float,
            stepPx: Float,
            reversalHysteresisPx: Float,
            onWallHit: (() -> Unit)? = null,
            executeStep: (Int) -> Boolean,
        ): Int {
            if (stepPx <= 0f) return 0
            val hyst = reversalHysteresisPx.coerceAtLeast(0f)
            if ((x < anchorX && blockedLeft) || (x > anchorX && blockedRight)) {
                anchorX = x
                return 0
            }
            var accepted = 0
            while (true) {
                val delta = x - anchorX
                val dir = when {
                    delta > 0f -> 1
                    delta < 0f -> -1
                    else -> 0
                }
                if (dir == 0) break
                val isReversal = lastStepDir != 0 && dir != lastStepDir
                val threshold = if (isReversal) stepPx + hyst else stepPx
                if (abs(delta) < threshold) break

                anchorX += dir * threshold
                val moved = executeStep(dir)
                if (moved) {
                    lastStepDir = dir
                    blockedLeft = false
                    blockedRight = false
                    rulerCommittedPx += dir * stepPx
                    accepted++
                } else {
                    val newlyBlocked = if (dir < 0) !blockedLeft else !blockedRight
                    if (dir < 0) blockedLeft = true else blockedRight = true
                    if (newlyBlocked) {
                        onWallHit?.invoke()
                    }
                    anchorX = x
                    break
                }
            }
            return accepted
        }

        fun visualRulerOffsetPx(currentX: Float, stepPx: Float): Float {
            if (stepPx <= 0f) return rulerCommittedPx
            val rawRemainder = currentX - anchorX
            val subStep = if ((rawRemainder < 0f && blockedLeft) || (rawRemainder > 0f && blockedRight)) {
                0f
            } else {
                rawRemainder.coerceIn(-stepPx * 0.92f, stepPx * 0.92f)
            }
            return rulerCommittedPx + subStep
        }
    }

    private var swipeActive: Boolean = false
    private var swipeOffsets: IntArray = EMPTY_OFFSETS
    private var swipeSelectedStep: Int = 0
    private var swipeAnchorEnd: Int = -1
    private var swipeSelectionApplied: Boolean = false

    private var spaceTrackpadActive: Boolean = false
    private var trackpadText: String? = null
    private var trackpadStartOffset: Int = 0
    private var trackpadSelStart: Int = -1
    private var trackpadSelEnd: Int = -1
    private var trackpadAnchor: Int = -1
    private var trackpadFocus: Int = -1
    private var trackpadSelectMode: Boolean = false
    private var trackpadFallbackSelectDir: Int = 0

    val isBackspaceSwipeActive: Boolean
        get() = swipeActive

    val isSpaceTrackpadActive: Boolean
        get() = spaceTrackpadActive

    /**
     * Deletes [graphemeCount] grapheme clusters (or the active selection) backward and returns
     * the predicted text prefix before the cursor after deletion, or null if the connection could
     * not be queried.
     */
    fun deleteBackward(ic: InputConnection?, graphemeCount: Int = 1): TextPrefix? {
        if (ic == null) return null
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            val before = ic.getTextBeforeCursor(AutoCapitalizer.MAX_LOOKBACK_CHARS, 0)
            ic.commitText("", 1)
            return before?.let {
                TextPrefix(it, truncated = it.length >= AutoCapitalizer.MAX_LOOKBACK_CHARS)
            }
        }
        val before = ic.getTextBeforeCursor(AutoCapitalizer.MAX_LOOKBACK_CHARS, 0)
        val deleteLen = computeMultiDeleteLength(before, graphemeCount.coerceAtLeast(1))
        if (deleteLen > 0 && before != null) {
            ic.deleteSurroundingText(deleteLen, 0)
            return TextPrefix(
                text = before.subSequence(0, before.length - deleteLen),
                truncated = before.length >= AutoCapitalizer.MAX_LOOKBACK_CHARS,
            )
        } else {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
            return before?.let {
                TextPrefix(
                    text = it,
                    truncated = it.length >= AutoCapitalizer.MAX_LOOKBACK_CHARS,
                    deleted = it.isNotEmpty(),
                )
            }
        }
    }

    /**
     * Begins a Backspace swipe-left word selection session.
     * Returns the maximum selectable word step (`>= 0`), or `-1` if an existing user selection is
     * already present and swipe-select should not take over.
     */
    fun startBackspaceSwipe(target: BackspaceSwipeTarget): Int {
        if (!target.selectedText().isNullOrEmpty()) {
            resetSwipeState()
            return -1
        }
        val before = target.textBeforeCursor(MAX_SWIPE_LOOKBACK_CHARS)
        if (before.isNullOrEmpty()) {
            swipeActive = true
            swipeOffsets = ZERO_OFFSET
            swipeSelectedStep = 0
            swipeAnchorEnd = -1
            swipeSelectionApplied = false
            return 0
        }
        val rawAnchor = target.resolveCursorPosition()
        val validAnchor = if (rawAnchor >= before.length) rawAnchor else -1
        val isTruncated = before.length >= MAX_SWIPE_LOOKBACK_CHARS &&
            (validAnchor < 0 || validAnchor > before.length)
        swipeOffsets = computeWordDeletionOffsets(before, isTruncated = isTruncated)
        swipeAnchorEnd = validAnchor
        swipeSelectedStep = 0
        swipeSelectionApplied = false
        swipeActive = true
        return swipeOffsets.lastIndex
    }

    /**
     * Updates the Backspace swipe-left preview highlight to [requestedStep] words.
     * Returns `true` if the selected step changed.
     */
    fun updateBackspaceSwipe(target: BackspaceSwipeTarget, requestedStep: Int): Boolean {
        if (!swipeActive) return false
        val clamped = requestedStep.coerceIn(0, swipeOffsets.lastIndex)
        if (clamped == swipeSelectedStep) return false
        swipeSelectedStep = clamped
        val charsToSelect = swipeOffsets[clamped]
        if (swipeAnchorEnd >= 0) {
            val start = (swipeAnchorEnd - charsToSelect).coerceAtLeast(0)
            val ok = target.setSelection(start, swipeAnchorEnd)
            swipeSelectionApplied = ok && charsToSelect > 0
        }
        return true
    }

    /**
     * Finishes the active Backspace swipe-left session, either committing the word deletion or
     * restoring the caret without deleting. Returns the number of UTF-16 characters deleted (`0`
     * when cancelled or no words were selected).
     */
    fun finishBackspaceSwipe(target: BackspaceSwipeTarget?, commit: Boolean): Int {
        if (!swipeActive) return 0
        val charsToDelete = swipeOffsets.getOrElse(swipeSelectedStep) { 0 }
        val anchor = swipeAnchorEnd
        val hadSelection = swipeSelectionApplied
        resetSwipeState()

        if (target == null) return 0

        if (!commit || charsToDelete <= 0) {
            if (anchor >= 0) {
                target.setSelection(anchor, anchor)
            }
            return 0
        }

        if (hadSelection && anchor >= 0) {
            val selected = target.selectedText()
            if (selected != null && selected.length == charsToDelete) {
                target.commitEmptyToDeleteSelection()
                return charsToDelete
            }
            target.beginBatchEdit()
            target.setSelection(anchor, anchor)
            target.deleteSurroundingText(charsToDelete, 0)
            target.endBatchEdit()
            return charsToDelete
        }

        target.deleteSurroundingText(charsToDelete, 0)
        return charsToDelete
    }

    fun resetSwipeState() {
        swipeActive = false
        swipeOffsets = EMPTY_OFFSETS
        swipeSelectedStep = 0
        swipeAnchorEnd = -1
        swipeSelectionApplied = false
    }

    fun startSpaceTrackpad(
        target: SpaceTrackpadTarget,
        selectMode: Boolean = false,
    ): TrackpadBounds {
        spaceTrackpadActive = true
        trackpadSelectMode = selectMode
        trackpadFallbackSelectDir = 0
        val snapshot = target.extractedTextSnapshot()
        if (snapshot != null && snapshot.selectionStart >= 0 && snapshot.selectionEnd >= 0) {
            val text = snapshot.text
            val rawStart = snapshot.selectionStart.coerceIn(0, text.length)
            val rawEnd = snapshot.selectionEnd.coerceIn(0, text.length)
            val selStart = min(rawStart, rawEnd)
            val selEnd = max(rawStart, rawEnd)
            trackpadText = text
            trackpadStartOffset = snapshot.startOffset
            trackpadSelStart = selStart
            trackpadSelEnd = selEnd
            if (selectMode) {
                if (rawStart == rawEnd || rawStart > rawEnd) {
                    trackpadAnchor = rawStart
                    trackpadFocus = rawEnd
                } else {
                    trackpadAnchor = -1
                    trackpadFocus = -1
                }
            } else {
                trackpadAnchor = -1
                trackpadFocus = -1
            }
            return computeTrackpadBounds()
        } else {
            trackpadText = null
            trackpadStartOffset = 0
            trackpadSelStart = -1
            trackpadSelEnd = -1
            trackpadAnchor = -1
            trackpadFocus = -1
            return TrackpadBounds()
        }
    }

    /**
     * Switches an active trackpad session between collapsed cursor movement and Shift-selection
     * extension without dropping the current editor snapshot or ruler continuity.
     */
    fun setSpaceTrackpadSelectMode(selectMode: Boolean): TrackpadBounds {
        if (!spaceTrackpadActive || trackpadSelectMode == selectMode) {
            return computeTrackpadBounds()
        }
        trackpadSelectMode = selectMode
        trackpadFallbackSelectDir = 0
        if (selectMode && trackpadSelStart >= 0 && trackpadSelEnd >= trackpadSelStart) {
            if (trackpadSelStart == trackpadSelEnd) {
                trackpadAnchor = trackpadSelStart
                trackpadFocus = trackpadSelEnd
            } else {
                trackpadAnchor = -1
                trackpadFocus = -1
            }
        } else {
            trackpadAnchor = -1
            trackpadFocus = -1
        }
        return computeTrackpadBounds()
    }

    private fun computeTrackpadBounds(): TrackpadBounds {
        val text = trackpadText ?: return TrackpadBounds()
        if (trackpadSelStart < 0 || trackpadSelEnd < trackpadSelStart) return TrackpadBounds()
        return if (trackpadSelectMode) {
            if (trackpadFocus >= 0) {
                TrackpadBounds(
                    blockedLeft = trackpadFocus <= 0,
                    blockedRight = trackpadFocus >= text.length,
                )
            } else {
                TrackpadBounds(
                    blockedLeft = trackpadSelStart <= 0,
                    blockedRight = trackpadSelEnd >= text.length,
                )
            }
        } else {
            val collapsed = trackpadSelStart == trackpadSelEnd
            TrackpadBounds(
                blockedLeft = collapsed && trackpadSelStart <= 0,
                blockedRight = collapsed && trackpadSelEnd >= text.length,
            )
        }
    }

    /**
     * Moves the cursor (or the moving selection edge when Shift-selecting) by one grapheme cluster
     * in [direction] (`< 0` left, `> 0` right). In normal cursor mode, collapses an active selection
     * toward that edge on the first step. Returns `true` only when the cursor/selection actually
     * changed, and `false` when clamped at text boundaries.
     */
    fun stepSpaceTrackpad(target: SpaceTrackpadTarget, direction: Int): Boolean {
        if (!spaceTrackpadActive || direction == 0) return false
        val text = trackpadText
        if (text != null && trackpadSelStart >= 0 && trackpadSelEnd >= trackpadSelStart) {
            if (trackpadSelectMode) {
                val anchor: Int
                val focus: Int
                if (trackpadAnchor >= 0 && trackpadFocus >= 0) {
                    anchor = trackpadAnchor
                    focus = trackpadFocus
                } else if (direction < 0) {
                    anchor = trackpadSelEnd
                    focus = trackpadSelStart
                } else {
                    anchor = trackpadSelStart
                    focus = trackpadSelEnd
                }
                val newFocus = stepGraphemeIndex(text, focus, direction) ?: return false
                val newSelStart = min(anchor, newFocus)
                val newSelEnd = max(anchor, newFocus)
                if (target.setSelection(trackpadStartOffset + newSelStart, trackpadStartOffset + newSelEnd)) {
                    trackpadAnchor = anchor
                    trackpadFocus = newFocus
                    trackpadSelStart = newSelStart
                    trackpadSelEnd = newSelEnd
                    return true
                }
            } else {
                val newPos = if (trackpadSelStart < trackpadSelEnd) {
                    if (direction < 0) trackpadSelStart else trackpadSelEnd
                } else {
                    stepGraphemeIndex(text, trackpadSelEnd, direction) ?: return false
                }
                val absPos = trackpadStartOffset + newPos
                if (target.setSelection(absPos, absPos)) {
                    trackpadSelStart = newPos
                    trackpadSelEnd = newPos
                    return true
                }
            }
            // Editor rejected setSelection -> drop snapshot and try safe DPAD fallback
            trackpadText = null
            trackpadStartOffset = 0
            trackpadSelStart = -1
            trackpadSelEnd = -1
            trackpadAnchor = -1
            trackpadFocus = -1
        }

        val hasSelection = !target.selectedText().isNullOrEmpty()
        if (!hasSelection) {
            trackpadFallbackSelectDir = 0
        }
        val dirSign = if (direction < 0) -1 else 1
        return if (direction < 0) {
            val extendingTowardWall = !hasSelection ||
                (trackpadSelectMode && (trackpadFallbackSelectDir == 0 || trackpadFallbackSelectDir == -1))
            if (extendingTowardWall && target.textBeforeCursor(2).isNullOrEmpty()) {
                false
            } else {
                if (trackpadSelectMode && trackpadFallbackSelectDir == 0) {
                    trackpadFallbackSelectDir = dirSign
                }
                target.sendDpadHorizontal(moveRight = false, select = trackpadSelectMode)
                true
            }
        } else {
            val extendingTowardWall = !hasSelection ||
                (trackpadSelectMode && (trackpadFallbackSelectDir == 0 || trackpadFallbackSelectDir == 1))
            if (extendingTowardWall && target.textAfterCursor(2).isNullOrEmpty()) {
                false
            } else {
                if (trackpadSelectMode && trackpadFallbackSelectDir == 0) {
                    trackpadFallbackSelectDir = dirSign
                }
                target.sendDpadHorizontal(moveRight = true, select = trackpadSelectMode)
                true
            }
        }
    }

    private fun stepGraphemeIndex(text: String, cursor: Int, direction: Int): Int? =
        if (direction < 0) {
            if (cursor <= 0) {
                null
            } else {
                val winStart = (cursor - TRACKPAD_CLUSTER_WINDOW_CHARS).coerceAtLeast(0)
                val len = computeDeleteLength(text.subSequence(winStart, cursor)).coerceAtLeast(1)
                (cursor - len).coerceAtLeast(0)
            }
        } else {
            if (cursor >= text.length) {
                null
            } else {
                val winEnd = (cursor + TRACKPAD_CLUSTER_WINDOW_CHARS).coerceAtMost(text.length)
                val len = computeForwardClusterLength(text.subSequence(cursor, winEnd)).coerceAtLeast(1)
                (cursor + len).coerceAtMost(text.length)
            }
        }

    fun finishSpaceTrackpad() {
        spaceTrackpadActive = false
        trackpadText = null
        trackpadStartOffset = 0
        trackpadSelStart = -1
        trackpadSelEnd = -1
        trackpadAnchor = -1
        trackpadFocus = -1
        trackpadSelectMode = false
        trackpadFallbackSelectDir = 0
    }

    /**
     * Performs the contextual editor action or commits a newline. Returns true if a newline was
     * committed directly into the field.
     */
    fun performEnter(ic: InputConnection?, enterAction: EnterAction): Boolean {
        if (ic == null) return false
        val imeAction = when (enterAction) {
            EnterAction.SEARCH -> EditorInfo.IME_ACTION_SEARCH
            EnterAction.GO -> EditorInfo.IME_ACTION_GO
            EnterAction.SEND -> EditorInfo.IME_ACTION_SEND
            EnterAction.NEXT -> EditorInfo.IME_ACTION_NEXT
            EnterAction.DONE -> EditorInfo.IME_ACTION_DONE
            EnterAction.NEWLINE -> EditorInfo.IME_ACTION_NONE
        }
        if (imeAction != EditorInfo.IME_ACTION_NONE && ic.performEditorAction(imeAction)) {
            return false
        }
        ic.commitText("\n", 1)
        return true
    }

    companion object {
        const val MAX_SWIPE_LOOKBACK_CHARS: Int = 512
        private const val TRACKPAD_CLUSTER_WINDOW_CHARS: Int = 64
        private val EMPTY_OFFSETS = IntArray(0)
        private val ZERO_OFFSET = intArrayOf(0)

        /**
         * Accelerating hold-to-delete schedule for Backspace repeat ticks (`repeatTick >= 1`):
         * starts controllable (~18 chars/s) and ramps smoothly up to fast multi-grapheme deletion.
         */
        fun computeBackspaceRepeatStep(repeatTick: Int): BackspaceRepeatStep = when {
            repeatTick <= 8 -> BackspaceRepeatStep(delayMs = Theme.BACKSPACE_REPEAT_INTERVAL_MS, graphemeCount = 1)
            repeatTick <= 18 -> BackspaceRepeatStep(delayMs = 38L, graphemeCount = 1)
            repeatTick <= 30 -> BackspaceRepeatStep(delayMs = 28L, graphemeCount = 1)
            else -> BackspaceRepeatStep(delayMs = 24L, graphemeCount = 2)
        }

        /**
         * Computes cumulative UTF-16 deletion lengths for step `0` (none), `1` (last word),
         * `2` (last two words), etc., preserving trailing spaces before the kept prefix and
         * pausing cleanly on newline boundaries.
         */
        fun computeWordDeletionOffsets(
            textBeforeCursor: CharSequence?,
            isTruncated: Boolean = false,
        ): IntArray {
            if (textBeforeCursor.isNullOrEmpty()) return ZERO_OFFSET
            val text = textBeforeCursor.toString()
            val len = text.length
            val offsets = ArrayList<Int>(16)
            offsets.add(0)
            var pos = len
            while (pos > 0) {
                val last = text[pos - 1]
                if (last == '\n' || last == '\r') {
                    pos = if (last == '\n' && pos >= 2 && text[pos - 2] == '\r') pos - 2 else pos - 1
                    offsets.add(len - pos)
                    continue
                }
                while (pos > 0) {
                    val ch = text[pos - 1]
                    if (ch.isWhitespace() && ch != '\n' && ch != '\r') {
                        pos--
                    } else {
                        break
                    }
                }
                if (pos > 0 && text[pos - 1] != '\n' && text[pos - 1] != '\r') {
                    while (pos > 0 && !text[pos - 1].isWhitespace()) {
                        pos--
                    }
                }
                if (isTruncated && pos == 0 && offsets.size > 1 && !text[0].isWhitespace()) {
                    break
                }
                val count = len - pos
                if (count > offsets.last()) {
                    offsets.add(count)
                }
            }
            return IntArray(offsets.size) { offsets[it] }
        }

        /**
         * Maps leftward drag distance (`dxLeftPx`) from Backspace to a discrete word count with
         * hysteresis around step boundaries so slight finger jitter never chatters.
         */
        fun computeSwipeDeleteStep(
            dxLeftPx: Float,
            currentStep: Int,
            maxStep: Int,
            activationThresholdPx: Float,
            stepWidthPx: Float,
            hysteresisPx: Float,
        ): Int {
            if (maxStep <= 0 || stepWidthPx <= 0f) return 0
            val h = hysteresisPx.coerceIn(0f, stepWidthPx * 0.45f)
            var step = currentStep.coerceIn(0, maxStep)
            while (step < maxStep && dxLeftPx >= activationThresholdPx + step * stepWidthPx) {
                step++
            }
            while (step > 0 && dxLeftPx < activationThresholdPx + (step - 1) * stepWidthPx - h) {
                step--
            }
            return step
        }

        fun computeMultiDeleteLength(textBeforeCursor: CharSequence?, graphemeCount: Int): Int {
            if (textBeforeCursor.isNullOrEmpty() || graphemeCount <= 0) return 0
            if (graphemeCount == 1) return computeDeleteLength(textBeforeCursor)
            var remainingEnd = textBeforeCursor.length
            var totalDeleted = 0
            var deletedClusters = 0
            while (remainingEnd > 0 && deletedClusters < graphemeCount) {
                val len = computeDeleteLength(textBeforeCursor.subSequence(0, remainingEnd))
                if (len <= 0) break
                totalDeleted += len
                remainingEnd -= len
                deletedClusters++
            }
            return totalDeleted
        }

        fun computeDeleteLength(textBeforeCursor: CharSequence?): Int {
            if (textBeforeCursor.isNullOrEmpty()) return 0
            val text = textBeforeCursor.toString()
            val iterator = BreakIterator.getCharacterInstance()
            iterator.setText(text)
            val end = iterator.last()
            var start = iterator.previous()
            // Ensure ZWJ emoji sequences (e.g. 👨‍👩‍👧) delete as a single cluster even on older ICU/JDK 17
            while (start != BreakIterator.DONE && start > 0 && text[start - 1] == '\u200D') {
                val prevStart = start
                val beforeZwj = iterator.previous()
                if (beforeZwj == BreakIterator.DONE) break
                start = beforeZwj
                // Only consume an additional cluster when ZWJ was isolated as its own 1-char cluster
                if (prevStart - beforeZwj == 1 && start > 0) {
                    val joinedClusterStart = iterator.previous()
                    if (joinedClusterStart != BreakIterator.DONE) {
                        start = joinedClusterStart
                    }
                }
            }
            if (start != BreakIterator.DONE && end > start) {
                return end - start
            }
            val lastChar = text[text.length - 1]
            return if (Character.isLowSurrogate(lastChar) && text.length >= 2) 2 else 1
        }

        fun computeForwardClusterLength(textAfterCursor: CharSequence?): Int {
            if (textAfterCursor.isNullOrEmpty()) return 0
            val text = textAfterCursor.toString()
            val iterator = BreakIterator.getCharacterInstance()
            iterator.setText(text)
            var end = iterator.following(0)
            // Keep ZWJ emoji sequences (e.g. 👨‍👩‍👧) atomic when stepping forward even on JDK 17/older ICU
            while (end != BreakIterator.DONE && end < text.length) {
                if (text[end] == '\u200D') {
                    val afterZwj = iterator.next()
                    if (afterZwj == BreakIterator.DONE) break
                    end = afterZwj
                    if (end < text.length) {
                        val joinedEnd = iterator.next()
                        if (joinedEnd != BreakIterator.DONE) {
                            end = joinedEnd
                        }
                    }
                } else if (end > 0 && text[end - 1] == '\u200D') {
                    val joinedEnd = iterator.next()
                    if (joinedEnd == BreakIterator.DONE) break
                    end = joinedEnd
                } else {
                    break
                }
            }
            if (end != BreakIterator.DONE && end > 0) {
                return end
            }
            val firstChar = text[0]
            return if (Character.isHighSurrogate(firstChar) && text.length >= 2) 2 else 1
        }

        const val MAX_CASE_CYCLE_CHARS: Int = 1_000

        /**
         * Cycles [selected] through distinct forms of
         * `[lowercase, Sentence case, Title Case, UPPERCASE]` (deduplicated dynamically so
         * single-word selections form a 3-step ring and multi-word selections form a 4-step ring).
         * Returns `null` when [selected] is blank, exceeds [MAX_CASE_CYCLE_CHARS], or has no cased letters.
         */
        fun cycleSelectionCase(selected: String): String? {
            if (selected.isEmpty() || selected.length > MAX_CASE_CYCLE_CHARS) return null
            var hasCasedLetter = false
            for (ch in selected) {
                if (ch.isLowerCase() || ch.isUpperCase() || ch.isTitleCase()) {
                    hasCasedLetter = true
                    break
                }
            }
            if (!hasCasedLetter) return null

            val lower = selected.lowercase(Locale.ROOT)
            val sentence = toSentenceCase(lower)
            val title = toTitleCase(lower)
            val upper = selected.uppercase(Locale.ROOT)

            val ring = ArrayList<String>(4)
            fun addUnique(candidate: String) {
                if (candidate !in ring) ring.add(candidate)
            }
            addUnique(lower)
            addUnique(sentence)
            addUnique(title)
            addUnique(upper)
            if (ring.size <= 1) return null

            val idx = ring.indexOf(selected)
            return if (idx >= 0) {
                ring[(idx + 1) % ring.size]
            } else {
                ring.firstOrNull { it != selected }
            }
        }

        private fun toSentenceCase(lower: String): String {
            val out = StringBuilder(lower.length)
            var capNext = true
            var i = 0
            while (i < lower.length) {
                val cp = lower.codePointAt(i)
                val charCount = Character.charCount(cp)
                if (capNext && Character.isLetter(cp)) {
                    out.appendCodePoint(Character.toTitleCase(cp))
                    capNext = false
                } else {
                    out.append(lower, i, i + charCount)
                    if (cp == '.'.code || cp == '!'.code || cp == '?'.code ||
                        cp == '…'.code || cp == '\n'.code || cp == '\r'.code
                    ) {
                        capNext = true
                    } else if (!Character.isWhitespace(cp) && !isSentenceBoundaryWrapper(cp)) {
                        capNext = false
                    }
                }
                i += charCount
            }
            return out.toString()
        }

        private fun toTitleCase(lower: String): String {
            val out = StringBuilder(lower.length)
            var inWord = false
            var i = 0
            while (i < lower.length) {
                val cp = lower.codePointAt(i)
                val charCount = Character.charCount(cp)
                if (Character.isLetter(cp)) {
                    if (!inWord) {
                        out.appendCodePoint(Character.toTitleCase(cp))
                        inWord = true
                    } else {
                        out.append(lower, i, i + charCount)
                    }
                } else {
                    out.append(lower, i, i + charCount)
                    val isWordInternalApostrophe = (cp == '\''.code || cp == '’'.code) &&
                        inWord &&
                        i + charCount < lower.length &&
                        Character.isLetter(lower.codePointAt(i + charCount))
                    if (!isWordInternalApostrophe && !Character.isDigit(cp)) {
                        inWord = false
                    }
                }
                i += charCount
            }
            return out.toString()
        }

        private fun isSentenceBoundaryWrapper(cp: Int): Boolean = when (cp) {
            '"'.code, '\''.code, '«'.code, '»'.code, '“'.code, '”'.code, '„'.code,
            '‘'.code, '’'.code, '('.code, ')'.code, '['.code, ']'.code, '{'.code, '}'.code,
            '—'.code, '–'.code, '-'.code -> true
            else -> false
        }
    }
}
