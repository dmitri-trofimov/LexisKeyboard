package dev.vibecoder.lexiskeyboard

enum class Language(
    val spaceLabel: String,
    val pasteLabel: String,
    val copyLabel: String,
    val cutLabel: String,
    val clipboardEmptyLabel: String,
    val clearLabel: String,
    val templatesEmptyLabel: String,
    val manageTemplatesLabel: String,
) {
    EN(
        spaceLabel = "English",
        pasteLabel = "Paste",
        copyLabel = "Copy",
        cutLabel = "Cut",
        clipboardEmptyLabel = "Clipboard is empty",
        clearLabel = "Clear",
        templatesEmptyLabel = "No saved templates",
        manageTemplatesLabel = "Manage",
    ),
    RU(
        spaceLabel = "Русский",
        pasteLabel = "Вставить",
        copyLabel = "Копировать",
        cutLabel = "Вырезать",
        clipboardEmptyLabel = "Буфер обмена пуст",
        clearLabel = "Очистить",
        templatesEmptyLabel = "Нет сохранённых шаблонов",
        manageTemplatesLabel = "Настроить",
    ),
}

enum class AiTranslateTarget(
    val label: String,
    val promptLanguageName: String,
) {
    ET(label = "Eesti", promptLanguageName = "Estonian"),
    EN(label = "English", promptLanguageName = "English"),
    RU(label = "Русский", promptLanguageName = "Russian"),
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

enum class ToolbarTool {
    SETTINGS,
    ADD_TO_DICTIONARY,
    AI_PROOFREAD,
    CLIPBOARD_HISTORY,
    TEMPLATES,
    VOICE_INPUT,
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
    val alternates: List<String> = emptyList(),
) {
    init {
        require(rows.isNotEmpty() && rows.all { it.isNotEmpty() }) {
            "PopupSpec must contain at least one non-empty row"
        }
    }

    data class ResolvedLayout(
        val rows: List<List<String>>,
        val defaultRow: Int,
        val defaultCol: Int,
        val popupLeft: Float,
        val popupWidth: Int,
        val innerWidth: Float,
    ) {
        fun charAt(row: Int, col: Int): String {
            val safeRow = row.coerceIn(0, rows.lastIndex)
            val safeCol = col.coerceIn(0, rows[safeRow].lastIndex)
            return rows[safeRow][safeCol]
        }

        /**
         * Resolves the highlighted `(row, col)` cell for a pointer position, or returns `null`
         * when the user has dragged far enough outside the picker / anchor key to cancel input.
         */
        fun resolveCell(
            pointerX: Float,
            pointerY: Float,
            popupTop: Float,
            cellHeightPx: Float,
            padPx: Float,
            anchorKeyBottom: Float,
            originY: Float,
            density: Float,
        ): Pair<Int, Int>? {
            val outerMarginPx = Theme.POPUP_CANCEL_OUTER_MARGIN_DP * density
            val bottomCancelY = maxOf(
                anchorKeyBottom + Theme.POPUP_CANCEL_BOTTOM_MARGIN_DP * density,
                originY + Theme.POPUP_CANCEL_ORIGIN_DOWN_DP * density,
            )
            if (pointerY > bottomCancelY ||
                pointerY < popupTop - outerMarginPx ||
                pointerX < popupLeft - outerMarginPx ||
                pointerX > popupLeft + popupWidth + outerMarginPx
            ) {
                return null
            }
            val rowCount = rows.size
            val row = if (rowCount == 1) {
                0
            } else {
                val relY = pointerY - (popupTop + padPx)
                kotlin.math.floor(relY / cellHeightPx).toInt().coerceIn(0, rowCount - 1)
            }
            val cols = rows[row].size
            val rowCellW = innerWidth / cols
            val relX = pointerX - (popupLeft + padPx)
            val col = kotlin.math.floor(relX / rowCellW).toInt().coerceIn(0, cols - 1)
            return row to col
        }
    }

    fun charAt(row: Int, col: Int): String {
        val safeRow = row.coerceIn(0, rows.lastIndex)
        val safeCol = col.coerceIn(0, rows[safeRow].lastIndex)
        return rows[safeRow][safeCol]
    }

    fun maxColumnsForSizing(): Int =
        if (alternates.isEmpty()) {
            rows.maxOf { it.size }
        } else if (alternates.size <= MAX_SINGLE_ROW_ALTERNATES) {
            alternates.size
        } else {
            (alternates.size + 1) / 2
        }

    /**
     * Arranges [alternates] into a 1- or 2-row grid anchored above [keyCenterX] so the primary
     * alternate sits directly over the pressed key and secondary alternates fan toward the
     * roomier interior of the keyboard. Explicit grids (empty [alternates]) preserve [rows].
     */
    fun resolveForKey(
        keyCenterX: Float,
        containerWidth: Float,
        cellWidthPx: Float,
        padPx: Float,
        marginPx: Float,
    ): ResolvedLayout {
        val maxCols = maxColumnsForSizing()
        val innerWidth = maxCols * cellWidthPx
        val popupWidth = kotlin.math.round(innerWidth + 2f * padPx).toInt()
        val maxLeft = (containerWidth - popupWidth - marginPx).coerceAtLeast(marginPx)

        if (alternates.isEmpty()) {
            val safeRow = defaultRow.coerceIn(0, rows.lastIndex)
            val safeCol = defaultCol.coerceIn(0, rows[safeRow].lastIndex)
            val popupLeft = (keyCenterX - popupWidth * 0.5f).coerceIn(marginPx, maxLeft)
            return ResolvedLayout(
                rows = rows,
                defaultRow = safeRow,
                defaultCol = safeCol,
                popupLeft = popupLeft,
                popupWidth = popupWidth,
                innerWidth = innerWidth,
            )
        }

        val total = alternates.size
        val bottomCount = maxCols
        val topCount = if (total <= MAX_SINGLE_ROW_ALTERNATES) 0 else total - bottomCount

        if (bottomCount == 1) {
            val popupLeft = (keyCenterX - popupWidth * 0.5f).coerceIn(marginPx, maxLeft)
            return ResolvedLayout(
                rows = listOf(listOf(alternates[0])),
                defaultRow = 0,
                defaultCol = 0,
                popupLeft = popupLeft,
                popupWidth = popupWidth,
                innerWidth = innerWidth,
            )
        }

        val ratio = if (containerWidth > 0f) (keyCenterX / containerWidth).coerceIn(0f, 1f) else 0.5f
        val targetCol = kotlin.math.round(ratio * (bottomCount - 1)).toInt().coerceIn(0, bottomCount - 1)
        val desiredLeft = keyCenterX - (padPx + (targetCol + 0.5f) * cellWidthPx)
        val popupLeft = desiredLeft.coerceIn(marginPx, maxLeft)
        val anchorCol = kotlin.math.floor((keyCenterX - (popupLeft + padPx)) / cellWidthPx)
            .toInt()
            .coerceIn(0, bottomCount - 1)
        val preferLeftFirst = keyCenterX > containerWidth * 0.5f

        val bottomOrder = outwardColumnOrder(bottomCount, anchorCol, preferLeftFirst)
        val bottomRow = MutableList(bottomCount) { "" }
        for (i in 0 until bottomCount) {
            bottomRow[bottomOrder[i]] = alternates[i]
        }

        if (topCount == 0) {
            return ResolvedLayout(
                rows = listOf(bottomRow),
                defaultRow = 0,
                defaultCol = anchorCol,
                popupLeft = popupLeft,
                popupWidth = popupWidth,
                innerWidth = innerWidth,
            )
        }

        val topCellW = innerWidth / topCount
        val topAnchorCol = kotlin.math.floor((keyCenterX - (popupLeft + padPx)) / topCellW)
            .toInt()
            .coerceIn(0, topCount - 1)
        val topOrder = outwardColumnOrder(topCount, topAnchorCol, preferLeftFirst)
        val topRow = MutableList(topCount) { "" }
        for (i in 0 until topCount) {
            topRow[topOrder[i]] = alternates[bottomCount + i]
        }

        return ResolvedLayout(
            rows = listOf(topRow, bottomRow),
            defaultRow = 1,
            defaultCol = anchorCol,
            popupLeft = popupLeft,
            popupWidth = popupWidth,
            innerWidth = innerWidth,
        )
    }

    companion object {
        const val MAX_SINGLE_ROW_ALTERNATES: Int = 5

        fun ofAlternates(items: List<String>): PopupSpec {
            require(items.isNotEmpty()) { "Alternates must not be empty" }
            return PopupSpec(
                rows = listOf(items),
                defaultRow = 0,
                defaultCol = 0,
                alternates = items,
            )
        }

        private fun outwardColumnOrder(
            count: Int,
            anchor: Int,
            preferLeftFirst: Boolean,
        ): IntArray {
            val result = IntArray(count)
            var idx = 0
            result[idx++] = anchor
            var step = 1
            while (idx < count) {
                val first = if (preferLeftFirst) anchor - step else anchor + step
                val second = if (preferLeftFirst) anchor + step else anchor - step
                if (first in 0 until count) result[idx++] = first
                if (second in 0 until count) result[idx++] = second
                step++
            }
            return result
        }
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
