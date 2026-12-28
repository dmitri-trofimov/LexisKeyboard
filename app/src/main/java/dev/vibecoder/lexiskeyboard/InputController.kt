package dev.vibecoder.lexiskeyboard

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import java.text.BreakIterator

class InputController {

    data class TextPrefix(
        val text: CharSequence,
        val truncated: Boolean,
    )

    fun commitText(ic: InputConnection?, text: String) {
        ic?.commitText(text, 1)
    }

    /**
     * Deletes one grapheme cluster (or the active selection) backward and returns the predicted
     * text prefix before the cursor after deletion, or null if the connection could not be queried.
     */
    fun deleteBackward(ic: InputConnection?): TextPrefix? {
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
        val deleteLen = computeDeleteLength(before)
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
                TextPrefix(it, truncated = it.length >= AutoCapitalizer.MAX_LOOKBACK_CHARS)
            }
        }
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
        fun computeDeleteLength(textBeforeCursor: CharSequence?): Int {
            if (textBeforeCursor.isNullOrEmpty()) return 0
            val text = textBeforeCursor.toString()
            val iterator = BreakIterator.getCharacterInstance()
            iterator.setText(text)
            val end = iterator.last()
            var start = iterator.previous()
            // Ensure ZWJ emoji sequences (e.g. 👨‍👩‍👧) delete as a single cluster even on older ICU/JDK 17
            while (start != BreakIterator.DONE && start > 0 && text[start - 1] == '\u200D') {
                val beforeZwj = iterator.previous()
                if (beforeZwj == BreakIterator.DONE) break
                start = beforeZwj
                if (start > 0) {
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
    }
}
