package dev.vibecoder.lexiskeyboard

/**
 * Applies live interim hypotheses (`setComposingText`) and finalized utterances (`commitText`)
 * from Gemini Live Transcription into the target editor with smart inter-utterance spacing.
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
    }

    private data class BeforeContext(
        val prefix: String,
        val hadSelection: Boolean,
    )

    private var utteranceContext: BeforeContext? = null
    var hasActiveComposing: Boolean = false
        private set

    fun reset() {
        utteranceContext = null
        hasActiveComposing = false
    }

    fun onInterimTranscript(sink: EditorSink?, rawText: String) {
        if (sink == null) return
        val cleaned = cleanTranscript(rawText)
        if (cleaned.isEmpty()) {
            if (hasActiveComposing) {
                sink.setComposingText("")
                hasActiveComposing = false
            }
            return
        }
        val ctx = utteranceContext ?: captureContext(sink).also { utteranceContext = it }
        val formatted = formatInsertion(ctx, cleaned)
        sink.setComposingText(formatted)
        hasActiveComposing = true
    }

    fun onFinalTranscript(sink: EditorSink?, rawText: String) {
        if (sink == null) {
            reset()
            return
        }
        val cleaned = cleanTranscript(rawText)
        if (cleaned.isEmpty()) {
            if (hasActiveComposing) {
                sink.finishComposingText()
                reset()
                onTextCommitted()
            }
            return
        }
        val ctx = utteranceContext ?: captureContext(sink)
        val formatted = formatInsertion(ctx, cleaned)
        sink.commitText(formatted)
        reset()
        onTextCommitted()
    }

    fun flushPendingComposing(sink: EditorSink?) {
        if (!hasActiveComposing) {
            utteranceContext = null
            return
        }
        sink?.finishComposingText()
        reset()
        onTextCommitted()
    }

    fun onExternalCursorResetIfNoComposing(candidatesStart: Int, candidatesEnd: Int) {
        if (hasActiveComposing && candidatesStart < 0 && candidatesEnd < 0) {
            reset()
        }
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

        private val NO_SPACE_AFTER_CHARS = charArrayOf(
            '(', '[', '{', '«', '“', '„', '/',
        )

        private val NO_SPACE_BEFORE_CHARS = charArrayOf(
            '.', ',', '!', '?', ':', ';', '…', ')', ']', '}', '»', '”',
        )

        fun cleanTranscript(raw: String): String {
            var start = 0
            var end = raw.length
            while (start < end && (raw[start] == ' ' || raw[start] == '\t' || raw[start] == '\r')) {
                start++
            }
            while (end > start && (raw[end - 1] == ' ' || raw[end - 1] == '\t' || raw[end - 1] == '\r')) {
                end--
            }
            return if (start == 0 && end == raw.length) raw else raw.substring(start, end)
        }

        fun shouldPrependSpace(beforeCursor: CharSequence?, incoming: String): Boolean {
            if (beforeCursor.isNullOrEmpty() || incoming.isEmpty()) return false
            val prev = beforeCursor[beforeCursor.length - 1]
            if (prev.isWhitespace() || NO_SPACE_AFTER_CHARS.contains(prev)) return false
            val next = incoming[0]
            if (next.isWhitespace() || NO_SPACE_BEFORE_CHARS.contains(next)) return false
            return true
        }
    }
}
