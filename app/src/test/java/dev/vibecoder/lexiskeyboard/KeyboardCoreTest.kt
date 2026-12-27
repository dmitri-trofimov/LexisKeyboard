package dev.vibecoder.lexiskeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardCoreTest {

    @Test
    fun defaultsToEnglishLowercaseLetters() {
        val state = KeyboardState()
        assertEquals(Language.EN, state.language)
        assertEquals(ShiftState.LOWER, state.shiftState)
        assertEquals(KeyboardPage.LETTERS, state.page)
        assertEquals(EnterAction.NEWLINE, state.enterAction)
    }

    @Test
    fun shiftSingleTapOneShotAndDoubleTapCapsLock() {
        var now = 1_000L
        val state = KeyboardState(clockMs = { now })

        // First tap -> SHIFTED
        state.onShiftPressed()
        assertEquals(ShiftState.SHIFTED, state.shiftState)

        // Character commit clears one-shot SHIFTED
        state.onCharacterCommitted()
        assertEquals(ShiftState.LOWER, state.shiftState)

        // Double tap within 300ms -> CAPS_LOCK
        now = 2_000L
        state.onShiftPressed()
        assertEquals(ShiftState.SHIFTED, state.shiftState)
        now = 2_200L
        state.onShiftPressed()
        assertEquals(ShiftState.CAPS_LOCK, state.shiftState)

        // Character commit preserves CAPS_LOCK
        state.onCharacterCommitted()
        assertEquals(ShiftState.CAPS_LOCK, state.shiftState)

        // Next tap clears CAPS_LOCK
        now = 2_500L
        state.onShiftPressed()
        assertEquals(ShiftState.LOWER, state.shiftState)

        // Slow second tap (>300ms) cancels SHIFTED instead of locking Caps
        now = 5_000L
        state.onShiftPressed()
        assertEquals(ShiftState.SHIFTED, state.shiftState)
        now = 5_450L
        state.onShiftPressed()
        assertEquals(ShiftState.LOWER, state.shiftState)
    }

    @Test
    fun languageToggleSwitchesBetweenEnglishAndRussianAndResetsPage() {
        val state = KeyboardState()
        state.onSwitchPage(KeyboardPage.SYMBOLS_1)
        state.onToggleLanguage()
        assertEquals(Language.RU, state.language)
        assertEquals(KeyboardPage.LETTERS, state.page)

        state.onToggleLanguage()
        assertEquals(Language.EN, state.language)
    }

    @Test
    fun startInputSwitchesToNumpadForNumericFieldsAndResolvesEnterAction() {
        val state = KeyboardState()
        state.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_NUMBER,
            imeOptions = KeyboardState.IME_ACTION_DONE,
        )
        assertEquals(KeyboardPage.NUMPAD, state.page)
        assertEquals(EnterAction.DONE, state.enterAction)

        state.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT,
            imeOptions = KeyboardState.IME_ACTION_SEARCH,
        )
        assertEquals(KeyboardPage.LETTERS, state.page)
        assertEquals(EnterAction.SEARCH, state.enterAction)

        // Multiline text fields force NEWLINE even if imeOptions requests SEND
        state.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT or KeyboardState.TYPE_TEXT_FLAG_MULTI_LINE,
            imeOptions = KeyboardState.IME_ACTION_SEND,
        )
        assertEquals(EnterAction.NEWLINE, state.enterAction)
    }

    @Test
    fun autoCapitalizationRespectsManualDismissalDoubleTapCapsLockAndLanguageToggle() {
        var now = 1_000L
        val state = KeyboardState(clockMs = { now }, autoCapitalizationEnabled = true)

        // Auto-caps turns Shift on at sentence start
        state.applyAutoCaps(true)
        assertEquals(ShiftState.SHIFTED, state.shiftState)

        // Switching language at sentence start preserves auto-shift
        state.onToggleLanguage()
        assertEquals(Language.RU, state.language)
        assertEquals(ShiftState.SHIFTED, state.shiftState)

        // Single tap on Shift dismisses auto-shift and keeps it suppressed at the same cursor
        now = 2_000L
        state.onShiftPressed()
        assertEquals(ShiftState.LOWER, state.shiftState)
        state.applyAutoCaps(true)
        assertEquals(ShiftState.LOWER, state.shiftState)

        // Cursor move clears suppression so auto-caps can engage again
        state.onCursorMoved()
        state.applyAutoCaps(true)
        assertEquals(ShiftState.SHIFTED, state.shiftState)

        // Rapid double-tap on Shift starting from auto-shifted locks Caps Lock
        now = 3_000L
        state.onShiftPressed()
        assertEquals(ShiftState.LOWER, state.shiftState)
        now = 3_180L
        state.onShiftPressed()
        assertEquals(ShiftState.CAPS_LOCK, state.shiftState)

        // Auto-caps never downgrades Caps Lock
        state.applyAutoCaps(false)
        assertEquals(ShiftState.CAPS_LOCK, state.shiftState)

        // Turning off Caps Lock suppresses immediate re-shift at the same cursor
        now = 4_000L
        state.onShiftPressed()
        assertEquals(ShiftState.LOWER, state.shiftState)
        state.applyAutoCaps(true)
        assertEquals(ShiftState.LOWER, state.shiftState)
    }

    @Test
    fun manualShiftMidSentenceIsNotClearedByDelayedAutoCapsFalse() {
        val state = KeyboardState(autoCapitalizationEnabled = true)

        // User manually taps Shift mid-sentence
        state.onShiftPressed()
        assertEquals(ShiftState.SHIFTED, state.shiftState)

        // A delayed selection update reporting shouldCapitalize = false must not cancel manual Shift
        state.applyAutoCaps(false)
        assertEquals(ShiftState.SHIFTED, state.shiftState)

        // Disabling the auto-cap setting also leaves manual Shift untouched
        state.setAutoCapitalizationEnabled(false)
        assertEquals(ShiftState.SHIFTED, state.shiftState)

        // Re-enable setting, commit character, engage auto-shift, then disable setting -> clears auto-shift
        state.setAutoCapitalizationEnabled(true)
        state.onCharacterCommitted()
        assertEquals(ShiftState.LOWER, state.shiftState)
        state.applyAutoCaps(true)
        assertEquals(ShiftState.SHIFTED, state.shiftState)
        state.setAutoCapitalizationEnabled(false)
        assertEquals(ShiftState.LOWER, state.shiftState)
        state.applyAutoCaps(true)
        assertEquals(ShiftState.LOWER, state.shiftState)
    }

    @Test
    fun englishAndRussianLayoutsMatchExpectedKeyCountsAndCurrencySwap() {
        val enRows = Layouts.buildRows(Language.EN, KeyboardPage.LETTERS, ShiftState.LOWER)
        assertEquals(listOf(10, 10, 9, 9, 6), enRows.map { it.keys.size })
        assertEquals("English", enRows[4].keys[3].label)
        assertEquals("$", enRows[2].keys[2].hint) // 'd' key

        val ruRows = Layouts.buildRows(Language.RU, KeyboardPage.LETTERS, ShiftState.LOWER)
        assertEquals(listOf(10, 11, 11, 11, 6), ruRows.map { it.keys.size })
        assertEquals("Русский", ruRows[4].keys[3].label)
        assertEquals("ё", ruRows[1].keys[4].hint) // 'е' key
        assertEquals("₽", ruRows[2].keys[2].hint) // 'в' key
        assertEquals("ъ", ruRows[3].keys[7].hint) // 'ь' key

        // Uppercase Russian uppercases 'ё' and 'ъ' hints too
        val ruUpper = Layouts.buildRows(Language.RU, KeyboardPage.LETTERS, ShiftState.SHIFTED)
        assertEquals("Е", ruUpper[1].keys[4].label)
        assertEquals("Ё", ruUpper[1].keys[4].hint)
        assertEquals("Ъ", ruUpper[3].keys[7].hint)

        // EN and RU letters share identical typography scale (lowercase 27.5dp, uppercase 26.0dp)
        assertEquals(Theme.TEXT_LETTER_LOWER_DP, enRows[1].keys[0].textSizeDp)
        assertEquals(Theme.TEXT_LETTER_LOWER_DP, ruRows[1].keys[0].textSizeDp)
        assertEquals(Theme.TEXT_LETTER_UPPER_DP, ruUpper[1].keys[0].textSizeDp)

        // Symbols Page 1 swaps $ and ₽ by language
        val enSym1 = Layouts.buildRows(Language.EN, KeyboardPage.SYMBOLS_1, ShiftState.LOWER)
        val ruSym1 = Layouts.buildRows(Language.RU, KeyboardPage.SYMBOLS_1, ShiftState.LOWER)
        assertEquals("$", enSym1[2].keys[2].label)
        assertEquals("₽", enSym1[2].keys[2].hint)
        assertEquals("₽", ruSym1[2].keys[2].label)
        assertEquals("$", ruSym1[2].keys[2].hint)

        // Symbols Page 2 & Numpad row shapes
        val enSym2 = Layouts.buildRows(Language.EN, KeyboardPage.SYMBOLS_2, ShiftState.LOWER)
        assertEquals(listOf(10, 10, 10, 10, 6), enSym2.map { it.keys.size })
        val numpad = Layouts.buildRows(Language.EN, KeyboardPage.NUMPAD, ShiftState.LOWER)
        assertEquals(listOf(8, 5, 5, 5, 7), numpad.map { it.keys.size })

        // Period 2x8 popup
        assertEquals(2, Layouts.periodPopup.rows.size)
        assertEquals(8, Layouts.periodPopup.rows[0].size)
        assertEquals(8, Layouts.periodPopup.rows[1].size)
        assertEquals(",", Layouts.periodPopup.charAt(Layouts.periodPopup.defaultRow, Layouts.periodPopup.defaultCol))

        // Functional key styles across letter and numpad pages
        assertEquals(KeyStyle.DIGIT, enRows[0].keys[0].style)
        assertEquals(KeyStyle.CHARACTER, enRows[1].keys[0].style)
        assertEquals(KeyStyle.MODIFIER, enRows[3].keys[0].style) // Shift
        assertEquals(KeyStyle.MODIFIER, enRows[3].keys[8].style) // Backspace
        assertEquals(KeyStyle.MODIFIER, enRows[4].keys[0].style) // #1?
        assertEquals(KeyStyle.MODIFIER, enRows[4].keys[1].style) // Globe
        assertEquals(KeyStyle.PUNCTUATION, enRows[4].keys[2].style) // ,
        assertEquals(KeyStyle.SPACE, enRows[4].keys[3].style) // Space bar
        assertEquals(KeyStyle.PUNCTUATION, enRows[4].keys[4].style) // .
        assertEquals(KeyStyle.ENTER, enRows[4].keys[5].style) // Enter
        assertEquals(KeyStyle.DIGIT, numpad[0].keys[0].style)
        assertEquals(KeyStyle.PUNCTUATION, numpad[1].keys[0].style) // +
        assertEquals(KeyStyle.CHARACTER, numpad[1].keys[1].style) // 1
        assertEquals(KeyStyle.MODIFIER, numpad[2].keys[4].style) // Numpad space
    }

    @Test
    fun layoutEngineIsolatesTopBarAndHasZeroDeadZonesAcrossFiveKeyRows() {
        val density = 2.625f
        val widthPx = 1080f
        val topBarPx = Theme.TOP_BAR_HEIGHT_DP * density
        val heightPx = Theme.TOTAL_HEIGHT_DP * density

        for (lang in Language.entries) {
            for (page in KeyboardPage.entries) {
                val keys = LayoutEngine.computeKeys(
                    rows = Layouts.buildRows(lang, page, ShiftState.LOWER),
                    totalWidthPx = widthPx,
                    density = density,
                )
                assertTrue(keys.isNotEmpty())
                var x = 0f
                while (x <= widthPx) {
                    // Top bar area never leaks touches into the digit row below
                    var barY = 0f
                    while (barY < topBarPx - 0.5f) {
                        assertNull(
                            "Top bar leaked into key at ($x, $barY) for $lang/$page",
                            LayoutEngine.findKeyAt(keys, x, barY),
                        )
                        barY += 11f
                    }
                    // Every coordinate across the 5-row keypad area maps to a key with zero dead zones
                    var y = topBarPx + 0.5f
                    while (y <= heightPx - 1f) {
                        val hit = LayoutEngine.findKeyAt(keys, x, y)
                        assertNotNull("Dead zone at ($x, $y) for $lang/$page", hit)
                        y += 11f
                    }
                    x += 13f
                }
            }
        }
    }

    @Test
    fun clipboardAndVoicePanelsAreMutuallyExclusiveAndResetOnStartInput() {
        val state = KeyboardState()
        assertFalse(state.clipboardPanelVisible)
        assertFalse(state.voiceUiState.visible)

        state.toggleClipboardPanel()
        assertTrue(state.clipboardPanelVisible)

        // Entering voice dictation closes clipboard history panel
        state.updateVoiceUiState(visible = true, phase = VoicePhase.CONNECTING)
        assertFalse(state.clipboardPanelVisible)
        assertTrue(state.voiceUiState.visible)

        // Opening clipboard history closes voice panel
        state.toggleClipboardPanel()
        assertTrue(state.clipboardPanelVisible)
        assertFalse(state.voiceUiState.visible)

        // Switching input field closes any open overlay panel
        state.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT,
            imeOptions = KeyboardState.IME_ACTION_NONE_FALLBACK,
        )
        assertFalse(state.clipboardPanelVisible)
        assertFalse(state.voiceUiState.visible)

        assertEquals("Paste", Language.EN.pasteLabel)
        assertEquals("Вставить", Language.RU.pasteLabel)
    }

    @Test
    fun expandedLongPressAlternatesCoverLatinEstonianCyrillicDigitsAndSymbols() {
        val enLower = Layouts.buildRows(Language.EN, KeyboardPage.LETTERS, ShiftState.LOWER)
        val enUpper = Layouts.buildRows(Language.EN, KeyboardPage.LETTERS, ShiftState.SHIFTED)

        // Digit row superscripts and fractions
        assertEquals(listOf("¹", "½", "⅓", "¼", "⅛"), enLower[0].keys[0].popup?.alternates)
        assertEquals(listOf("⁰", "ⁿ", "∅", "°"), enLower[0].keys[9].popup?.alternates)

        // English 'o' includes Estonian/European ö and õ first, and uppercases cleanly under Shift
        val oLower = enLower[1].keys[8]
        val oUpper = enUpper[1].keys[8]
        assertEquals("o", oLower.label)
        assertEquals(listOf("ö", "õ", "ó", "ò", "ô", "œ", "ø", "ō", "ő"), oLower.popup?.alternates)
        assertEquals("O", oUpper.label)
        assertEquals(listOf("Ö", "Õ", "Ó", "Ò", "Ô", "Œ", "Ø", "Ō", "Ő"), oUpper.popup?.alternates)

        // English 'a', 'u', 's', 'i', 'z', 'd' preserve corner symbol defaults + full diacritics
        assertEquals(listOf("@", "ä", "á", "à", "â", "ã", "å", "æ", "ā", "ą"), enLower[2].keys[0].popup?.alternates)
        assertEquals(listOf("@", "Ä", "Á", "À", "Â", "Ã", "Å", "Æ", "Ā", "Ą"), enUpper[2].keys[0].popup?.alternates)
        assertEquals(listOf("ü", "ú", "ù", "û", "ū", "ů", "ű", "ų"), enLower[1].keys[6].popup?.alternates)
        assertEquals(listOf("#", "š", "ß", "ś", "ş", "ș"), enLower[2].keys[1].popup?.alternates)
        assertEquals(listOf("#", "Š", "ẞ", "Ś", "Ş", "Ș"), enUpper[2].keys[1].popup?.alternates)
        assertEquals(listOf("í", "ì", "î", "ï", "ī", "į", "ı"), enLower[1].keys[7].popup?.alternates)
        assertEquals(listOf("Í", "Ì", "Î", "Ï", "Ī", "Į", "İ"), enUpper[1].keys[7].popup?.alternates)
        assertEquals(listOf("$", "€", "₽", "£", "¥", "ď", "đ", "ð"), enLower[2].keys[2].popup?.alternates)
        assertEquals(listOf("*", "ž", "ź", "ż"), enLower[3].keys[1].popup?.alternates)

        // Russian Cyrillic and typographic alternates + uppercase casing
        val ruLower = Layouts.buildRows(Language.RU, KeyboardPage.LETTERS, ShiftState.LOWER)
        val ruUpper = Layouts.buildRows(Language.RU, KeyboardPage.LETTERS, ShiftState.CAPS_LOCK)
        assertEquals(listOf("ё", "є", "ѣ", "é"), ruLower[1].keys[4].popup?.alternates)
        assertEquals(listOf("Ё", "Є", "Ѣ", "É"), ruUpper[1].keys[4].popup?.alternates)
        assertEquals(listOf(";", "і", "ї"), ruLower[3].keys[5].popup?.alternates)
        assertEquals(listOf(";", "І", "Ї"), ruUpper[3].keys[5].popup?.alternates)
        assertEquals(listOf("₽", "$", "€", "£", "¥", "₴", "₸", "₿"), ruLower[2].keys[2].popup?.alternates)
        assertEquals(listOf("-", "—", "–", "_"), ruLower[2].keys[5].popup?.alternates)

        // No popup across any layout/shift state duplicates items or repeats the key's primary label
        for (lang in Language.entries) {
            for (page in KeyboardPage.entries) {
                for (shift in ShiftState.entries) {
                    for (row in Layouts.buildRows(lang, page, shift)) {
                        for (key in row.keys) {
                            val popup = key.popup ?: continue
                            val items = popup.rows.flatten()
                            assertEquals(
                                "Duplicate popup entry on '${key.label}' ($lang/$page/$shift): $items",
                                items.size,
                                items.distinct().size,
                            )
                            if (key.label != ".") {
                                assertFalse(
                                    "Primary label '${key.label}' repeated in popup ($lang/$page/$shift)",
                                    items.contains(key.label),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun adaptivePopupGridPlacesPrimaryAlternateOverKeyAndFansInward() {
        val containerW = 1080f
        val cellW = 120f
        val pad = 13f
        val margin = 10f

        // Right-side 'o' key (~85% width): 'ö' sits directly above the key on bottom row, 'õ' 1 cell inward (left)
        val oPopup = PopupSpec.ofAlternates(listOf("ö", "õ", "ó", "ò", "ô", "œ", "ø", "ō", "ő"))
        val oKeyX = 918f
        val oResolved = oPopup.resolveForKey(oKeyX, containerW, cellW, pad, margin)
        assertEquals(2, oResolved.rows.size)
        assertEquals(1, oResolved.defaultRow)
        assertEquals("ö", oResolved.charAt(oResolved.defaultRow, oResolved.defaultCol))
        assertEquals("õ", oResolved.charAt(1, oResolved.defaultCol - 1))
        val oColUnderFinger = kotlin.math.floor((oKeyX - (oResolved.popupLeft + pad)) / cellW)
            .toInt()
            .coerceIn(0, oResolved.rows[1].lastIndex)
        assertEquals(oResolved.defaultCol, oColUnderFinger)

        // Left-side 'a' key (~10% width): '@' sits directly above the key at col 0, 'ä' 1 cell inward (right)
        val aPopup = PopupSpec.ofAlternates(listOf("@", "ä", "á", "à", "â", "ã", "å", "æ", "ā", "ą"))
        val aKeyX = 110f
        val aResolved = aPopup.resolveForKey(aKeyX, containerW, cellW, pad, margin)
        assertEquals(2, aResolved.rows.size)
        assertEquals(1, aResolved.defaultRow)
        assertEquals(0, aResolved.defaultCol)
        assertEquals("@", aResolved.charAt(1, 0))
        assertEquals("ä", aResolved.charAt(1, 1))
    }

    @Test
    fun topBarOverflowLadderMirrorsHiddenToolsToGlobeKeepsCompactPasteAndCentersScroll() {
        val d = 2.625f
        val w = 1080f // ~411.4 dp

        // 1. Short suggestions + fresh clip + AI ready: everything fits in top bar, Globe has only Settings
        val shortMax = floatArrayOf(48f * d, 58f * d, 52f * d)
        val shortMin = floatArrayOf(44f * d, 53f * d, 48f * d)
        val fitAll = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = true,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            quickPasteAvailable = true,
            aiState = AiProofreadUiState.READY,
            centerIndex = 1,
            textWidthsAtMaxPx = shortMax,
            textWidthsAtMinPx = shortMin,
        )
        assertTrue(fitAll.showLeftAi)
        assertTrue(fitAll.showRightHistory)
        assertTrue(fitAll.showCompactPaste)
        assertFalse(fitAll.showCenteredPaste)
        assertEquals(Theme.TEXT_SUGGESTION_DP, fitAll.resolvedTextSizeDp, 0.001f)
        assertEquals(0f, fitAll.maxScrollXPx, 0.01f)
        assertEquals(listOf(GlobeAction.SETTINGS), fitAll.globeActions)

        // 2. Medium-long suggestions (~295 dp total with slot padding) with fresh clip:
        //    strip with AI + History + CompactPaste is ~272 dp, without AI is ~316 dp -> hides AI first!
        val medMax = floatArrayOf(75f * d, 85f * d, 75f * d) // + 3*20dp pad = 295 dp
        val medMin = floatArrayOf(69f * d, 78f * d, 69f * d)
        val hideAiFirst = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = true,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            quickPasteAvailable = true,
            aiState = AiProofreadUiState.READY,
            centerIndex = 1,
            textWidthsAtMaxPx = medMax,
            textWidthsAtMinPx = medMin,
        )
        assertFalse(hideAiFirst.showLeftAi)
        assertTrue(hideAiFirst.showRightHistory)
        assertTrue(hideAiFirst.showCompactPaste)
        assertEquals(Theme.TEXT_SUGGESTION_DP, hideAiFirst.resolvedTextSizeDp, 0.001f)
        assertEquals(0f, hideAiFirst.maxScrollXPx, 0.01f)
        assertEquals(listOf(GlobeAction.SETTINGS, GlobeAction.AI_PROOFREAD), hideAiFirst.globeActions)

        // 3. Longer suggestions (~345 dp total with padding) with fresh clip:
        //    hides both AI and Clipboard History (mirroring both onto Globe), while keeping Priority-1 Compact Paste!
        val longMax = floatArrayOf(92f * d, 101f * d, 92f * d) // + 60dp pad = 345 dp (fits ~358 dp strip)
        val longMin = floatArrayOf(84f * d, 93f * d, 84f * d)
        val hideBothKeepPaste = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = true,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            quickPasteAvailable = true,
            aiState = AiProofreadUiState.READY,
            centerIndex = 1,
            textWidthsAtMaxPx = longMax,
            textWidthsAtMinPx = longMin,
        )
        assertFalse(hideBothKeepPaste.showLeftAi)
        assertFalse(hideBothKeepPaste.showRightHistory)
        assertTrue(hideBothKeepPaste.showCompactPaste)
        assertEquals(Theme.TEXT_SUGGESTION_DP, hideBothKeepPaste.resolvedTextSizeDp, 0.001f)
        assertEquals(0f, hideBothKeepPaste.maxScrollXPx, 0.01f)
        assertEquals(
            listOf(GlobeAction.SETTINGS, GlobeAction.CLIPBOARD_HISTORY, GlobeAction.AI_PROOFREAD),
            hideBothKeepPaste.globeActions,
        )

        // 4. Anti-flicker latch keeps hidden buttons suppressed mid-word even when candidates momentarily narrow
        val latched = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = true,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            quickPasteAvailable = false,
            aiState = AiProofreadUiState.READY,
            centerIndex = 0,
            textWidthsAtMaxPx = floatArrayOf(70f * d),
            textWidthsAtMinPx = floatArrayOf(64f * d),
            aiLatchedHidden = true,
            historyLatchedHidden = true,
        )
        assertFalse(latched.showLeftAi)
        assertFalse(latched.showRightHistory)
        assertEquals(
            listOf(GlobeAction.SETTINGS, GlobeAction.CLIPBOARD_HISTORY, GlobeAction.AI_PROOFREAD),
            latched.globeActions,
        )

        // 5. UNDO_AVAILABLE stays pinned on the left even under long suggestions
        val pinnedUndo = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = true,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            quickPasteAvailable = false,
            aiState = AiProofreadUiState.UNDO_AVAILABLE,
            centerIndex = 1,
            textWidthsAtMaxPx = longMax,
            textWidthsAtMinPx = longMin,
        )
        assertTrue(pinnedUndo.showLeftAi)
        assertFalse(pinnedUndo.showRightHistory)
        assertEquals(listOf(GlobeAction.SETTINGS, GlobeAction.CLIPBOARD_HISTORY), pinnedUndo.globeActions)

        // 6. Asymmetric candidates share elastic width without scrolling or truncating
        val asymMax = floatArrayOf(36f * d, 110f * d, 150f * d) // 56 + 130 + 170 = 356 dp <= 399 dp
        val asymMin = floatArrayOf(33f * d, 101f * d, 138f * d)
        val asym = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = true,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            quickPasteAvailable = false,
            aiState = AiProofreadUiState.HIDDEN,
            centerIndex = 1,
            textWidthsAtMaxPx = asymMax,
            textWidthsAtMinPx = asymMin,
        )
        assertEquals(0f, asym.maxScrollXPx, 0.01f)
        assertTrue((asym.slotRightsPx[2] - asym.slotLeftsPx[2]) >= 170f * d - 0.5f)

        // 7. Three ultra-long words never shrink below 14.0 dp, activate horizontal scroll,
        //    and center the primary middle candidate in view by default
        val hugeMax = floatArrayOf(180f * d, 175f * d, 185f * d)
        val hugeMin = floatArrayOf(165f * d, 160f * d, 170f * d) // 185 + 180 + 190 = 555 dp > 399 dp
        val huge = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = true,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            quickPasteAvailable = false,
            aiState = AiProofreadUiState.READY,
            centerIndex = 1,
            textWidthsAtMaxPx = hugeMax,
            textWidthsAtMinPx = hugeMin,
        )
        assertEquals(Theme.TEXT_SUGGESTION_MIN_DP, huge.resolvedTextSizeDp, 0.001f)
        assertTrue(huge.maxScrollXPx > 100f * d)
        assertTrue(huge.defaultScrollXPx > 10f * d)
        assertTrue(huge.defaultScrollXPx < huge.maxScrollXPx - 10f * d)
        val visStart = huge.defaultScrollXPx
        val visEnd = visStart + huge.stripRect.width
        assertTrue("Primary word left must be fully visible", huge.slotLeftsPx[1] >= visStart)
        assertTrue("Primary word right must be fully visible", huge.slotRightsPx[1] <= visEnd)

        // 8. Globe popup places SETTINGS directly over Globe (col 0) and fans overflow tools to the right
        val enKeys = LayoutEngine.computeKeys(
            rows = Layouts.buildRows(Language.EN, KeyboardPage.LETTERS, ShiftState.LOWER),
            totalWidthPx = w,
            density = d,
        )
        val globePlaced = enKeys.first { it.spec.action == KeyAction.ToggleLanguage }
        val globePopup = PopupSpec.ofAlternates(huge.globeActions.map { it.popupToken })
        val globeLayout = globePopup.resolveForKey(
            keyCenterX = globePlaced.drawRect.centerX,
            containerWidth = w,
            cellWidthPx = 46f * d,
            padPx = 5f * d,
            marginPx = 4f * d,
        )
        assertEquals(1, globeLayout.rows.size)
        assertEquals(0, globeLayout.defaultCol)
        assertEquals(GlobeAction.SETTINGS, GlobeAction.fromToken(globeLayout.charAt(0, 0)))
        assertEquals(GlobeAction.CLIPBOARD_HISTORY, GlobeAction.fromToken(globeLayout.charAt(0, 1)))
        assertEquals(GlobeAction.AI_PROOFREAD, GlobeAction.fromToken(globeLayout.charAt(0, 2)))
    }
}

private val KeyboardState.Companion.IME_ACTION_NONE_FALLBACK: Int
    get() = 0
