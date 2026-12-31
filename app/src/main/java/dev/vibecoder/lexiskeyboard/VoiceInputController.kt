package dev.vibecoder.lexiskeyboard

/**
 * Applies live interim hypotheses (`setComposingText`) and finalized utterances (`commitText`)
 * from Gemini Live Transcription into the target editor with smart inter-utterance spacing.
 *
 * In `SMART` mode, Gemini Live returns the cumulative session transcript on every finalized
 * turn (including retroactive punctuation or voice edits), so this controller reconciles the
 * session span in place via minimal prefix diff instead of appending duplicate text.
 */
class VoiceInputController(
    private val onTextCommitted: () -> Unit = {},
) {

    interface EditorSink {
        fun textBeforeCursor(maxChars: Int): CharSequence?
        fun hasSelection(): Boolean
        fun setComposingText(text: String)
        fun commitText(text: String)
        fun finishComposingText()
        fun deleteSurroundingText(beforeLength: Int, afterLength: Int)
        fun beginBatchEdit()
        fun endBatchEdit()
    }

    private data class BeforeContext(
        val prefix: String,
        val hadSelection: Boolean,
    )

    private var cumulativeMode: Boolean = false
    private var sessionContext: BeforeContext? = null
    private var committedSessionText: String = ""
    private var committedRawTranscript: String = ""
    private var utteranceContext: BeforeContext? = null
    private var pendingFinalCommitEcho: Boolean = false
    var hasActiveComposing: Boolean = false
        private set

    fun startSession(mode: VoiceTranscriptionMode) {
        reset()
        cumulativeMode = mode == VoiceTranscriptionMode.SMART
    }

    fun reset() {
        cumulativeMode = false
        sessionContext = null
        committedSessionText = ""
        committedRawTranscript = ""
        utteranceContext = null
        pendingFinalCommitEcho = false
        hasActiveComposing = false
    }

    fun onInterimTranscript(sink: EditorSink?, rawText: String) {
        if (sink == null) return
        val cleaned = cleanTranscript(rawText)
        val displayText = if (cumulativeMode && committedRawTranscript.isNotEmpty()) {
            stripCumulativePrefix(committedRawTranscript, cleaned) ?: cleaned
        } else {
            cleaned
        }
        if (displayText.isEmpty()) {
            if (hasActiveComposing) {
                sink.setComposingText("")
                hasActiveComposing = false
            }
            return
        }
        val ctx = utteranceContext ?: captureContext(sink).also {
            utteranceContext = it
            if (cumulativeMode && sessionContext == null) {
                sessionContext = it
            }
        }
        val formatted = formatInsertion(ctx, displayText)
        sink.setComposingText(formatted)
        hasActiveComposing = true
    }

    fun onFinalTranscript(sink: EditorSink?, rawText: String) {
        if (sink == null) {
            utteranceContext = null
            hasActiveComposing = false
            committedSessionText = ""
            if (committedRawTranscript.isEmpty()) {
                sessionContext = null
            }
            return
        }
        val cleaned = cleanTranscript(rawText)
        if (cleaned.isEmpty()) {
            if (hasActiveComposing) {
                sink.finishComposingText()
                utteranceContext = null
                hasActiveComposing = false
                if (cumulativeMode) {
                    committedSessionText = ""
                    if (committedRawTranscript.isEmpty()) {
                        sessionContext = null
                    }
                }
                pendingFinalCommitEcho = true
                onTextCommitted()
            }
            return
        }

        if (cumulativeMode) {
            applyCumulativeFinal(sink, cleaned)
            return
        }

        val ctx = utteranceContext ?: captureContext(sink)
        val formatted = formatInsertion(ctx, cleaned)
        sink.commitText(formatted)
        utteranceContext = null
        hasActiveComposing = false
        pendingFinalCommitEcho = true
        onTextCommitted()
    }

    fun flushPendingComposing(sink: EditorSink?) {
        if (!hasActiveComposing) {
            utteranceContext = null
            return
        }
        sink?.finishComposingText()
        utteranceContext = null
        hasActiveComposing = false
        if (cumulativeMode) {
            committedSessionText = ""
            if (committedRawTranscript.isEmpty()) {
                sessionContext = null
            }
        }
        pendingFinalCommitEcho = true
        onTextCommitted()
    }

    fun endSession(sink: EditorSink?) {
        val hadComposing = hasActiveComposing
        flushPendingComposing(sink)
        reset()
        if (hadComposing) {
            pendingFinalCommitEcho = true
        }
    }

    fun onEditorEdited() {
        committedSessionText = ""
        if (committedRawTranscript.isEmpty()) {
            sessionContext = null
        }
    }

    fun onExternalCursorResetIfNoComposing(candidatesStart: Int, candidatesEnd: Int) {
        if (candidatesStart >= 0 || candidatesEnd >= 0) {
            pendingFinalCommitEcho = false
            return
        }
        if (pendingFinalCommitEcho) {
            pendingFinalCommitEcho = false
            return
        }
        if (hasActiveComposing) {
            utteranceContext = null
            hasActiveComposing = false
            committedSessionText = ""
            if (committedRawTranscript.isEmpty()) {
                sessionContext = null
            }
        }
    }

    private fun applyCumulativeFinal(sink: EditorSink, cleaned: String) {
        if (committedRawTranscript.isEmpty()) {
            val ctx = sessionContext ?: utteranceContext ?: captureContext(sink)
            sessionContext = ctx
            val formatted = formatInsertion(ctx, cleaned)
            sink.commitText(formatted)
            committedSessionText = formatted
            committedRawTranscript = cleaned
            utteranceContext = null
            hasActiveComposing = false
            pendingFinalCommitEcho = true
            onTextCommitted()
            return
        }

        val baseCtx = sessionContext ?: BeforeContext(prefix = "", hadSelection = false)
        val newFullFormatted = formatInsertion(baseCtx, cleaned)
        val prevCommitted = committedSessionText

        var editorMutated = false
        sink.beginBatchEdit()
        try {
            // Clear active composing first so textBeforeCursor reads committed text directly.
            if (hasActiveComposing) {
                sink.commitText("")
                hasActiveComposing = false
                editorMutated = true
            }

            val prefixLen = commonPrefixLength(prevCommitted, newFullFormatted)
            val deleteCount = prevCommitted.length - prefixLen
            val suffix = newFullFormatted.substring(prefixLen)

            val canReconcileInPlace = prevCommitted.isNotEmpty() &&
                !sink.hasSelection() &&
                editorMatchesCommittedTail(sink, prevCommitted, deleteCount)

            if (canReconcileInPlace) {
                if (deleteCount > 0) {
                    sink.deleteSurroundingText(deleteCount, 0)
                    editorMutated = true
                }
                if (suffix.isNotEmpty()) {
                    sink.commitText(suffix)
                    editorMutated = true
                }
                committedSessionText = newFullFormatted
            } else {
                // Cursor moved, selection active, or user edited prior text: insert only the newly spoken delta.
                val delta = extractDetachedDelta(committedRawTranscript, cleaned)
                if (delta.isNotEmpty()) {
                    val freshCtx = captureContext(sink)
                    sink.commitText(formatInsertion(freshCtx, delta))
                    editorMutated = true
                }
                committedSessionText = ""
            }
        } finally {
            sink.endBatchEdit()
        }

        committedRawTranscript = cleaned
        utteranceContext = null
        hasActiveComposing = false
        if (editorMutated) {
            pendingFinalCommitEcho = true
            onTextCommitted()
        }
    }

    private fun editorMatchesCommittedTail(
        sink: EditorSink,
        prevCommitted: String,
        deleteCount: Int,
    ): Boolean {
        val verifyLen = minOf(prevCommitted.length, maxOf(deleteCount, VERIFY_TAIL_CHARS))
        val expectedTail = prevCommitted.substring(prevCommitted.length - verifyLen)
        val actualBefore = sink.textBeforeCursor(verifyLen)?.toString()
        if (actualBefore == null) {
            // Never delete blindly when the editor cannot report text before cursor; pure append is still safe.
            return deleteCount == 0
        }
        return actualBefore.endsWith(expectedTail)
    }

    private fun captureContext(sink: EditorSink): BeforeContext {
        val hadSelection = sink.hasSelection()
        val before = sink.textBeforeCursor(LOOKBACK_CHARS)?.toString().orEmpty()
        return BeforeContext(prefix = before, hadSelection = hadSelection)
    }

    private fun formatInsertion(ctx: BeforeContext, cleanedTranscript: String): String {
        val prependSpace = !ctx.hadSelection && shouldPrependSpace(ctx.prefix, cleanedTranscript)
        return if (prependSpace) " $cleanedTranscript" else cleanedTranscript
    }

    companion object {
        private const val LOOKBACK_CHARS = 16
        private const val VERIFY_TAIL_CHARS = 64

        private val NO_SPACE_AFTER_CHARS = charArrayOf(
            '(', '[', '{', '«', '“', '„', '/',
        )

        private val NO_SPACE_BEFORE_CHARS = charArrayOf(
            '.', ',', '!', '?', ':', ';', '…', ')', ']', '}', '»', '”',
        )

        private val TRAILING_SENTENCE_PUNCT = charArrayOf(
            '.', ',', '!', '?', ':', ';', '…',
        )

        fun cleanTranscript(raw: String): String =
            raw.trim { it == ' ' || it == '\t' || it == '\r' }

        fun shouldPrependSpace(beforeCursor: CharSequence?, incoming: String): Boolean {
            if (beforeCursor.isNullOrEmpty() || incoming.isEmpty()) return false
            val prev = beforeCursor[beforeCursor.length - 1]
            if (prev.isWhitespace() || NO_SPACE_AFTER_CHARS.contains(prev)) return false
            val next = incoming[0]
            if (next.isWhitespace() || NO_SPACE_BEFORE_CHARS.contains(next)) return false
            return true
        }

        internal fun commonPrefixLength(a: String, b: String): Int {
            val limit = minOf(a.length, b.length)
            var i = 0
            while (i < limit && a[i] == b[i]) {
                i++
            }
            if (i > 0 && a[i - 1].isHighSurrogate()) {
                i--
            }
            return i
        }

        /**
         * If [candidate] begins with [previous] (exact or matching without trailing sentence
         * punctuation on a non-alphanumeric boundary), returns the remaining suffix with leading
         * horizontal whitespace trimmed; otherwise returns `null`.
         */
        internal fun stripCumulativePrefix(previous: String, candidate: String): String? {
            if (previous.isEmpty() || candidate.isEmpty()) return null
            if (candidate.startsWith(previous) && isBoundaryAfter(previous, candidate, previous.length)) {
                return cleanTranscript(candidate.substring(previous.length))
            }
            val stem = previous.trimEnd { TRAILING_SENTENCE_PUNCT.contains(it) }
            if (stem.isNotEmpty() &&
                stem.length < previous.length &&
                candidate.startsWith(stem) &&
                isBoundaryAfter(stem, candidate, stem.length)
            ) {
                var restStart = stem.length
                while (restStart < candidate.length &&
                    TRAILING_SENTENCE_PUNCT.contains(candidate[restStart])
                ) {
                    restStart++
                }
                return cleanTranscript(candidate.substring(restStart))
            }
            return null
        }

        /**
         * Extracts only the newly appended suffix from a cumulative `SMART` transcript when the
         * editor is detached (after manual Backspace/cursor move/selection), avoiding duplicating
         * earlier turns even if Gemini retroactively adjusted punctuation or wording.
         */
        internal fun extractDetachedDelta(previous: String, candidate: String): String {
            stripCumulativePrefix(previous, candidate)?.let { return it }
            if (candidate.equals(previous, ignoreCase = true)) return ""

            // Anchor on the trailing 2-word (or 1-word) phrase of `previous` in `candidate`.
            val tailWords = WORD_REGEX.findAll(previous).map { it.value }.toList()
            val anchors = buildList {
                if (tailWords.size >= 2) {
                    add(tailWords[tailWords.size - 2] + " " + tailWords.last())
                }
                if (tailWords.isNotEmpty()) {
                    add(tailWords.last())
                }
            }
            for (anchor in anchors) {
                var idx = candidate.lastIndexOf(anchor, ignoreCase = true)
                while (idx >= 0) {
                    val end = idx + anchor.length
                    val startOk = idx == 0 || !candidate[idx - 1].isLetterOrDigit()
                    val endOk = end == candidate.length || !candidate[end].isLetterOrDigit()
                    if (startOk && endOk) {
                        var restStart = end
                        while (restStart < candidate.length &&
                            TRAILING_SENTENCE_PUNCT.contains(candidate[restStart])
                        ) {
                            restStart++
                        }
                        return cleanTranscript(candidate.substring(restStart))
                    }
                    idx = if (idx > 0) candidate.lastIndexOf(anchor, idx - 1, ignoreCase = true) else -1
                }
            }

            // Fallback when the tail word itself was rewritten: keep only the suffix after the shared word prefix.
            var prefixEnd = commonPrefixLength(previous, candidate)
            while (prefixEnd > 0 && !isBoundaryAfter(previous, candidate, prefixEnd)) {
                prefixEnd--
            }
            return if (prefixEnd > 0) cleanTranscript(candidate.substring(prefixEnd)) else ""
        }

        private val WORD_REGEX = Regex("[\\p{L}\\p{N}]+")

        private fun isBoundaryAfter(prefix: String, candidate: String, index: Int): Boolean =
            index >= candidate.length ||
                !prefix[index - 1].isLetterOrDigit() ||
                !candidate[index].isLetterOrDigit()
    }
}
