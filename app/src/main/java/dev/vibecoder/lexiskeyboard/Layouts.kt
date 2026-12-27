package dev.vibecoder.lexiskeyboard

import java.util.Locale

object Layouts {

    private fun buildNumberRow(metrics: KeyboardMetrics): RowSpec = RowSpec(
        keys = listOf(
            digitKey("1", metrics, extras = listOf("¹", "½", "⅓", "¼", "⅛")),
            digitKey("2", metrics, extras = listOf("²", "⅔")),
            digitKey("3", metrics, extras = listOf("³", "¾", "⅜")),
            digitKey("4", metrics, extras = listOf("⁴")),
            digitKey("5", metrics, extras = listOf("⁵", "⅝")),
            digitKey("6", metrics, extras = listOf("⁶")),
            digitKey("7", metrics, extras = listOf("⁷", "⅞")),
            digitKey("8", metrics, extras = listOf("⁸", "∞")),
            digitKey("9", metrics, extras = listOf("⁹")),
            digitKey("0", metrics, extras = listOf("⁰", "ⁿ", "∅", "°")),
        ),
        sideInsetDp = metrics.sideMarginDp,
        keyGapDp = metrics.keyGapWideDp,
        heightDp = metrics.rowHeightDp,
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
        metrics: KeyboardMetrics = Theme.PHONE_NORMAL_METRICS,
        totalWidthDp: Float = SpatialTouchModel.REF_WIDTH,
    ): List<RowSpec> = when (page) {
        KeyboardPage.LETTERS -> when (language) {
            Language.EN -> buildEnglishLetters(shiftState, metrics, totalWidthDp)
            Language.RU -> buildRussianLetters(shiftState, metrics)
        }
        KeyboardPage.SYMBOLS_1 -> buildSymbolsPage1(language, metrics)
        KeyboardPage.SYMBOLS_2 -> buildSymbolsPage2(language, metrics)
        KeyboardPage.NUMPAD -> buildNumpad(metrics)
    }

    private fun buildEnglishLetters(
        shiftState: ShiftState,
        metrics: KeyboardMetrics,
        totalWidthDp: Float,
    ): List<RowSpec> {
        val upper = shiftState != ShiftState.LOWER
        val row2 = RowSpec(
            keys = listOf(
                letterKey("q", upper, metrics),
                letterKey("w", upper, metrics, extras = listOf("ŵ")),
                letterKey("e", upper, metrics, extras = listOf("é", "è", "ê", "ë", "ē", "ė", "ę", "ě")),
                letterKey("r", upper, metrics, extras = listOf("ř", "ŕ", "ŗ")),
                letterKey("t", upper, metrics, extras = listOf("ť", "ț", "ţ", "þ", "ŧ")),
                letterKey("y", upper, metrics, extras = listOf("ý", "ÿ", "ŷ")),
                letterKey("u", upper, metrics, extras = listOf("ü", "ú", "ù", "û", "ū", "ů", "ű", "ų")),
                letterKey("i", upper, metrics, extras = listOf("í", "ì", "î", "ï", "ī", "į", "ı")),
                letterKey("o", upper, metrics, extras = listOf("ö", "õ", "ó", "ò", "ô", "œ", "ø", "ō", "ő")),
                letterKey("p", upper, metrics),
            ),
            sideInsetDp = metrics.sideMarginDp,
            keyGapDp = metrics.keyGapWideDp,
            heightDp = metrics.rowHeightDp,
        )
        val row3 = RowSpec(
            keys = listOf(
                letterKey("a", upper, metrics, hint = "@", extras = listOf("@", "ä", "á", "à", "â", "ã", "å", "æ", "ā", "ą")),
                letterKey("s", upper, metrics, hint = "#", extras = listOf("#", "š", "ß", "ś", "ş", "ș")),
                letterKey("d", upper, metrics, hint = "$", extras = listOf("$", "€", "₽", "£", "¥", "ď", "đ", "ð")),
                letterKey("f", upper, metrics, hint = "%", extras = listOf("%", "‰")),
                letterKey("g", upper, metrics, hint = "&", extras = listOf("&", "ğ", "ģ", "ġ", "ĝ")),
                letterKey("h", upper, metrics, hint = "-", extras = listOf("-", "—", "–", "_", "ĥ", "ħ")),
                letterKey("j", upper, metrics, hint = "+", extras = listOf("+", "±", "ĵ")),
                letterKey("k", upper, metrics, hint = "(", extras = listOf("(", "[", "{", "<", "ķ")),
                letterKey("l", upper, metrics, hint = ")", extras = listOf(")", "]", "}", ">", "ł", "ļ", "ľ", "ĺ")),
            ),
            sideInsetDp = metrics.enRow3InsetDp(totalWidthDp),
            keyGapDp = metrics.keyGapTightDp,
            heightDp = metrics.rowHeightDp,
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
                        extraGapRightDp = metrics.enRow4ExtraSideGapDp,
                    )
                )
                add(letterKey("z", upper, metrics, hint = "*", extras = listOf("*", "ž", "ź", "ż")))
                add(letterKey("x", upper, metrics, hint = "\"", extras = listOf("\"", "“", "”", "„", "«", "»")))
                add(letterKey("c", upper, metrics, hint = "'", extras = listOf("'", "’", "‘", "`", "ç", "č", "ć")))
                add(letterKey("v", upper, metrics, hint = ":", extras = listOf(":")))
                add(letterKey("b", upper, metrics, hint = ";", extras = listOf(";")))
                add(letterKey("n", upper, metrics, hint = "!", extras = listOf("!", "ñ", "ń", "ň", "ņ", "ŋ", "¡")))
                add(letterKey("m", upper, metrics, hint = "?", extras = listOf("?", "¿")))
                add(
                    KeySpec(
                        label = "",
                        action = KeyAction.Backspace,
                        style = KeyStyle.MODIFIER,
                        weight = 1.44f,
                        icon = KeyIcon.BACKSPACE,
                        showTapPreview = false,
                        extraGapLeftDp = metrics.enRow4ExtraSideGapDp,
                    )
                )
            },
            sideInsetDp = metrics.sideMarginDp,
            keyGapDp = metrics.keyGapTightDp,
            heightDp = metrics.rowHeightDp,
        )
        return listOf(buildNumberRow(metrics), row2, row3, row4, buildBottomRow(Language.EN, isSymbols = false, metrics = metrics))
    }

    private fun buildRussianLetters(
        shiftState: ShiftState,
        metrics: KeyboardMetrics,
    ): List<RowSpec> {
        val upper = shiftState != ShiftState.LOWER
        val row2 = RowSpec(
            keys = listOf(
                letterKey("й", upper, metrics),
                letterKey("ц", upper, metrics),
                letterKey("у", upper, metrics, extras = listOf("ў", "ү", "ұ")),
                letterKey("к", upper, metrics, extras = listOf("қ", "ќ")),
                letterKey("е", upper, metrics, hint = "ё", extras = listOf("ё", "є", "ѣ", "é")),
                letterKey("н", upper, metrics, extras = listOf("ң", "њ")),
                letterKey("г", upper, metrics, extras = listOf("ґ", "ғ", "ѓ")),
                letterKey("ш", upper, metrics),
                letterKey("щ", upper, metrics),
                letterKey("з", upper, metrics),
                letterKey("х", upper, metrics, extras = listOf("ҳ")),
            ),
            sideInsetDp = metrics.sideMarginDp,
            keyGapDp = metrics.keyGapWideDp,
            heightDp = metrics.rowHeightDp,
        )
        val row3 = RowSpec(
            keys = listOf(
                letterKey("ф", upper, metrics, hint = "@", extras = listOf("@")),
                letterKey("ы", upper, metrics, hint = "#", extras = listOf("#", "№")),
                letterKey("в", upper, metrics, hint = "₽", extras = listOf("₽", "$", "€", "£", "¥", "₴", "₸", "₿")),
                letterKey("а", upper, metrics, hint = "%", extras = listOf("%", "‰", "ә")),
                letterKey("п", upper, metrics, hint = "&", extras = listOf("&", "§")),
                letterKey("р", upper, metrics, hint = "-", extras = listOf("-", "—", "–", "_")),
                letterKey("о", upper, metrics, hint = "+", extras = listOf("+", "±", "ө")),
                letterKey("л", upper, metrics, hint = "(", extras = listOf("(", "«", "[", "{", "<")),
                letterKey("д", upper, metrics, hint = ")", extras = listOf(")", "»", "]", "}", ">")),
                letterKey("ж", upper, metrics, hint = "/", extras = listOf("/", "\\", "|")),
                letterKey("э", upper, metrics, hint = "~", extras = listOf("~", "`", "є")),
            ),
            sideInsetDp = metrics.sideMarginDp,
            keyGapDp = metrics.keyGapTightDp,
            heightDp = metrics.rowHeightDp,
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
                add(letterKey("я", upper, metrics, hint = "*", extras = listOf("*", "…")))
                add(letterKey("ч", upper, metrics, hint = "\"", extras = listOf("\"", "«", "»", "„", "“", "”")))
                add(letterKey("с", upper, metrics, hint = "'", extras = listOf("'", "’", "‘", "`")))
                add(letterKey("м", upper, metrics, hint = ":", extras = listOf(":")))
                add(letterKey("и", upper, metrics, hint = ";", extras = listOf(";", "і", "ї")))
                add(letterKey("т", upper, metrics, hint = "!", extras = listOf("!", "¡")))
                add(letterKey("ь", upper, metrics, hint = "ъ", extras = listOf("ъ")))
                add(letterKey("б", upper, metrics, hint = "?", extras = listOf("?", "¿")))
                add(letterKey("ю", upper, metrics, hint = "_", extras = listOf("_", "—", "–")))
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
            sideInsetDp = metrics.sideMarginDp,
            keyGapDp = metrics.ruRow4KeyGapDp,
            heightDp = metrics.rowHeightDp,
        )
        return listOf(buildNumberRow(metrics), row2, row3, row4, buildBottomRow(Language.RU, isSymbols = false, metrics = metrics))
    }

    private fun buildSymbolsPage1(
        language: Language,
        metrics: KeyboardMetrics,
    ): List<RowSpec> {
        val currencyKey = if (language == Language.RU) {
            symKey("₽", metrics, hint = "$", extras = listOf("$", "€", "£", "¥", "¢", "₿", "₴", "₸"))
        } else {
            symKey("$", metrics, hint = "₽", extras = listOf("₽", "€", "£", "¥", "¢", "₿", "₴", "₸"))
        }
        val row2 = RowSpec(
            keys = listOf(
                symKey("\\", metrics, extras = listOf("|", "/")),
                symKey("<", metrics, extras = listOf("≤", "‹", "«")),
                symKey(">", metrics, extras = listOf("≥", "›", "»")),
                symKey("«", metrics, extras = listOf("‹", "“", "„")),
                symKey("»", metrics, extras = listOf("›", "”")),
                symKey("{", metrics, extras = listOf("[", "(")),
                symKey("}", metrics, extras = listOf("]", ")")),
                symKey("[", metrics, extras = listOf("{", "(")),
                symKey("]", metrics, extras = listOf("}", ")")),
                symKey("=", metrics, extras = listOf("≠", "≈", "≡", "∞")),
            ),
            sideInsetDp = metrics.sideMarginDp,
            keyGapDp = metrics.keyGapWideDp,
            heightDp = metrics.rowHeightDp,
        )
        val row3 = RowSpec(
            keys = listOf(
                symKey("&", metrics, hint = "§", extras = listOf("§", "¶")),
                symKey("#", metrics, hint = "№", extras = listOf("№")),
                currencyKey,
                symKey("%", metrics, hint = "‰", extras = listOf("‰", "‱")),
                symKey("_", metrics, hint = "-", extras = listOf("-", "—", "–")),
                symKey("-", metrics, hint = "—", extras = listOf("—", "–", "_", "•")),
                symKey("+", metrics, hint = "±", extras = listOf("±")),
                symKey("(", metrics, hint = "‹", extras = listOf("‹", "[", "{", "<")),
                symKey(")", metrics, hint = "›", extras = listOf("›", "]", "}", ">")),
                symKey("/", metrics, hint = "\\", extras = listOf("\\", "|", "÷")),
            ),
            sideInsetDp = metrics.sideMarginDp,
            keyGapDp = metrics.keyGapTightDp,
            heightDp = metrics.rowHeightDp,
        )
        val row4 = RowSpec(
            keys = listOf(
                KeySpec(
                    label = "=\\<",
                    action = KeyAction.SwitchToSymbols2,
                    style = KeyStyle.MODIFIER,
                    weight = 1.30f,
                    showTapPreview = false,
                    textSizeDp = metrics.textModDp,
                ),
                symKey("@", metrics, hint = "~", extras = listOf("~", "`")),
                symKey("*", metrics, hint = "…", extras = listOf("…", "†", "‡", "★", "×")),
                symKey("\"", metrics, hint = "“", extras = listOf("“", "”", "„", "«", "»")),
                symKey("'", metrics, hint = "’", extras = listOf("’", "‘", "‚", "`", "‹", "›")),
                symKey(":", metrics, hint = "{", extras = listOf("{", "[")),
                symKey(";", metrics, hint = "}", extras = listOf("}", "]")),
                symKey("!", metrics, hint = "¡", extras = listOf("¡", "‼")),
                symKey("?", metrics, hint = "¿", extras = listOf("¿", "‽")),
                KeySpec(
                    label = "",
                    action = KeyAction.Backspace,
                    style = KeyStyle.MODIFIER,
                    weight = 1.30f,
                    icon = KeyIcon.BACKSPACE,
                    showTapPreview = false,
                ),
            ),
            sideInsetDp = metrics.sideMarginDp,
            keyGapDp = metrics.keyGapTightDp,
            heightDp = metrics.rowHeightDp,
        )
        return listOf(buildNumberRow(metrics), row2, row3, row4, buildBottomRow(language, isSymbols = true, metrics = metrics))
    }

    private fun buildSymbolsPage2(
        language: Language,
        metrics: KeyboardMetrics,
    ): List<RowSpec> {
        val currencyKey = if (language == Language.RU) {
            symKey("₽", metrics, hint = "$", extras = listOf("$", "€", "£", "¥", "¢", "₿", "₴", "₸"))
        } else {
            symKey("$", metrics, hint = "₽", extras = listOf("₽", "€", "£", "¥", "¢", "₿", "₴", "₸"))
        }
        val row2 = RowSpec(
            keys = listOf(
                symKey("&", metrics, hint = "§", extras = listOf("§", "¶")),
                symKey("#", metrics, hint = "№", extras = listOf("№")),
                currencyKey,
                symKey("%", metrics, extras = listOf("‰", "‱")),
                symKey("_", metrics, hint = "-", extras = listOf("-", "—", "–")),
                symKey("\"", metrics, hint = "«", extras = listOf("«", "»", "“", "”", "„")),
                symKey("'", metrics, hint = "»", extras = listOf("»", "«", "’", "‘", "`")),
                symKey("(", metrics, hint = "‹", extras = listOf("‹", "[", "{", "<")),
                symKey(")", metrics, hint = "›", extras = listOf("›", "]", "}", ">")),
                symKey("/", metrics, hint = "\\", extras = listOf("\\", "|", "÷")),
            ),
            sideInsetDp = metrics.sideMarginDp,
            keyGapDp = metrics.keyGapWideDp,
            heightDp = metrics.rowHeightDp,
        )
        val row3 = RowSpec(
            keys = listOf(
                symKey("×", metrics, extras = listOf("⋅", "∗")),
                symKey("÷", metrics, extras = listOf("∕")),
                symKey("^", metrics, extras = listOf("↑", "↓", "←", "→")),
                symKey("√", metrics, extras = listOf("∛", "∜")),
                symKey("Δ", metrics, extras = listOf("Ω", "Σ", "Π", "μ", "β", "λ")),
                symKey("-", metrics, hint = "—", extras = listOf("—", "–", "_", "−")),
                symKey("+", metrics, hint = "±", extras = listOf("±")),
                symKey("<", metrics, hint = "≤", extras = listOf("≤", "≪", "‹", "«")),
                symKey(">", metrics, hint = "≥", extras = listOf("≥", "≫", "›", "»")),
                symKey("=", metrics, hint = "≠", extras = listOf("≠", "≈", "≡", "∞")),
            ),
            sideInsetDp = metrics.sideMarginDp,
            keyGapDp = metrics.keyGapTightDp,
            heightDp = metrics.rowHeightDp,
        )
        val row4 = RowSpec(
            keys = listOf(
                KeySpec(
                    label = "#1?",
                    action = KeyAction.SwitchToSymbols1,
                    style = KeyStyle.MODIFIER,
                    weight = 1.30f,
                    showTapPreview = false,
                    textSizeDp = metrics.textModDp,
                ),
                symKey("α", metrics, hint = "π", extras = listOf("π", "β", "γ", "δ", "μ", "λ", "σ", "ω", "Ω")),
                symKey("°", metrics, hint = "∅", extras = listOf("∅", "′", "″", "℃", "℉")),
                symKey("•", metrics, hint = "©", extras = listOf("©", "®", "™", "♪", "♥", "♠", "♦", "♣")),
                symKey("|", metrics, extras = listOf("¦", "\\")),
                symKey("{", metrics, extras = listOf("[", "(")),
                symKey("}", metrics, extras = listOf("]", ")")),
                symKey("[", metrics, extras = listOf("{", "(")),
                symKey("]", metrics, extras = listOf("}", ")")),
                KeySpec(
                    label = "",
                    action = KeyAction.Backspace,
                    style = KeyStyle.MODIFIER,
                    weight = 1.30f,
                    icon = KeyIcon.BACKSPACE,
                    showTapPreview = false,
                ),
            ),
            sideInsetDp = metrics.sideMarginDp,
            keyGapDp = metrics.keyGapTightDp,
            heightDp = metrics.rowHeightDp,
        )
        return listOf(buildNumberRow(metrics), row2, row3, row4, buildBottomRow(language, isSymbols = true, metrics = metrics))
    }

    private fun buildNumpad(metrics: KeyboardMetrics): List<RowSpec> {
        val row1 = RowSpec(
            keys = listOf("(", ")", "<", ">", "≈", "≠", "%", "‰").map { sym ->
                KeySpec(
                    label = sym,
                    action = KeyAction.CommitText(sym),
                    style = KeyStyle.DIGIT,
                    textSizeDp = metrics.textDigitDp,
                )
            },
            sideInsetDp = metrics.sideMarginDp,
            keyGapDp = metrics.keyGapDefaultDp,
            heightDp = metrics.rowHeightDp,
        )
        val row2 = RowSpec(
            keys = listOf(
                numpadOp("+", metrics),
                numpadDigit("1", metrics),
                numpadDigit("2", metrics),
                numpadDigit("3", metrics),
                numpadOp("-", metrics),
            ),
            sideInsetDp = metrics.sideMarginDp,
            keyGapDp = metrics.keyGapDefaultDp,
            heightDp = metrics.rowHeightDp,
        )
        val row3 = RowSpec(
            keys = listOf(
                numpadOp("*", metrics),
                numpadDigit("4", metrics),
                numpadDigit("5", metrics),
                numpadDigit("6", metrics),
                KeySpec(
                    label = "",
                    action = KeyAction.Space,
                    style = KeyStyle.MODIFIER,
                    weight = 1.0f,
                    icon = KeyIcon.SPACE_SYMBOL,
                    showTapPreview = false,
                ),
            ),
            sideInsetDp = metrics.sideMarginDp,
            keyGapDp = metrics.keyGapDefaultDp,
            heightDp = metrics.rowHeightDp,
        )
        val row4 = RowSpec(
            keys = listOf(
                numpadOp("/", metrics),
                numpadDigit("7", metrics),
                numpadDigit("8", metrics),
                numpadDigit("9", metrics),
                KeySpec(
                    label = "",
                    action = KeyAction.Backspace,
                    style = KeyStyle.MODIFIER,
                    weight = 1.0f,
                    icon = KeyIcon.BACKSPACE,
                    showTapPreview = false,
                ),
            ),
            sideInsetDp = metrics.sideMarginDp,
            keyGapDp = metrics.keyGapDefaultDp,
            heightDp = metrics.rowHeightDp,
        )
        val row5 = RowSpec(
            keys = listOf(
                KeySpec(
                    label = "ABC",
                    action = KeyAction.SwitchToLetters,
                    style = KeyStyle.MODIFIER,
                    weight = 1.0f,
                    showTapPreview = false,
                    textSizeDp = metrics.textModDp,
                ),
                KeySpec(
                    label = "#1?",
                    action = KeyAction.SwitchToSymbols1,
                    style = KeyStyle.MODIFIER,
                    weight = 1.0f,
                    showTapPreview = false,
                    textSizeDp = metrics.textModDp,
                ),
                KeySpec(
                    label = ",",
                    action = KeyAction.CommitText(","),
                    style = KeyStyle.PUNCTUATION,
                    weight = 1.0f,
                    textSizeDp = metrics.textDigitDp,
                ),
                numpadDigit("0", metrics),
                KeySpec(
                    label = ".",
                    action = KeyAction.CommitText("."),
                    style = KeyStyle.PUNCTUATION,
                    weight = 1.0f,
                    popup = periodPopup,
                    textSizeDp = metrics.textDigitDp,
                ),
                numpadOp("=", metrics),
                KeySpec(
                    label = "",
                    action = KeyAction.Enter,
                    style = KeyStyle.ENTER,
                    weight = 1.0f,
                    icon = KeyIcon.ENTER,
                    showTapPreview = false,
                ),
            ),
            sideInsetDp = metrics.sideMarginDp,
            keyGapDp = metrics.keyGapDefaultDp,
            heightDp = metrics.bottomRowHeightDp,
        )
        return listOf(row1, row2, row3, row4, row5)
    }

    private fun buildBottomRow(
        language: Language,
        isSymbols: Boolean,
        metrics: KeyboardMetrics,
    ): RowSpec {
        // Measured widths on 1080px: [130, 109, 87, 444, 87, 163]
        val firstKey = if (isSymbols) {
            KeySpec(
                label = "ABC",
                action = KeyAction.SwitchToLetters,
                style = KeyStyle.MODIFIER,
                weight = 1.30f,
                showTapPreview = false,
                textSizeDp = metrics.textModDp,
            )
        } else {
            KeySpec(
                label = "#1?",
                action = KeyAction.SwitchToSymbols1,
                style = KeyStyle.MODIFIER,
                weight = 1.30f,
                showTapPreview = false,
                textSizeDp = metrics.textModDp,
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
                    textSizeDp = metrics.textLetterLowerDp,
                ),
                KeySpec(
                    label = language.spaceLabel,
                    action = KeyAction.Space,
                    style = KeyStyle.SPACE,
                    weight = 4.44f,
                    showTapPreview = false,
                    textSizeDp = metrics.textSpaceDp,
                ),
                KeySpec(
                    label = ".",
                    action = KeyAction.CommitText("."),
                    style = KeyStyle.PUNCTUATION,
                    weight = 0.87f,
                    popup = periodPopup,
                    textSizeDp = metrics.textLetterLowerDp,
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
            sideInsetDp = metrics.sideMarginDp,
            keyGapDp = metrics.keyGapTightDp,
            heightDp = metrics.bottomRowHeightDp,
        )
    }

    private fun digitKey(
        digit: String,
        metrics: KeyboardMetrics,
        extras: List<String>? = null,
    ): KeySpec = KeySpec(
        label = digit,
        action = KeyAction.CommitText(digit),
        style = KeyStyle.DIGIT,
        popup = extras?.let(PopupSpec::ofAlternates),
        textSizeDp = metrics.textDigitDp,
    )

    private fun letterKey(
        lowerChar: String,
        upper: Boolean,
        metrics: KeyboardMetrics,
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
            textSizeDp = if (upper) metrics.textLetterUpperDp else metrics.textLetterLowerDp,
        )
    }

    private fun uppercaseGlyph(value: String): String = when (value) {
        "ß" -> "ẞ"
        "ı" -> "İ"
        else -> value.uppercase(Locale.ROOT)
    }

    private fun symKey(
        symbol: String,
        metrics: KeyboardMetrics,
        hint: String? = null,
        extras: List<String>? = null,
    ): KeySpec = KeySpec(
        label = symbol,
        action = KeyAction.CommitText(symbol),
        hint = hint,
        popup = extras?.let(PopupSpec::ofAlternates),
        textSizeDp = metrics.textDigitDp,
    )

    private fun numpadDigit(digit: String, metrics: KeyboardMetrics): KeySpec = KeySpec(
        label = digit,
        action = KeyAction.CommitText(digit),
        style = KeyStyle.CHARACTER,
        weight = 2.2f,
        textSizeDp = metrics.textNumpadDigitDp,
    )

    private fun numpadOp(symbol: String, metrics: KeyboardMetrics): KeySpec = KeySpec(
        label = symbol,
        action = KeyAction.CommitText(symbol),
        style = KeyStyle.PUNCTUATION,
        weight = 1.0f,
        textSizeDp = metrics.textDigitDp,
    )
}
