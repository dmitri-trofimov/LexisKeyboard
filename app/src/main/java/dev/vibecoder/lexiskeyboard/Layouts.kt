package dev.vibecoder.lexiskeyboard

import java.util.Locale

object Layouts {

    private val numberRow: RowSpec = RowSpec(
        keys = listOf(
            digitKey("1", extras = listOf("¹", "½", "⅓", "¼", "⅛")),
            digitKey("2", extras = listOf("²", "⅔")),
            digitKey("3", extras = listOf("³", "¾", "⅜")),
            digitKey("4", extras = listOf("⁴")),
            digitKey("5", extras = listOf("⁵", "⅝")),
            digitKey("6", extras = listOf("⁶")),
            digitKey("7", extras = listOf("⁷", "⅞")),
            digitKey("8", extras = listOf("⁸", "∞")),
            digitKey("9", extras = listOf("⁹")),
            digitKey("0", extras = listOf("⁰", "ⁿ", "∅", "°")),
        ),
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
            keys = listOf(
                letterKey("q", upper),
                letterKey("w", upper, extras = listOf("ŵ")),
                letterKey("e", upper, extras = listOf("é", "è", "ê", "ë", "ē", "ė", "ę", "ě")),
                letterKey("r", upper, extras = listOf("ř", "ŕ", "ŗ")),
                letterKey("t", upper, extras = listOf("ť", "ț", "ţ", "þ", "ŧ")),
                letterKey("y", upper, extras = listOf("ý", "ÿ", "ŷ")),
                letterKey("u", upper, extras = listOf("ü", "ú", "ù", "û", "ū", "ů", "ű", "ų")),
                letterKey("i", upper, extras = listOf("í", "ì", "î", "ï", "ī", "į", "ı")),
                letterKey("o", upper, extras = listOf("ö", "õ", "ó", "ò", "ô", "œ", "ø", "ō", "ő")),
                letterKey("p", upper),
            ),
            keyGapDp = 4.57f,
        )
        val row3 = RowSpec(
            keys = listOf(
                letterKey("a", upper, hint = "@", extras = listOf("@", "ä", "á", "à", "â", "ã", "å", "æ", "ā", "ą")),
                letterKey("s", upper, hint = "#", extras = listOf("#", "š", "ß", "ś", "ş", "ș")),
                letterKey("d", upper, hint = "$", extras = listOf("$", "€", "₽", "£", "¥", "ď", "đ", "ð")),
                letterKey("f", upper, hint = "%", extras = listOf("%", "‰")),
                letterKey("g", upper, hint = "&", extras = listOf("&", "ğ", "ģ", "ġ", "ĝ")),
                letterKey("h", upper, hint = "-", extras = listOf("-", "—", "–", "_", "ĥ", "ħ")),
                letterKey("j", upper, hint = "+", extras = listOf("+", "±", "ĵ")),
                letterKey("k", upper, hint = "(", extras = listOf("(", "[", "{", "<", "ķ")),
                letterKey("l", upper, hint = ")", extras = listOf(")", "]", "}", ">", "ł", "ļ", "ľ", "ĺ")),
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
                add(letterKey("z", upper, hint = "*", extras = listOf("*", "ž", "ź", "ż")))
                add(letterKey("x", upper, hint = "\"", extras = listOf("\"", "“", "”", "„", "«", "»")))
                add(letterKey("c", upper, hint = "'", extras = listOf("'", "’", "‘", "`", "ç", "č", "ć")))
                add(letterKey("v", upper, hint = ":", extras = listOf(":")))
                add(letterKey("b", upper, hint = ";", extras = listOf(";")))
                add(letterKey("n", upper, hint = "!", extras = listOf("!", "ñ", "ń", "ň", "ņ", "ŋ", "¡")))
                add(letterKey("m", upper, hint = "?", extras = listOf("?", "¿")))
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
                letterKey("у", upper, extras = listOf("ў", "ү", "ұ")),
                letterKey("к", upper, extras = listOf("қ", "ќ")),
                letterKey("е", upper, hint = "ё", extras = listOf("ё", "є", "ѣ", "é")),
                letterKey("н", upper, extras = listOf("ң", "њ")),
                letterKey("г", upper, extras = listOf("ґ", "ғ", "ѓ")),
                letterKey("ш", upper),
                letterKey("щ", upper),
                letterKey("з", upper),
                letterKey("х", upper, extras = listOf("ҳ")),
            ),
            keyGapDp = 4.57f,
        )
        val row3 = RowSpec(
            keys = listOf(
                letterKey("ф", upper, hint = "@", extras = listOf("@")),
                letterKey("ы", upper, hint = "#", extras = listOf("#", "№")),
                letterKey("в", upper, hint = "₽", extras = listOf("₽", "$", "€", "£", "¥", "₴", "₸", "₿")),
                letterKey("а", upper, hint = "%", extras = listOf("%", "‰", "ә")),
                letterKey("п", upper, hint = "&", extras = listOf("&", "§")),
                letterKey("р", upper, hint = "-", extras = listOf("-", "—", "–", "_")),
                letterKey("о", upper, hint = "+", extras = listOf("+", "±", "ө")),
                letterKey("л", upper, hint = "(", extras = listOf("(", "«", "[", "{", "<")),
                letterKey("д", upper, hint = ")", extras = listOf(")", "»", "]", "}", ">")),
                letterKey("ж", upper, hint = "/", extras = listOf("/", "\\", "|")),
                letterKey("э", upper, hint = "~", extras = listOf("~", "`", "є")),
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
                add(letterKey("я", upper, hint = "*", extras = listOf("*", "…")))
                add(letterKey("ч", upper, hint = "\"", extras = listOf("\"", "«", "»", "„", "“", "”")))
                add(letterKey("с", upper, hint = "'", extras = listOf("'", "’", "‘", "`")))
                add(letterKey("м", upper, hint = ":", extras = listOf(":")))
                add(letterKey("и", upper, hint = ";", extras = listOf(";", "і", "ї")))
                add(letterKey("т", upper, hint = "!", extras = listOf("!", "¡")))
                add(letterKey("ь", upper, hint = "ъ", extras = listOf("ъ")))
                add(letterKey("б", upper, hint = "?", extras = listOf("?", "¿")))
                add(letterKey("ю", upper, hint = "_", extras = listOf("_", "—", "–")))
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
            symKey("₽", hint = "$", extras = listOf("$", "€", "£", "¥", "¢", "₿", "₴", "₸"))
        } else {
            symKey("$", hint = "₽", extras = listOf("₽", "€", "£", "¥", "¢", "₿", "₴", "₸"))
        }
        val row2 = RowSpec(
            keys = listOf(
                symKey("\\", extras = listOf("|", "/")),
                symKey("<", extras = listOf("≤", "‹", "«")),
                symKey(">", extras = listOf("≥", "›", "»")),
                symKey("«", extras = listOf("‹", "“", "„")),
                symKey("»", extras = listOf("›", "”")),
                symKey("{", extras = listOf("[", "(")),
                symKey("}", extras = listOf("]", ")")),
                symKey("[", extras = listOf("{", "(")),
                symKey("]", extras = listOf("}", ")")),
                symKey("=", extras = listOf("≠", "≈", "≡", "∞")),
            ),
            keyGapDp = 4.57f,
        )
        val row3 = RowSpec(
            keys = listOf(
                symKey("&", hint = "§", extras = listOf("§", "¶")),
                symKey("#", hint = "№", extras = listOf("№")),
                currencyKey,
                symKey("%", hint = "‰", extras = listOf("‰", "‱")),
                symKey("_", hint = "-", extras = listOf("-", "—", "–")),
                symKey("-", hint = "—", extras = listOf("—", "–", "_", "•")),
                symKey("+", hint = "±", extras = listOf("±")),
                symKey("(", hint = "‹", extras = listOf("‹", "[", "{", "<")),
                symKey(")", hint = "›", extras = listOf("›", "]", "}", ">")),
                symKey("/", hint = "\\", extras = listOf("\\", "|", "÷")),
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
                symKey("@", hint = "~", extras = listOf("~", "`")),
                symKey("*", hint = "…", extras = listOf("…", "†", "‡", "★", "×")),
                symKey("\"", hint = "“", extras = listOf("“", "”", "„", "«", "»")),
                symKey("'", hint = "’", extras = listOf("’", "‘", "‚", "`", "‹", "›")),
                symKey(":", hint = "{", extras = listOf("{", "[")),
                symKey(";", hint = "}", extras = listOf("}", "]")),
                symKey("!", hint = "¡", extras = listOf("¡", "‼")),
                symKey("?", hint = "¿", extras = listOf("¿", "‽")),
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
            symKey("₽", hint = "$", extras = listOf("$", "€", "£", "¥", "¢", "₿", "₴", "₸"))
        } else {
            symKey("$", hint = "₽", extras = listOf("₽", "€", "£", "¥", "¢", "₿", "₴", "₸"))
        }
        val row2 = RowSpec(
            keys = listOf(
                symKey("&", hint = "§", extras = listOf("§", "¶")),
                symKey("#", hint = "№", extras = listOf("№")),
                currencyKey,
                symKey("%", extras = listOf("‰", "‱")),
                symKey("_", hint = "-", extras = listOf("-", "—", "–")),
                symKey("\"", hint = "«", extras = listOf("«", "»", "“", "”", "„")),
                symKey("'", hint = "»", extras = listOf("»", "«", "’", "‘", "`")),
                symKey("(", hint = "‹", extras = listOf("‹", "[", "{", "<")),
                symKey(")", hint = "›", extras = listOf("›", "]", "}", ">")),
                symKey("/", hint = "\\", extras = listOf("\\", "|", "÷")),
            ),
            keyGapDp = 4.57f,
        )
        val row3 = RowSpec(
            keys = listOf(
                symKey("×", extras = listOf("⋅", "∗")),
                symKey("÷", extras = listOf("∕")),
                symKey("^", extras = listOf("↑", "↓", "←", "→")),
                symKey("√", extras = listOf("∛", "∜")),
                symKey("Δ", extras = listOf("Ω", "Σ", "Π", "μ", "β", "λ")),
                symKey("-", hint = "—", extras = listOf("—", "–", "_", "−")),
                symKey("+", hint = "±", extras = listOf("±")),
                symKey("<", hint = "≤", extras = listOf("≤", "≪", "‹", "«")),
                symKey(">", hint = "≥", extras = listOf("≥", "≫", "›", "»")),
                symKey("=", hint = "≠", extras = listOf("≠", "≈", "≡", "∞")),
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
                symKey("α", hint = "π", extras = listOf("π", "β", "γ", "δ", "μ", "λ", "σ", "ω", "Ω")),
                symKey("°", hint = "∅", extras = listOf("∅", "′", "″", "℃", "℉")),
                symKey("•", hint = "©", extras = listOf("©", "®", "™", "♪", "♥", "♠", "♦", "♣")),
                symKey("|", extras = listOf("¦", "\\")),
                symKey("{", extras = listOf("[", "(")),
                symKey("}", extras = listOf("]", ")")),
                symKey("[", extras = listOf("{", "(")),
                symKey("]", extras = listOf("}", ")")),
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

    private fun digitKey(
        digit: String,
        extras: List<String>? = null,
    ): KeySpec = KeySpec(
        label = digit,
        action = KeyAction.CommitText(digit),
        style = KeyStyle.DIGIT,
        popup = extras?.let(PopupSpec::ofAlternates),
        textSizeDp = Theme.TEXT_DIGIT_DP,
    )

    private fun letterKey(
        lowerChar: String,
        upper: Boolean,
        hint: String? = null,
        extras: List<String>? = null,
    ): KeySpec {
        val ch = if (upper) uppercaseGlyph(lowerChar) else lowerChar
        val resolvedHint = if (upper && hint != null) uppercaseGlyph(hint) else hint
        val resolvedExtras = extras?.map { item ->
            if (upper) uppercaseGlyph(item) else item
        }
        return KeySpec(
            label = ch,
            action = KeyAction.CommitText(ch),
            hint = resolvedHint,
            popup = resolvedExtras?.let(PopupSpec::ofAlternates),
            textSizeDp = if (upper) Theme.TEXT_LETTER_UPPER_DP else Theme.TEXT_LETTER_LOWER_DP,
        )
    }

    private fun uppercaseGlyph(value: String): String = when (value) {
        "ß" -> "ẞ"
        "ı" -> "İ"
        else -> value.uppercase(Locale.ROOT)
    }

    private fun symKey(
        symbol: String,
        hint: String? = null,
        extras: List<String>? = null,
    ): KeySpec = KeySpec(
        label = symbol,
        action = KeyAction.CommitText(symbol),
        hint = hint,
        popup = extras?.let(PopupSpec::ofAlternates),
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
