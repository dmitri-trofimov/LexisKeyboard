package dev.vibecoder.lexiskeyboard

enum class Language(
    val spaceLabel: String,
    val pasteLabel: String,
    val clipboardEmptyLabel: String,
    val clearLabel: String,
) {
    EN(
        spaceLabel = "English",
        pasteLabel = "Paste",
        clipboardEmptyLabel = "Clipboard is empty",
        clearLabel = "Clear",
    ),
    RU(
        spaceLabel = "Русский",
        pasteLabel = "Вставить",
        clipboardEmptyLabel = "Буфер обмена пуст",
        clearLabel = "Очистить",
    ),
}

enum class ShiftState {
    LOWER,
    SHIFTED,
    CAPS_LOCK,
}

enum class KeyboardPage {
    LETTERS,
    SYMBOLS_1,
    SYMBOLS_2,
    NUMPAD,
}

enum class KeyStyle {
    CHARACTER,
    DIGIT,
    PUNCTUATION,
    SPACE,
    MODIFIER,
    ENTER,
}

enum class EnterAction {
    NEWLINE,
    SEARCH,
    GO,
    SEND,
    NEXT,
    DONE,
}

enum class KeyIcon {
    NONE,
    SHIFT,
    BACKSPACE,
    GLOBE,
    ENTER,
    SPACE_SYMBOL,
    NUMPAD_1234,
}

sealed class KeyAction {
    data class CommitText(val text: String) : KeyAction()
    data object Shift : KeyAction()
    data object Backspace : KeyAction()
    data object ToggleLanguage : KeyAction()
    data object SwitchToSymbols1 : KeyAction()
    data object SwitchToSymbols2 : KeyAction()
    data object SwitchToLetters : KeyAction()
    data object SwitchToNumpad : KeyAction()
    data object Space : KeyAction()
    data object Enter : KeyAction()
}

data class PopupSpec(
    val rows: List<List<String>>,
    val defaultRow: Int = 0,
    val defaultCol: Int = 0,
) {
    init {
        require(rows.isNotEmpty() && rows.all { it.isNotEmpty() }) {
            "PopupSpec must contain at least one non-empty row"
        }
    }

    fun charAt(row: Int, col: Int): String {
        val safeRow = row.coerceIn(0, rows.lastIndex)
        val safeCol = col.coerceIn(0, rows[safeRow].lastIndex)
        return rows[safeRow][safeCol]
    }
}

data class KeySpec(
    val label: String,
    val action: KeyAction,
    val style: KeyStyle = KeyStyle.CHARACTER,
    val weight: Float = 1f,
    val hint: String? = null,
    val icon: KeyIcon = KeyIcon.NONE,
    val popup: PopupSpec? = null,
    val showTapPreview: Boolean = true,
    val textSizeDp: Float? = null,
    val extraGapLeftDp: Float = 0f,
    val extraGapRightDp: Float = 0f,
)

data class RowSpec(
    val keys: List<KeySpec>,
    val sideInsetDp: Float = Theme.SIDE_MARGIN_DP,
    val keyGapDp: Float = Theme.KEY_GAP_DEFAULT_DP,
    val heightDp: Float = Theme.ROW_HEIGHT_DP,
)
