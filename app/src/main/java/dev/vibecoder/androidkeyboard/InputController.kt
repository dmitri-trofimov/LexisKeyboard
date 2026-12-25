package dev.vibecoder.androidkeyboard

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import java.text.BreakIterator

class InputController {

    fun commitText(ic: InputConnection?, text: String) {
        ic?.commitText(text, 1)
    }

    fun deleteBackward(ic: InputConnection?) {
        if (ic == null) return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            return
        }
        val before = ic.getTextBeforeCursor(16, 0)
        val deleteLen = computeDeleteLength(before)
        if (deleteLen > 0) {
            ic.deleteSurroundingText(deleteLen, 0)
        } else {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
        }
    }

    fun performEnter(ic: InputConnection?, enterAction: EnterAction) {
        if (ic == null) return
        val imeAction = when (enterAction) {
            EnterAction.SEARCH -> EditorInfo.IME_ACTION_SEARCH
            EnterAction.GO -> EditorInfo.IME_ACTION_GO
            EnterAction.SEND -> EditorInfo.IME_ACTION_SEND
            EnterAction.NEXT -> EditorInfo.IME_ACTION_NEXT
            EnterAction.DONE -> EditorInfo.IME_ACTION_DONE
            EnterAction.NEWLINE -> EditorInfo.IME_ACTION_NONE
        }
        if (imeAction != EditorInfo.IME_ACTION_NONE && ic.performEditorAction(imeAction)) {
            return
        }
        ic.commitText("\n", 1)
    }

    companion object {
        fun computeDeleteLength(textBeforeCursor: CharSequence?): Int {
            if (textBeforeCursor.isNullOrEmpty()) return 0
            val text = textBeforeCursor.toString()
            val iterator = BreakIterator.getCharacterInstance()
            iterator.setText(text)
            val end = iterator.last()
            val prev = iterator.previous()
            if (prev != BreakIterator.DONE && end > prev) {
                return end - prev
            }
            val lastChar = text[text.length - 1]
            return if (Character.isLowSurrogate(lastChar) && text.length >= 2) 2 else 1
        }
    }
}
