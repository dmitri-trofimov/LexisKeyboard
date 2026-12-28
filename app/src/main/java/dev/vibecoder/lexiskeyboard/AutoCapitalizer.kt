package dev.vibecoder.lexiskeyboard

/**
 * Pure-Kotlin auto-capitalization rules matching Android/Gboard sentence, word, and character
 * capitalization semantics with support for `.`, `!`, `?`, `…`, and Unicode quotes/brackets.
 */
object AutoCapitalizer {

    const val MAX_LOOKBACK_CHARS: Int = 64

    // Android InputType bitmasks mirrored as pure constants for JVM unit tests
    const val TYPE_MASK_CLASS: Int = 0x0000000f
    const val TYPE_MASK_VARIATION: Int = 0x00000ff0

    const val TYPE_CLASS_TEXT: Int = 0x00000001

    const val TYPE_TEXT_VARIATION_URI: Int = 0x00000010
    const val TYPE_TEXT_VARIATION_EMAIL_ADDRESS: Int = 0x00000020
    const val TYPE_TEXT_VARIATION_PASSWORD: Int = 0x00000080
    const val TYPE_TEXT_VARIATION_VISIBLE_PASSWORD: Int = 0x00000090
    const val TYPE_TEXT_VARIATION_FILTER: Int = 0x000000b0
    const val TYPE_TEXT_VARIATION_PHONETIC: Int = 0x000000c0
    const val TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS: Int = 0x000000d0
    const val TYPE_TEXT_VARIATION_WEB_PASSWORD: Int = 0x000000e0

    const val TYPE_TEXT_FLAG_CAP_CHARACTERS: Int = 0x00001000
    const val TYPE_TEXT_FLAG_CAP_WORDS: Int = 0x00002000
    const val TYPE_TEXT_FLAG_CAP_SENTENCES: Int = 0x00004000
    const val CAP_MODE_MASK: Int =
        TYPE_TEXT_FLAG_CAP_CHARACTERS or TYPE_TEXT_FLAG_CAP_WORDS or TYPE_TEXT_FLAG_CAP_SENTENCES

    enum class Evaluation {
        CAPITALIZE,
        LOWERCASE,
        INDETERMINATE,
    }

    /**
     * Extracts the effective capitalization flags requested by the target input field,
     * suppressing auto-capitalization in non-text and technical/credential variations.
     */
    fun effectiveCapsMode(inputType: Int): Int {
        if ((inputType and TYPE_MASK_CLASS) != TYPE_CLASS_TEXT) return 0
        val variation = inputType and TYPE_MASK_VARIATION
        if (isSuppressedVariation(variation)) return 0
        return inputType and CAP_MODE_MASK
    }

    /**
     * Evaluates whether the next typed letter should be capitalized given the text immediately
     * preceding the cursor (or start of selection).
     *
     * Returns [Evaluation.INDETERMINATE] only when [isPrefixTruncated] is true and the entire
     * available lookback slice consists solely of whitespace and opening punctuation, in which
     * case the caller should fall back to `InputConnection.getCursorCapsMode`.
     */
    fun evaluate(
        textBeforeCursor: CharSequence,
        reqModes: Int,
        isPrefixTruncated: Boolean = false,
    ): Evaluation {
        if (reqModes == 0) return Evaluation.LOWERCASE
        if ((reqModes and TYPE_TEXT_FLAG_CAP_CHARACTERS) != 0) return Evaluation.CAPITALIZE

        var i = textBeforeCursor.length - 1

        // Skip opening quotes/brackets directly before cursor (e.g. "«|", "(|", "Hello. \"|")
        while (i >= 0 && isOpeningPunctuation(textBeforeCursor[i])) {
            i--
        }

        if (i < 0) {
            return if (isPrefixTruncated) Evaluation.INDETERMINATE else Evaluation.CAPITALIZE
        }

        if (isNewline(textBeforeCursor[i])) {
            return Evaluation.CAPITALIZE
        }

        // Must have at least one horizontal whitespace before cursor (or before opening punctuation)
        if (!isHorizontalWhitespace(textBeforeCursor[i])) {
            return Evaluation.LOWERCASE
        }

        if ((reqModes and TYPE_TEXT_FLAG_CAP_WORDS) != 0) {
            return Evaluation.CAPITALIZE
        }

        if ((reqModes and TYPE_TEXT_FLAG_CAP_SENTENCES) == 0) {
            return Evaluation.LOWERCASE
        }

        // Skip all contiguous horizontal whitespace
        while (i >= 0 && isHorizontalWhitespace(textBeforeCursor[i])) {
            i--
        }

        if (i < 0) {
            return if (isPrefixTruncated) Evaluation.INDETERMINATE else Evaluation.CAPITALIZE
        }

        if (isNewline(textBeforeCursor[i])) {
            return Evaluation.CAPITALIZE
        }

        // Skip closing quotes/brackets between sentence terminator and whitespace (e.g. "Hello." , "(Done!) ")
        while (i >= 0 && isClosingPunctuation(textBeforeCursor[i])) {
            i--
        }

        if (i < 0) {
            return Evaluation.LOWERCASE
        }

        return if (isSentenceTerminator(textBeforeCursor[i])) {
            Evaluation.CAPITALIZE
        } else {
            Evaluation.LOWERCASE
        }
    }

    fun shouldCapitalize(
        textBeforeCursor: CharSequence,
        reqModes: Int,
    ): Boolean = evaluate(textBeforeCursor, reqModes) == Evaluation.CAPITALIZE

    /**
     * Returns true when committing [text] might put the cursor into a sentence/word-start boundary
     * (whitespace, newline, or opening quote/bracket), requiring lookback evaluation.
     */
    fun mayTriggerBoundaryAfterCommit(text: String): Boolean {
        if (text.isEmpty()) return false
        val last = text[text.length - 1]
        return isNewline(last) || isHorizontalWhitespace(last) || isOpeningPunctuation(last)
    }

    internal fun isSuppressedVariation(variation: Int): Boolean = when (variation) {
        TYPE_TEXT_VARIATION_URI,
        TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
        TYPE_TEXT_VARIATION_PASSWORD,
        TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
        TYPE_TEXT_VARIATION_FILTER,
        TYPE_TEXT_VARIATION_PHONETIC,
        TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        TYPE_TEXT_VARIATION_WEB_PASSWORD,
        -> true
        else -> false
    }

    private fun isNewline(c: Char): Boolean = c == '\n' || c == '\r'

    private fun isHorizontalWhitespace(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\u00A0'

    private fun isSentenceTerminator(c: Char): Boolean =
        c == '.' || c == '!' || c == '?' || c == '…'

    private fun isOpeningPunctuation(c: Char): Boolean = when (c) {
        '(', '[', '{', '"', '\'', '«', '“', '‘', '‹' -> true
        else -> false
    }

    private fun isClosingPunctuation(c: Char): Boolean = when (c) {
        ')', ']', '}', '"', '\'', '»', '”', '’', '›' -> true
        else -> false
    }
}
