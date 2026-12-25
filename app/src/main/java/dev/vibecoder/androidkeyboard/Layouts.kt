package dev.vibecoder.androidkeyboard

import java.util.Locale

object Layouts {

    private val numberRow: RowSpec = RowSpec(
        keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").map { digit ->
            KeySpec(
                label = digit,
                action = KeyAction.CommitText(digit),
                style = KeyStyle.DIGIT,
                textSizeDp = Theme.TEXT_DIGIT_DP,
            )
        },
        keyGapDp = 4.57f,
    )

    val periodPopup: PopupSpec = PopupSpec(
        rows = listOf(
            listOf("&", "%", "+", "\"", "-", ":", "'", "@"),
            listOf(";", "/", "(", ")", "#", "!", ",", "?"),
        ),
        defaultRow = 1,
        defaultCol = 6,
    )

    fun buildRows(
        language: Language,
        page: KeyboardPage,
        shiftState: ShiftState,
    ): List<RowSpec> = when (page) {
        KeyboardPage.LETTERS -> when (language) {
            Language.EN -> buildEnglishLetters(shiftState)
            Language.RU -> buildRussianLetters(shiftState)
        }
        KeyboardPage.SYMBOLS_1 -> buildSymbolsPage1(language)
        KeyboardPage.SYMBOLS_2 -> buildSymbolsPage2(language)
        KeyboardPage.NUMPAD -> buildNumpad()
    }

    private fun buildEnglishLetters(shiftState: ShiftState): List<RowSpec> {
        val upper = shiftState != ShiftState.LOWER
        val row2 = RowSpec(
            keys = listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p").map { ch ->
                letterKey(ch, upper = upper)
            },
            keyGapDp = 4.57f,
        )
        val row3 = RowSpec(
            keys = listOf(
                letterKey("a", upper, hint = "@", extras = listOf("@")),
                letterKey("s", upper, hint = "#", extras = listOf("#")),
                letterKey("d", upper, hint = "$", extras = listOf("$", "₽")),
                letterKey("f", upper, hint = "%", extras = listOf("%")),
                letterKey("g", upper, hint = "&", extras = listOf("&")),
                letterKey("h", upper, hint = "-", extras = listOf("-")),
                letterKey("j", upper, hint = "+", extras = listOf("+")),
                letterKey("k", upper, hint = "(", extras = listOf("(")),
                letterKey("l", upper, hint = ")", extras = listOf(")")),
            ),
            sideInsetDp = Theme.EN_ROW3_INSET_DP,
            keyGapDp = Theme.KEY_GAP_TIGHT_DP,
        )
        val row4 = RowSpec(
            keys = buildList {
                add(
                    KeySpec(
                        label = "",
                        action = KeyAction.Shift,
                        style = KeyStyle.MODIFIER,
                        weight = 1.44f,
                        icon = KeyIcon.SHIFT,
                        showTapPreview = false,
                        extraGapRightDp = Theme.EN_ROW4_EXTRA_SIDE_GAP_DP,
                    )
                )
                add(letterKey("z", upper, hint = "*", extras = listOf("*")))
                add(letterKey("x", upper, hint = "\"", extras = listOf("\"")))
                add(letterKey("c", upper, hint = "'", extras = listOf("'")))
                add(letterKey("v", upper, hint = ":", extras = listOf(":")))
                add(letterKey("b", upper, hint = ";", extras = listOf(";")))
                add(letterKey("n", upper, hint = "!", extras = listOf("!")))
                add(letterKey("m", upper, hint = "?", extras = listOf("?")))
                add(
                    KeySpec(
                        label = "",
                        action = KeyAction.Backspace,
                        style = KeyStyle.MODIFIER,
                        weight = 1.44f,
                        icon = KeyIcon.BACKSPACE,
                        showTapPreview = false,
                        extraGapLeftDp = Theme.EN_ROW4_EXTRA_SIDE_GAP_DP,
                    )
                )
            },
            keyGapDp = Theme.KEY_GAP_TIGHT_DP,
        )
        return listOf(numberRow, row2, row3, row4, buildBottomRow(Language.EN, isSymbols = false))
    }

    private fun buildRussianLetters(shiftState: ShiftState): List<RowSpec> {
        val upper = shiftState != ShiftState.LOWER
        val row2 = RowSpec(
            keys = listOf(
                letterKey("й", upper),
                letterKey("ц", upper),
                letterKey("у", upper),
                letterKey("к", upper),
                letterKey("е", upper, hint = "ё", extras = listOf("ё", "é"), caseExtras = true),
                letterKey("н", upper),
                letterKey("г", upper),
                letterKey("ш", upper),
                letterKey("щ", upper),
                letterKey("з", upper),
                letterKey("х", upper),
            ),
            keyGapDp = 4.57f,
        )
        val row3 = RowSpec(
            keys = listOf(
                letterKey("ф", upper, hint = "@", extras = listOf("@")),
                letterKey("ы", upper, hint = "#", extras = listOf("#")),
                letterKey("в", upper, hint = "₽", extras = listOf("₽", "$")),
                letterKey("а", upper, hint = "%", extras = listOf("%")),
                letterKey("п", upper, hint = "&", extras = listOf("&")),
                letterKey("р", upper, hint = "-", extras = listOf("-")),
                letterKey("о", upper, hint = "+", extras = listOf("+")),
                letterKey("л", upper, hint = "(", extras = listOf("(")),
                letterKey("д", upper, hint = ")", extras = listOf(")")),
                letterKey("ж", upper, hint = "/", extras = listOf("/")),
                letterKey("э", upper, hint = "~", extras = listOf("~")),
            ),
            keyGapDp = Theme.KEY_GAP_TIGHT_DP,
        )
        val row4 = RowSpec(
            keys = buildList {
                add(
                    KeySpec(
                        label = "",
                        action = KeyAction.Shift,
                        style = KeyStyle.MODIFIER,
                        weight = 1.30f,
                        icon = KeyIcon.SHIFT,
                        showTapPreview = false,
                    )
                )
                add(letterKey("я", upper, hint = "*", extras = listOf("*")))
                add(letterKey("ч", upper, hint = "\"", extras = listOf("\"")))
                add(letterKey("с", upper, hint = "'", extras = listOf("'")))
                add(letterKey("м", upper, hint = ":", extras = listOf(":")))
                add(letterKey("и", upper, hint = ";", extras = listOf(";")))
                add(letterKey("т", upper, hint = "!", extras = listOf("!")))
                add(letterKey("ь", upper, hint = "ъ", extras = listOf("ъ"), caseExtras = true))
                add(letterKey("б", upper, hint = "?", extras = listOf("?")))
                add(letterKey("ю", upper, hint = "_", extras = listOf("_")))
                add(
                    KeySpec(
                        label = "",
                        action = KeyAction.Backspace,
                        style = KeyStyle.MODIFIER,
                        weight = 1.30f,
                        icon = KeyIcon.BACKSPACE,
                        showTapPreview = false,
                    )
                )
            },
            keyGapDp = 3.62f,
        )
        return listOf(numberRow, row2, row3, row4, buildBottomRow(Language.RU, isSymbols = false))
    }

    private fun buildSymbolsPage1(language: Language): List<RowSpec> {
        val currencyKey = if (language == Language.RU) {
            symKey("₽", hint = "$", extras = listOf("$", "€", "£", "¥"))
        } else {
            symKey("$", hint = "₽", extras = listOf("₽", "€", "£", "¥"))
        }
        val row2 = RowSpec(
            keys = listOf("\\", "<", ">", "«", "»", "{", "}", "[", "]", "=").map { symKey(it) },
            keyGapDp = 4.57f,
        )
        val row3 = RowSpec(
            keys = listOf(
                symKey("&", hint = "§", extras = listOf("§")),
                symKey("#", hint = "№", extras = listOf("№")),
                currencyKey,
                symKey("%", hint = "‰", extras = listOf("‰")),
                symKey("_", hint = "-", extras = listOf("-")),
                symKey("-", hint = "—", extras = listOf("—", "–")),
                symKey("+", hint = "±", extras = listOf("±")),
                symKey("(", hint = "‹", extras = listOf("‹")),
                symKey(")", hint = "›", extras = listOf("›")),
                symKey("/", hint = "\\", extras = listOf("\\")),
            ),
            keyGapDp = Theme.KEY_GAP_TIGHT_DP,
        )
        val row4 = RowSpec(
            keys = listOf(
                KeySpec(
                    label = "=\\<",
                    action = KeyAction.SwitchToSymbols2,
                    style = KeyStyle.MODIFIER,
                    weight = 1.30f,
                    showTapPreview = false,
                    textSizeDp = Theme.TEXT_MOD_DP,
                ),
                symKey("@", hint = "~", extras = listOf("~")),
                symKey("*", hint = "…", extras = listOf("…")),
                symKey("\"", hint = "“", extras = listOf("“", "”", "„", "«", "»")),
                symKey("'", hint = "’", extras = listOf("’", "‘", "`")),
                symKey(":", hint = "{", extras = listOf("{")),
                symKey(";", hint = "}", extras = listOf("}")),
                symKey("!", hint = "¡", extras = listOf("¡")),
                symKey("?", hint = "¿", extras = listOf("¿")),
                KeySpec(
                    label = "",
                    action = KeyAction.Backspace,
                    style = KeyStyle.MODIFIER,
                    weight = 1.30f,
                    icon = KeyIcon.BACKSPACE,
                    showTapPreview = false,
                ),
            ),
            keyGapDp = Theme.KEY_GAP_TIGHT_DP,
        )
        return listOf(numberRow, row2, row3, row4, buildBottomRow(language, isSymbols = true))
    }

    private fun buildSymbolsPage2(language: Language): List<RowSpec> {
        val currencyKey = if (language == Language.RU) {
            symKey("₽", hint = "$", extras = listOf("$", "€", "£", "¥"))
        } else {
            symKey("$", hint = "₽", extras = listOf("₽", "€", "£", "¥"))
        }
        val row2 = RowSpec(
            keys = listOf(
                symKey("&", hint = "§", extras = listOf("§")),
                symKey("#", hint = "№", extras = listOf("№")),
                currencyKey,
                symKey("%"),
                symKey("_", hint = "-", extras = listOf("-")),
                symKey("\"", hint = "«", extras = listOf("«", "“", "”")),
                symKey("'", hint = "»", extras = listOf("»", "’", "`")),
                symKey("(", hint = "‹", extras = listOf("‹")),
                symKey(")", hint = "›", extras = listOf("›")),
                symKey("/", hint = "\\", extras = listOf("\\")),
            ),
            keyGapDp = 4.57f,
        )
        val row3 = RowSpec(
            keys = listOf(
                symKey("×"),
                symKey("÷"),
                symKey("^"),
                symKey("√"),
                symKey("Δ"),
                symKey("-", hint = "—", extras = listOf("—", "–")),
                symKey("+", hint = "±", extras = listOf("±")),
                symKey("<", hint = "≤", extras = listOf("≤")),
                symKey(">", hint = "≥", extras = listOf("≥")),
                symKey("=", hint = "≠", extras = listOf("≠", "≈")),
            ),
            keyGapDp = Theme.KEY_GAP_TIGHT_DP,
        )
        val row4 = RowSpec(
            keys = listOf(
                KeySpec(
                    label = "#1?",
                    action = KeyAction.SwitchToSymbols1,
                    style = KeyStyle.MODIFIER,
                    weight = 1.30f,
                    showTapPreview = false,
                    textSizeDp = Theme.TEXT_MOD_DP,
                ),
                symKey("α", hint = "π", extras = listOf("π")),
                symKey("°", hint = "∅", extras = listOf("∅")),
                symKey("•", hint = "©", extras = listOf("©", "®", "™")),
                symKey("|"),
                symKey("{"),
                symKey("}"),
                symKey("["),
                symKey("]"),
                KeySpec(
                    label = "",
                    action = KeyAction.Backspace,
                    style = KeyStyle.MODIFIER,
                    weight = 1.30f,
                    icon = KeyIcon.BACKSPACE,
                    showTapPreview = false,
                ),
            ),
            keyGapDp = Theme.KEY_GAP_TIGHT_DP,
        )
        return listOf(numberRow, row2, row3, row4, buildBottomRow(language, isSymbols = true))
    }

    private fun buildNumpad(): List<RowSpec> {
        val row1 = RowSpec(
            keys = listOf("(", ")", "<", ">", "≈", "≠", "%", "‰").map { sym ->
                KeySpec(
                    label = sym,
                    action = KeyAction.CommitText(sym),
                    style = KeyStyle.DIGIT,
                    textSizeDp = Theme.TEXT_DIGIT_DP,
                )
            },
            keyGapDp = Theme.KEY_GAP_DEFAULT_DP,
        )
        val row2 = RowSpec(
            keys = listOf(
                numpadOp("+"),
                numpadDigit("1"),
                numpadDigit("2"),
                numpadDigit("3"),
                numpadOp("-"),
            ),
            keyGapDp = Theme.KEY_GAP_DEFAULT_DP,
        )
        val row3 = RowSpec(
            keys = listOf(
                numpadOp("*"),
                numpadDigit("4"),
                numpadDigit("5"),
                numpadDigit("6"),
                KeySpec(
                    label = "",
                    action = KeyAction.Space,
                    style = KeyStyle.MODIFIER,
                    weight = 1.0f,
                    icon = KeyIcon.SPACE_SYMBOL,
                    showTapPreview = false,
                ),
            ),
            keyGapDp = Theme.KEY_GAP_DEFAULT_DP,
        )
        val row4 = RowSpec(
            keys = listOf(
                numpadOp("/"),
                numpadDigit("7"),
                numpadDigit("8"),
                numpadDigit("9"),
                KeySpec(
                    label = "",
                    action = KeyAction.Backspace,
                    style = KeyStyle.MODIFIER,
                    weight = 1.0f,
                    icon = KeyIcon.BACKSPACE,
                    showTapPreview = false,
                ),
            ),
            keyGapDp = Theme.KEY_GAP_DEFAULT_DP,
        )
        val row5 = RowSpec(
            keys = listOf(
                KeySpec(
                    label = "ABC",
                    action = KeyAction.SwitchToLetters,
                    style = KeyStyle.MODIFIER,
                    weight = 1.0f,
                    showTapPreview = false,
                    textSizeDp = Theme.TEXT_MOD_DP,
                ),
                KeySpec(
                    label = "#1?",
                    action = KeyAction.SwitchToSymbols1,
                    style = KeyStyle.MODIFIER,
                    weight = 1.0f,
                    showTapPreview = false,
                    textSizeDp = Theme.TEXT_MOD_DP,
                ),
                KeySpec(
                    label = ",",
                    action = KeyAction.CommitText(","),
                    style = KeyStyle.PUNCTUATION,
                    weight = 1.0f,
                    textSizeDp = Theme.TEXT_DIGIT_DP,
                ),
                numpadDigit("0"),
                KeySpec(
                    label = ".",
                    action = KeyAction.CommitText("."),
                    style = KeyStyle.PUNCTUATION,
                    weight = 1.0f,
                    popup = periodPopup,
                    textSizeDp = Theme.TEXT_DIGIT_DP,
                ),
                numpadOp("="),
                KeySpec(
                    label = "",
                    action = KeyAction.Enter,
                    style = KeyStyle.ENTER,
                    weight = 1.0f,
                    icon = KeyIcon.ENTER,
                    showTapPreview = false,
                ),
            ),
            keyGapDp = Theme.KEY_GAP_DEFAULT_DP,
            heightDp = Theme.BOTTOM_ROW_HEIGHT_DP,
        )
        return listOf(row1, row2, row3, row4, row5)
    }

    private fun buildBottomRow(language: Language, isSymbols: Boolean): RowSpec {
        // Measured widths on 1080px: [130, 109, 87, 444, 87, 163]
        val firstKey = if (isSymbols) {
            KeySpec(
                label = "ABC",
                action = KeyAction.SwitchToLetters,
                style = KeyStyle.MODIFIER,
                weight = 1.30f,
                showTapPreview = false,
                textSizeDp = Theme.TEXT_MOD_DP,
            )
        } else {
            KeySpec(
                label = "#1?",
                action = KeyAction.SwitchToSymbols1,
                style = KeyStyle.MODIFIER,
                weight = 1.30f,
                showTapPreview = false,
                textSizeDp = Theme.TEXT_MOD_DP,
            )
        }
        val secondKey = if (isSymbols) {
            KeySpec(
                label = "",
                action = KeyAction.SwitchToNumpad,
                style = KeyStyle.MODIFIER,
                weight = 1.09f,
                icon = KeyIcon.NUMPAD_1234,
                showTapPreview = false,
            )
        } else {
            KeySpec(
                label = "",
                action = KeyAction.ToggleLanguage,
                style = KeyStyle.MODIFIER,
                weight = 1.09f,
                icon = KeyIcon.GLOBE,
                showTapPreview = false,
            )
        }
        return RowSpec(
            keys = listOf(
                firstKey,
                secondKey,
                KeySpec(
                    label = ",",
                    action = KeyAction.CommitText(","),
                    style = KeyStyle.PUNCTUATION,
                    weight = 0.87f,
                    textSizeDp = Theme.TEXT_LETTER_LOWER_DP,
                ),
                KeySpec(
                    label = language.spaceLabel,
                    action = KeyAction.Space,
                    style = KeyStyle.SPACE,
                    weight = 4.44f,
                    showTapPreview = false,
                    textSizeDp = Theme.TEXT_SPACE_DP,
                ),
                KeySpec(
                    label = ".",
                    action = KeyAction.CommitText("."),
                    style = KeyStyle.PUNCTUATION,
                    weight = 0.87f,
                    popup = periodPopup,
                    textSizeDp = Theme.TEXT_LETTER_LOWER_DP,
                ),
                KeySpec(
                    label = "",
                    action = KeyAction.Enter,
                    style = KeyStyle.ENTER,
                    weight = 1.63f,
                    icon = KeyIcon.ENTER,
                    showTapPreview = false,
                ),
            ),
            keyGapDp = Theme.KEY_GAP_TIGHT_DP,
            heightDp = Theme.BOTTOM_ROW_HEIGHT_DP,
        )
    }

    private fun letterKey(
        lowerChar: String,
        upper: Boolean,
        hint: String? = null,
        extras: List<String>? = null,
        caseExtras: Boolean = false,
    ): KeySpec {
        val ch = if (upper) lowerChar.uppercase(Locale.ROOT) else lowerChar
        val resolvedHint = if (upper && caseExtras && hint != null) {
            hint.uppercase(Locale.ROOT)
        } else {
            hint
        }
        val resolvedExtras = extras?.map { item ->
            if (upper && caseExtras) item.uppercase(Locale.ROOT) else item
        }
        return KeySpec(
            label = ch,
            action = KeyAction.CommitText(ch),
            hint = resolvedHint,
            popup = resolvedExtras?.let { PopupSpec(rows = listOf(it)) },
            textSizeDp = if (upper) Theme.TEXT_LETTER_UPPER_DP else Theme.TEXT_LETTER_LOWER_DP,
        )
    }

    private fun symKey(
        symbol: String,
        hint: String? = null,
        extras: List<String>? = null,
    ): KeySpec = KeySpec(
        label = symbol,
        action = KeyAction.CommitText(symbol),
        hint = hint,
        popup = extras?.let { PopupSpec(rows = listOf(it)) },
        textSizeDp = Theme.TEXT_DIGIT_DP,
    )

    private fun numpadDigit(digit: String): KeySpec = KeySpec(
        label = digit,
        action = KeyAction.CommitText(digit),
        style = KeyStyle.CHARACTER,
        weight = 2.2f,
        textSizeDp = Theme.TEXT_NUMPAD_DIGIT_DP,
    )

    private fun numpadOp(symbol: String): KeySpec = KeySpec(
        label = symbol,
        action = KeyAction.CommitText(symbol),
        style = KeyStyle.PUNCTUATION,
        weight = 1.0f,
        textSizeDp = Theme.TEXT_DIGIT_DP,
    )
}
