package dev.vibecoder.lexiskeyboard

data class ClipboardEntry(
    val id: Long,
    val text: String,
    val timestampMs: Long,
)

class ClipboardController(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val maxHistoryItems: Int = MAX_HISTORY_ITEMS,
    private val maxEntryChars: Int = MAX_ENTRY_CHARS,
    private val quickPasteTtlMs: Long = Theme.QUICK_PASTE_TTL_MS,
) {
    private val history = ArrayList<ClipboardEntry>(maxHistoryItems)
    private var nextEntryId: Long = 1L

    private var hasActiveSystemClip: Boolean = false
    private var activeClipTimestampMs: Long = Long.MIN_VALUE
    private var activeClipStoredText: String? = null
    private var quickPasteConsumed: Boolean = true

    private var lastSeenClipTimestampMs: Long = Long.MIN_VALUE
    private var lastSeenUntimestampedText: String? = null
    private var lastSeenWasSensitive: Boolean = false

    val entries: List<ClipboardEntry>
        get() = history.toList()

    fun shouldInspectPassiveTextClip(clipTimestampMs: Long): Boolean {
        if (clipTimestampMs <= 0L) return true
        return clipTimestampMs != lastSeenClipTimestampMs || lastSeenWasSensitive
    }

    fun onTextSystemClip(
        rawText: String,
        clipTimestampMs: Long,
        isChangeEvent: Boolean,
    ) {
        if (rawText.isBlank()) {
            onSystemClipboardCleared()
            return
        }

        if (!isChangeEvent) {
            val alreadyIngestedByTimestamp = clipTimestampMs > 0L &&
                clipTimestampMs == lastSeenClipTimestampMs &&
                !lastSeenWasSensitive
            val alreadyIngestedUntimestamped = clipTimestampMs <= 0L &&
                rawText == lastSeenUntimestampedText &&
                !lastSeenWasSensitive
            if (alreadyIngestedByTimestamp || alreadyIngestedUntimestamped) {
                return
            }
        }

        val now = clockMs()
        val effectiveTimestamp = if (clipTimestampMs > 0L) clipTimestampMs else now
        val storedText = if (rawText.length > maxEntryChars) {
            rawText.substring(0, maxEntryChars)
        } else {
            rawText
        }

        lastSeenClipTimestampMs = clipTimestampMs
        lastSeenUntimestampedText = if (clipTimestampMs <= 0L) rawText else null
        lastSeenWasSensitive = false

        hasActiveSystemClip = true
        activeClipTimestampMs = effectiveTimestamp
        activeClipStoredText = storedText
        quickPasteConsumed = false

        val existingIndex = history.indexOfFirst { it.text == storedText }
        val entryId = if (existingIndex >= 0) {
            history.removeAt(existingIndex).id
        } else {
            nextEntryId++
        }
        history.add(
            0,
            ClipboardEntry(
                id = entryId,
                text = storedText,
                timestampMs = effectiveTimestamp,
            ),
        )
        while (history.size > maxHistoryItems) {
            history.removeAt(history.lastIndex)
        }
    }

    fun onSensitiveSystemClip(
        clipTimestampMs: Long,
        isChangeEvent: Boolean,
    ) {
        if (!isChangeEvent &&
            lastSeenWasSensitive &&
            clipTimestampMs > 0L &&
            clipTimestampMs == lastSeenClipTimestampMs
        ) {
            return
        }

        val now = clockMs()
        val effectiveTimestamp = if (clipTimestampMs > 0L) clipTimestampMs else now

        lastSeenClipTimestampMs = clipTimestampMs
        lastSeenUntimestampedText = null
        lastSeenWasSensitive = true

        hasActiveSystemClip = true
        activeClipTimestampMs = effectiveTimestamp
        activeClipStoredText = null
        quickPasteConsumed = false
    }

    fun onSystemClipboardCleared() {
        hasActiveSystemClip = false
        activeClipStoredText = null
        quickPasteConsumed = true
        lastSeenClipTimestampMs = Long.MIN_VALUE
        lastSeenUntimestampedText = null
        lastSeenWasSensitive = false
    }

    fun isQuickPasteVisible(nowMs: Long = clockMs()): Boolean {
        if (!hasActiveSystemClip || quickPasteConsumed) return false
        val ageMs = (nowMs - activeClipTimestampMs).coerceAtLeast(0L)
        return ageMs <= quickPasteTtlMs
    }

    fun remainingQuickPasteMs(nowMs: Long = clockMs()): Long {
        if (!isQuickPasteVisible(nowMs)) return 0L
        val ageMs = (nowMs - activeClipTimestampMs).coerceAtLeast(0L)
        return (quickPasteTtlMs - ageMs).coerceAtLeast(0L)
    }

    fun consumeQuickPaste() {
        quickPasteConsumed = true
    }

    fun onHistoryEntryPasted(text: String) {
        if (activeClipStoredText != null && activeClipStoredText == text) {
            quickPasteConsumed = true
        }
    }

    fun removeEntry(id: Long): Boolean {
        val idx = history.indexOfFirst { it.id == id }
        if (idx < 0) return false
        val removed = history.removeAt(idx)
        if (activeClipStoredText != null && activeClipStoredText == removed.text) {
            quickPasteConsumed = true
        }
        return true
    }

    fun clearHistory() {
        history.clear()
        quickPasteConsumed = true
    }

    companion object {
        const val MAX_HISTORY_ITEMS: Int = 10
        const val MAX_ENTRY_CHARS: Int = 4_000
    }
}
