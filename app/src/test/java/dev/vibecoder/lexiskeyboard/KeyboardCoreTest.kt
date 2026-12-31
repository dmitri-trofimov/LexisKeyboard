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
        now = 1_090L
        state.onShiftReleased()
        assertEquals(ShiftState.SHIFTED, state.shiftState)

        // Character commit clears one-shot SHIFTED
        state.onCharacterCommitted()
        assertEquals(ShiftState.LOWER, state.shiftState)

        // Casual double-tap (120ms tap hold + 250ms release-to-press gap = 370ms down-to-down) -> CAPS_LOCK
        now = 2_000L
        state.onShiftPressed()
        assertEquals(ShiftState.SHIFTED, state.shiftState)
        now = 2_120L
        state.onShiftReleased()
        now = 2_370L
        state.onShiftPressed()
        assertEquals(ShiftState.CAPS_LOCK, state.shiftState)
        now = 2_450L
        state.onShiftReleased()
        assertEquals(ShiftState.CAPS_LOCK, state.shiftState)

        // Character commit preserves CAPS_LOCK
        state.onCharacterCommitted()
        assertEquals(ShiftState.CAPS_LOCK, state.shiftState)

        // Next tap clears CAPS_LOCK
        now = 2_600L
        state.onShiftPressed()
        assertEquals(ShiftState.LOWER, state.shiftState)
        now = 2_680L
        state.onShiftReleased()
        assertEquals(ShiftState.LOWER, state.shiftState)

        // Slow second tap (>350ms after release) cancels SHIFTED instead of locking Caps
        now = 5_000L
        state.onShiftPressed()
        assertEquals(ShiftState.SHIFTED, state.shiftState)
        now = 5_100L
        state.onShiftReleased()
        now = 5_500L
        state.onShiftPressed()
        assertEquals(ShiftState.LOWER, state.shiftState)
        now = 5_580L
        state.onShiftReleased()

        // Long-held unused Shift (>400ms hold) does not arm double-tap Caps Lock
        now = 7_000L
        state.onShiftPressed()
        now = 7_500L
        state.onShiftReleased()
        assertEquals(ShiftState.SHIFTED, state.shiftState)
        now = 7_600L
        state.onShiftPressed()
        assertEquals(ShiftState.LOWER, state.shiftState)

        // Typing a character between two fast Shift taps does not lock Caps Lock
        now = 9_000L
        state.onShiftPressed()
        now = 9_080L
        state.onShiftReleased()
        state.onCharacterCommitted()
        now = 9_200L
        state.onShiftPressed()
        assertEquals(ShiftState.SHIFTED, state.shiftState)
        now = 9_260L
        state.onShiftReleased()

        // Delayed selection update callback between Shift taps must not break double-tap Caps Lock
        state.onCursorMoved()
        now = 9_400L
        state.onShiftPressed()
        assertEquals(ShiftState.CAPS_LOCK, state.shiftState)
    }

    @Test
    fun shiftHoldChordingAndDragKeepUppercaseUntilRelease() {
        var now = 1_000L
        val state = KeyboardState(clockMs = { now }, autoCapitalizationEnabled = true)

        // Two-finger chording from LOWER keeps SHIFTED across multiple commits and auto-caps updates
        state.onShiftPressed()
        assertTrue(state.isShiftHeld)
        assertEquals(ShiftState.SHIFTED, state.shiftState)
        assertFalse(state.onShiftHoldActivated())

        state.onCharacterCommitted()
        state.applyAutoCaps(false)
        assertEquals(ShiftState.SHIFTED, state.shiftState)
        state.onCharacterCommitted()
        assertEquals(ShiftState.SHIFTED, state.shiftState)

        // Releasing Shift returns to LOWER and does not arm double-tap
        now = 1_150L
        assertTrue(state.onShiftReleased())
        assertFalse(state.isShiftHeld)
        assertEquals(ShiftState.LOWER, state.shiftState)
        now = 1_250L
        state.onShiftPressed()
        assertEquals(ShiftState.SHIFTED, state.shiftState)
        state.onShiftReleased(cancelled = true)
        state.onCharacterCommitted()
        assertEquals(ShiftState.LOWER, state.shiftState)

        // Chording / Shift-drag starting from auto-shifted restores uppercase on hold activation
        state.applyAutoCaps(true)
        assertEquals(ShiftState.SHIFTED, state.shiftState)
        now = 2_000L
        state.onShiftPressed()
        assertEquals(ShiftState.LOWER, state.shiftState)
        assertTrue(state.isShiftHeld)
        assertTrue(state.onShiftHoldActivated())
        assertEquals(ShiftState.SHIFTED, state.shiftState)
        state.onCharacterCommitted()
        assertEquals(ShiftState.SHIFTED, state.shiftState)
        assertTrue(state.onShiftReleased())
        assertEquals(ShiftState.LOWER, state.shiftState)

        // Switching away from LETTERS while holding Shift clears held state safely
        now = 3_000L
        state.onShiftPressed()
        state.onShiftHoldActivated()
        state.onSwitchPage(KeyboardPage.SYMBOLS_1)
        assertFalse(state.isShiftHeld)
        assertEquals(ShiftState.LOWER, state.shiftState)
    }

    @Test
    fun symbolsHoldTapDragChordCancelAndReset() {
        val state = KeyboardState()

        // Normal single tap on #1? from LETTERS stays on SYMBOLS_1 on release
        assertTrue(state.onSymbolsHoldStarted())
        assertEquals(KeyboardPage.SYMBOLS_1, state.page)
        assertTrue(state.isSymbolsHeld)
        assertFalse(state.onSymbolsReleased(cancelled = false))
        assertFalse(state.isSymbolsHeld)
        assertEquals(KeyboardPage.SYMBOLS_1, state.page)

        // Return to LETTERS and verify 1-finger drag / 2-hand chord returns to LETTERS on release
        state.onSwitchPage(KeyboardPage.LETTERS)
        assertTrue(state.onSymbolsHoldStarted())
        state.onSymbolsHoldActivated()
        state.onCharacterCommitted()
        assertEquals(KeyboardPage.SYMBOLS_1, state.page)
        assertTrue(state.isSymbolsHeld)

        // Switching to SYMBOLS_2 and back while holding #1? preserves the hold session
        state.onSwitchPage(KeyboardPage.SYMBOLS_2)
        assertTrue(state.isSymbolsHeld)
        state.onCharacterCommitted()
        assertTrue(state.onSymbolsReleased(cancelled = false))
        assertFalse(state.isSymbolsHeld)
        assertEquals(KeyboardPage.LETTERS, state.page)

        // Cancelling an unused #1? press (e.g. Android left-edge Back gesture) rolls back to LETTERS
        assertTrue(state.onSymbolsHoldStarted())
        assertEquals(KeyboardPage.SYMBOLS_1, state.page)
        assertTrue(state.onSymbolsReleased(cancelled = true))
        assertFalse(state.isSymbolsHeld)
        assertEquals(KeyboardPage.LETTERS, state.page)

        // Starting #1? from NUMPAD or SYMBOLS_2 does not arm a temporary hold session
        state.onSwitchPage(KeyboardPage.NUMPAD)
        assertFalse(state.onSymbolsHoldStarted())
        assertEquals(KeyboardPage.SYMBOLS_1, state.page)
        assertFalse(state.isSymbolsHeld)
        assertFalse(state.onSymbolsReleased(cancelled = true))
        assertEquals(KeyboardPage.SYMBOLS_1, state.page)

        state.onSwitchPage(KeyboardPage.SYMBOLS_2)
        assertFalse(state.onSymbolsHoldStarted())
        assertEquals(KeyboardPage.SYMBOLS_1, state.page)
        assertFalse(state.isSymbolsHeld)

        // Switching to NUMPAD, toggling language, or starting new input clears any active #1? hold
        state.onSwitchPage(KeyboardPage.LETTERS)
        assertTrue(state.onSymbolsHoldStarted())
        state.onSymbolsHoldActivated()
        state.onSwitchPage(KeyboardPage.NUMPAD)
        assertFalse(state.isSymbolsHeld)
        assertFalse(state.onSymbolsReleased(cancelled = false))
        assertEquals(KeyboardPage.NUMPAD, state.page)

        state.onSwitchPage(KeyboardPage.LETTERS)
        assertTrue(state.onSymbolsHoldStarted())
        state.onToggleLanguage()
        assertFalse(state.isSymbolsHeld)
        assertEquals(KeyboardPage.LETTERS, state.page)

        assertTrue(state.onSymbolsHoldStarted())
        state.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0)
        assertFalse(state.isSymbolsHeld)
        assertEquals(KeyboardPage.LETTERS, state.page)

        // Pressing #1? while holding Shift drops Shift hold and arms Symbols hold cleanly
        state.onShiftPressed()
        assertTrue(state.isShiftHeld)
        assertTrue(state.onSymbolsHoldStarted())
        assertFalse(state.isShiftHeld)
        assertTrue(state.isSymbolsHeld)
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
        now = 2_080L
        state.onShiftReleased()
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
        now = 3_110L
        state.onShiftReleased()
        now = 3_360L
        state.onShiftPressed()
        assertEquals(ShiftState.CAPS_LOCK, state.shiftState)
        now = 3_440L
        state.onShiftReleased()

        // Auto-caps never downgrades Caps Lock
        state.applyAutoCaps(false)
        assertEquals(ShiftState.CAPS_LOCK, state.shiftState)

        // Turning off Caps Lock suppresses immediate re-shift at the same cursor
        now = 4_000L
        state.onShiftPressed()
        now = 4_080L
        state.onShiftReleased()
        assertEquals(ShiftState.LOWER, state.shiftState)
        state.applyAutoCaps(true)
        assertEquals(ShiftState.LOWER, state.shiftState)
    }

    @Test
    fun manualShiftMidSentenceIsNotClearedByDelayedAutoCapsFalse() {
        val state = KeyboardState(autoCapitalizationEnabled = true)

        // User manually taps Shift mid-sentence
        state.onShiftPressed()
        state.onShiftReleased()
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
    fun clipboardTemplatesAndVoicePanelsAreMutuallyExclusiveAndResetOnStartInput() {
        val state = KeyboardState()
        assertFalse(state.clipboardPanelVisible)
        assertFalse(state.templatesPanelVisible)
        assertFalse(state.voiceUiState.visible)

        state.toggleClipboardPanel()
        assertTrue(state.clipboardPanelVisible)

        // Switching directly to Templates closes Clipboard History in 1 tap
        state.toggleTemplatesPanel()
        assertFalse(state.clipboardPanelVisible)
        assertTrue(state.templatesPanelVisible)

        // Switching back to Clipboard History closes Templates in 1 tap
        state.toggleClipboardPanel()
        assertTrue(state.clipboardPanelVisible)
        assertFalse(state.templatesPanelVisible)

        // Entering voice dictation closes any open sub-panel
        state.toggleTemplatesPanel()
        assertTrue(state.templatesPanelVisible)
        state.updateVoiceUiState(visible = true, phase = VoicePhase.CONNECTING)
        assertFalse(state.clipboardPanelVisible)
        assertFalse(state.templatesPanelVisible)
        assertTrue(state.voiceUiState.visible)

        // Opening Templates closes voice panel
        state.toggleTemplatesPanel()
        assertTrue(state.templatesPanelVisible)
        assertFalse(state.voiceUiState.visible)

        // Direct Boot lock hides and blocks opening Templates until unlocked
        state.setTemplatesAvailable(false)
        assertFalse(state.templatesPanelVisible)
        state.toggleTemplatesPanel()
        assertFalse(state.templatesPanelVisible)
        state.setTemplatesAvailable(true)
        state.toggleTemplatesPanel()
        assertTrue(state.templatesPanelVisible)

        // Switching input field closes any open overlay panel
        state.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT,
            imeOptions = 0,
        )
        assertFalse(state.clipboardPanelVisible)
        assertFalse(state.templatesPanelVisible)
        assertFalse(state.voiceUiState.visible)

        assertEquals("Paste", Language.EN.pasteLabel)
        assertEquals("Вставить", Language.RU.pasteLabel)
        assertEquals("No saved templates", Language.EN.templatesEmptyLabel)
        assertEquals("Нет сохранённых шаблонов", Language.RU.templatesEmptyLabel)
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
    fun longPressPickerDragOutCancelsAndReturningRestoresSelection() {
        val d = 2.5f
        val containerW = 411f * d
        val cellW = 46f * d
        val cellH = 54f * d
        val pad = 5f * d
        val margin = 4f * d
        val keyCenterX = 225f * d
        val keyTop = 100f * d
        val keyBottom = 147.2f * d
        val originY = 124f * d
        val popupTop = keyTop - (cellH + 2f * pad) - 8f * d

        // Russian 'г' -> [ґ, ғ, ѓ]
        val popup = PopupSpec.ofAlternates(listOf("ґ", "ғ", "ѓ"))
        val resolved = popup.resolveForKey(keyCenterX, containerW, cellW, pad, margin)

        // Horizontal slide at key level stays active and selects neighboring cells
        val insideHit = resolved.resolveCell(
            pointerX = keyCenterX,
            pointerY = originY,
            popupTop = popupTop,
            cellHeightPx = cellH,
            padPx = pad,
            anchorKeyBottom = keyBottom,
            originY = originY,
            density = d,
        )
        assertNotNull(insideHit)
        assertEquals("ґ", resolved.charAt(insideHit!!.first, insideHit.second))

        // Dragging down onto the next row cancels selection
        val downCancel = resolved.resolveCell(
            pointerX = keyCenterX,
            pointerY = keyBottom + (Theme.POPUP_CANCEL_BOTTOM_MARGIN_DP + 4f) * d,
            popupTop = popupTop,
            cellHeightPx = cellH,
            padPx = pad,
            anchorKeyBottom = keyBottom,
            originY = originY,
            density = d,
        )
        assertNull(downCancel)

        // Starting near the bottom edge of the key requires dragging at least POPUP_CANCEL_ORIGIN_DOWN_DP down
        val lowOriginY = keyBottom - 2f * d
        val smallSlip = resolved.resolveCell(
            pointerX = keyCenterX,
            pointerY = keyBottom + (Theme.POPUP_CANCEL_BOTTOM_MARGIN_DP + 2f) * d,
            popupTop = popupTop,
            cellHeightPx = cellH,
            padPx = pad,
            anchorKeyBottom = keyBottom,
            originY = lowOriginY,
            density = d,
        )
        assertNotNull(smallSlip)
        val intentionalLowDrag = resolved.resolveCell(
            pointerX = keyCenterX,
            pointerY = lowOriginY + (Theme.POPUP_CANCEL_ORIGIN_DOWN_DP + 2f) * d,
            popupTop = popupTop,
            cellHeightPx = cellH,
            padPx = pad,
            anchorKeyBottom = keyBottom,
            originY = lowOriginY,
            density = d,
        )
        assertNull(intentionalLowDrag)

        // Small horizontal overshoot keeps edge cell selected; dragging far past left/right/top cancels
        val slightOvershoot = resolved.resolveCell(
            pointerX = resolved.popupLeft - 12f * d,
            pointerY = popupTop + cellH * 0.5f,
            popupTop = popupTop,
            cellHeightPx = cellH,
            padPx = pad,
            anchorKeyBottom = keyBottom,
            originY = originY,
            density = d,
        )
        assertNotNull(slightOvershoot)
        assertEquals(0, slightOvershoot!!.second)

        assertNull(
            resolved.resolveCell(
                pointerX = resolved.popupLeft - (Theme.POPUP_CANCEL_OUTER_MARGIN_DP + 2f) * d,
                pointerY = popupTop + cellH * 0.5f,
                popupTop = popupTop,
                cellHeightPx = cellH,
                padPx = pad,
                anchorKeyBottom = keyBottom,
                originY = originY,
                density = d,
            ),
        )
        assertNull(
            resolved.resolveCell(
                pointerX = resolved.popupLeft + resolved.popupWidth + (Theme.POPUP_CANCEL_OUTER_MARGIN_DP + 2f) * d,
                pointerY = popupTop + cellH * 0.5f,
                popupTop = popupTop,
                cellHeightPx = cellH,
                padPx = pad,
                anchorKeyBottom = keyBottom,
                originY = originY,
                density = d,
            ),
        )
        assertNull(
            resolved.resolveCell(
                pointerX = keyCenterX,
                pointerY = popupTop - (Theme.POPUP_CANCEL_OUTER_MARGIN_DP + 2f) * d,
                popupTop = popupTop,
                cellHeightPx = cellH,
                padPx = pad,
                anchorKeyBottom = keyBottom,
                originY = originY,
                density = d,
            ),
        )

        // Sliding back onto a cell restores selection cleanly
        val restored = resolved.resolveCell(
            pointerX = resolved.popupLeft + pad + cellW * 2.5f,
            pointerY = popupTop + pad + cellH * 0.5f,
            popupTop = popupTop,
            cellHeightPx = cellH,
            padPx = pad,
            anchorKeyBottom = keyBottom,
            originY = originY,
            density = d,
        )
        assertEquals(0 to 2, restored)
    }

    @Test
    fun rightAnchoredToolsCapsuleSupportsIdleAutofillAndOverlayGlideSuggestions() {
        val d = 2.625f
        val w = 1080f // ~411.4 dp
        val rightEdge = w - Theme.TOP_BAR_EDGE_MARGIN_DP * d

        // 1. Idle empty text field with voice enabled: right-anchored capsule holds [Settings, Clipboard, Templates, Voice]
        val idleEmpty = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = false,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            quickPasteAvailable = false,
            voiceInputAvailable = true,
            aiState = AiProofreadUiState.HIDDEN,
            centerIndex = 0,
            textWidthsAtMaxPx = FloatArray(0),
            textWidthsAtMinPx = FloatArray(0),
        )
        assertFalse(idleEmpty.isCollapsible)
        assertNull(idleEmpty.toggleRect)
        assertEquals(
            listOf(
                ToolbarTool.SETTINGS,
                ToolbarTool.CLIPBOARD_HISTORY,
                ToolbarTool.TEMPLATES,
                ToolbarTool.VOICE_INPUT,
            ),
            idleEmpty.capsuleTools.map { it.tool },
        )
        assertEquals(rightEdge, idleEmpty.capsuleExpandedRect.right, 0.01f)
        assertEquals(idleEmpty.capsuleCollapsedRect, idleEmpty.capsuleExpandedRect)
        // Equal optical vertical clearance above capsule and between capsule and Row 1 digits (7.0 dp each)
        val row1DigitTop = (Theme.TOP_BAR_HEIGHT_DP + Theme.PADDING_TOP_DP) * d
        val gapAboveCapsule = idleEmpty.capsuleExpandedRect.top
        val gapBelowCapsuleToDigits = row1DigitTop - idleEmpty.capsuleExpandedRect.bottom
        assertEquals(gapAboveCapsule, gapBelowCapsuleToDigits, 0.05f)
        assertFalse(idleEmpty.showSuggestions)
        assertFalse(idleEmpty.showIdlePaste)

        // 2. Idle with AI ready + Voice + Quick-Paste: 5 tools grouped in right capsule, Quick-Paste on left
        val idleFullWithPaste = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = false,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            quickPasteAvailable = true,
            voiceInputAvailable = true,
            aiState = AiProofreadUiState.READY,
            centerIndex = 0,
            textWidthsAtMaxPx = FloatArray(0),
            textWidthsAtMinPx = FloatArray(0),
        )
        assertFalse(idleFullWithPaste.isCollapsible)
        assertEquals(
            listOf(
                ToolbarTool.SETTINGS,
                ToolbarTool.AI_PROOFREAD,
                ToolbarTool.CLIPBOARD_HISTORY,
                ToolbarTool.TEMPLATES,
                ToolbarTool.VOICE_INPUT,
            ),
            idleFullWithPaste.capsuleTools.map { it.tool },
        )
        assertTrue(idleFullWithPaste.showIdlePaste)
        assertTrue(idleFullWithPaste.stripRect.right < idleFullWithPaste.capsuleExpandedRect.left)
        assertTrue(idleFullWithPaste.stripRect.width > 170f * d)

        // 3. Idle password/numpad field (voice & AI suppressed): 3 tools [Settings, Clipboard, Templates];
        //    Direct Boot before unlock (templatesAvailable = false) omits Templates -> [Settings, Clipboard].
        val idlePassword = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = false,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            quickPasteAvailable = true,
            voiceInputAvailable = false,
            aiState = AiProofreadUiState.HIDDEN,
            centerIndex = 0,
            textWidthsAtMaxPx = FloatArray(0),
            textWidthsAtMinPx = FloatArray(0),
        )
        assertEquals(
            listOf(ToolbarTool.SETTINGS, ToolbarTool.CLIPBOARD_HISTORY, ToolbarTool.TEMPLATES),
            idlePassword.capsuleTools.map { it.tool },
        )
        assertTrue(idlePassword.capsuleExpandedRect.width < idleFullWithPaste.capsuleExpandedRect.width)

        val directBootLocked = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = false,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            templatesAvailable = false,
            quickPasteAvailable = false,
            voiceInputAvailable = false,
            aiState = AiProofreadUiState.HIDDEN,
            centerIndex = 0,
            textWidthsAtMaxPx = FloatArray(0),
            textWidthsAtMinPx = FloatArray(0),
        )
        assertEquals(
            listOf(ToolbarTool.SETTINGS, ToolbarTool.CLIPBOARD_HISTORY),
            directBootLocked.capsuleTools.map { it.tool },
        )

        // 4. Inline autofill makes the right capsule collapsible so autofill chips get full left/center strip
        val autofillLayout = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = false,
            inlineAutofillVisible = true,
            clipboardPanelVisible = false,
            quickPasteAvailable = true,
            voiceInputAvailable = true,
            aiState = AiProofreadUiState.HIDDEN,
            centerIndex = 0,
            textWidthsAtMaxPx = FloatArray(0),
            textWidthsAtMinPx = FloatArray(0),
        )
        assertTrue(autofillLayout.isCollapsible)
        assertNotNull(autofillLayout.toggleRect)
        assertFalse(autofillLayout.showSuggestions)
        assertFalse(autofillLayout.showIdlePaste)
        assertEquals(Theme.TOP_BAR_CAPSULE_TOGGLE_WIDTH_DP * d, autofillLayout.capsuleCollapsedRect.width, 0.01f)
        assertTrue(autofillLayout.capsuleExpandedRect.width > autofillLayout.capsuleCollapsedRect.width + 100f * d)
        assertTrue(autofillLayout.stripRect.right < autofillLayout.capsuleCollapsedRect.left)

        // 5. Clipboard History or Templates panel open hides AI, suggestions, and Quick-Paste while keeping tools open
        val clipboardOpen = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = false,
            inlineAutofillVisible = false,
            clipboardPanelVisible = true,
            quickPasteAvailable = true,
            voiceInputAvailable = true,
            aiState = AiProofreadUiState.READY,
            centerIndex = 0,
            textWidthsAtMaxPx = FloatArray(0),
            textWidthsAtMinPx = FloatArray(0),
        )
        assertFalse(clipboardOpen.isCollapsible)
        assertEquals(
            listOf(
                ToolbarTool.SETTINGS,
                ToolbarTool.CLIPBOARD_HISTORY,
                ToolbarTool.TEMPLATES,
                ToolbarTool.VOICE_INPUT,
            ),
            clipboardOpen.capsuleTools.map { it.tool },
        )
        assertFalse(clipboardOpen.showIdlePaste)

        val templatesOpen = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = true,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            templatesPanelVisible = true,
            quickPasteAvailable = true,
            voiceInputAvailable = true,
            aiState = AiProofreadUiState.READY,
            centerIndex = 1,
            textWidthsAtMaxPx = floatArrayOf(50f * d, 60f * d, 50f * d),
            textWidthsAtMinPx = floatArrayOf(45f * d, 55f * d, 45f * d),
        )
        assertFalse(templatesOpen.isCollapsible)
        assertFalse(templatesOpen.showSuggestions)
        assertFalse(templatesOpen.showIdlePaste)
        assertFalse(templatesOpen.showCompactPaste)
        assertEquals(
            listOf(
                ToolbarTool.SETTINGS,
                ToolbarTool.CLIPBOARD_HISTORY,
                ToolbarTool.TEMPLATES,
                ToolbarTool.VOICE_INPUT,
            ),
            templatesOpen.capsuleTools.map { it.tool },
        )

        // 6. Typing with word suggestions + fresh clip: compact Paste on left, suggestions in middle,
        //    collapsible ( ‹ ) capsule on right (sliding over suggestions on expand).
        val shortMax = floatArrayOf(48f * d, 58f * d, 52f * d)
        val shortMin = floatArrayOf(44f * d, 53f * d, 48f * d)
        val typingWithPaste = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = true,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            quickPasteAvailable = true,
            voiceInputAvailable = true,
            aiState = AiProofreadUiState.READY,
            centerIndex = 1,
            textWidthsAtMaxPx = shortMax,
            textWidthsAtMinPx = shortMin,
        )
        assertTrue(typingWithPaste.isCollapsible)
        assertNotNull(typingWithPaste.toggleRect)
        assertNull(typingWithPaste.pinnedLeftAiRect)
        assertTrue(typingWithPaste.showSuggestions)
        assertTrue(typingWithPaste.showCompactPaste)
        assertFalse(typingWithPaste.showIdlePaste)
        assertEquals(
            listOf(
                ToolbarTool.SETTINGS,
                ToolbarTool.AI_PROOFREAD,
                ToolbarTool.CLIPBOARD_HISTORY,
                ToolbarTool.TEMPLATES,
                ToolbarTool.VOICE_INPUT,
            ),
            typingWithPaste.capsuleTools.map { it.tool },
        )
        // Compact paste sits on left before suggestions strip; toggle sits on right after strip
        val compactPasteBox = LayoutEngine.computeCompactPasteRect(d)
        assertTrue(typingWithPaste.stripRect.left > compactPasteBox.right)
        assertTrue(typingWithPaste.stripRect.right < typingWithPaste.capsuleCollapsedRect.left)
        assertEquals(Theme.TEXT_SUGGESTION_DP, typingWithPaste.resolvedTextSizeDp, 0.001f)
        assertEquals(0f, typingWithPaste.maxScrollXPx, 0.01f)

        // 7. Pinned UNDO_AVAILABLE AI state stays on far left during suggestions (not duplicated in right capsule)
        val pinnedUndo = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = true,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            quickPasteAvailable = false,
            voiceInputAvailable = true,
            aiState = AiProofreadUiState.UNDO_AVAILABLE,
            centerIndex = 1,
            textWidthsAtMaxPx = shortMax,
            textWidthsAtMinPx = shortMin,
        )
        assertNotNull(pinnedUndo.pinnedLeftAiRect)
        assertTrue(pinnedUndo.isCollapsible)
        assertEquals(
            listOf(
                ToolbarTool.SETTINGS,
                ToolbarTool.CLIPBOARD_HISTORY,
                ToolbarTool.TEMPLATES,
                ToolbarTool.VOICE_INPUT,
            ),
            pinnedUndo.capsuleTools.map { it.tool },
        )
        assertTrue(pinnedUndo.stripRect.left > pinnedUndo.pinnedLeftAiRect!!.right)

        // 8. Asymmetric candidates share elastic width without scrolling or truncating
        val asymMax = floatArrayOf(36f * d, 110f * d, 130f * d) // 56 + 130 + 150 = 336 dp <= ~359 dp
        val asymMin = floatArrayOf(33f * d, 101f * d, 120f * d)
        val asym = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = true,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            quickPasteAvailable = false,
            voiceInputAvailable = true,
            aiState = AiProofreadUiState.HIDDEN,
            centerIndex = 1,
            textWidthsAtMaxPx = asymMax,
            textWidthsAtMinPx = asymMin,
        )
        assertEquals(0f, asym.maxScrollXPx, 0.01f)
        assertTrue((asym.slotRightsPx[2] - asym.slotLeftsPx[2]) >= 150f * d - 0.5f)

        // 9. Three ultra-long words never shrink below 14.0 dp, activate horizontal scroll,
        //    and center the primary middle candidate in view by default
        val hugeMax = floatArrayOf(180f * d, 175f * d, 185f * d)
        val hugeMin = floatArrayOf(165f * d, 160f * d, 170f * d)
        val huge = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = w,
            density = d,
            wordSuggestionsVisible = true,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            quickPasteAvailable = false,
            voiceInputAvailable = true,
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
    }

    @Test
    fun toolbarExpandedToggleLifecycleSupportsSuggestionsAutofillAndAutoCollapse() {
        val state = KeyboardState()
        assertFalse(state.toolbarExpanded)

        // Cannot expand when neither suggestions nor inline autofill are active (idle capsule already open)
        state.toggleToolbarExpanded(hasInlineAutofill = false)
        assertFalse(state.toolbarExpanded)

        // Can expand during inline autofill and collapse cleanly
        state.toggleToolbarExpanded(hasInlineAutofill = true)
        assertTrue(state.toolbarExpanded)
        state.collapseToolbar()
        assertFalse(state.toolbarExpanded)

        // With active suggestions, toggle expands and collapses cleanly
        val eval = SuggestionEvaluation(
            slots = listOf(SuggestionCandidate(text = "hello", score = 10f)),
            centerIndex = 0,
            autoCommitCandidate = null,
        )
        state.updateTypingUi(eval, hasComposing = true, proofreadState = AiProofreadUiState.HIDDEN)
        state.toggleToolbarExpanded()
        assertTrue(state.toolbarExpanded)
        state.toggleToolbarExpanded()
        assertFalse(state.toolbarExpanded)

        // Committing a character collapses expanded toolbar
        state.toggleToolbarExpanded()
        assertTrue(state.toolbarExpanded)
        state.onCharacterCommitted()
        assertFalse(state.toolbarExpanded)

        // Opening Clipboard History, Templates, or Voice Dictation collapses expanded toolbar
        state.toggleToolbarExpanded()
        assertTrue(state.toolbarExpanded)
        state.toggleClipboardPanel()
        assertFalse(state.toolbarExpanded)
        state.hideClipboardPanel()

        state.toggleToolbarExpanded()
        assertTrue(state.toolbarExpanded)
        state.toggleTemplatesPanel()
        assertFalse(state.toolbarExpanded)
        state.hideTemplatesPanel()

        state.toggleToolbarExpanded()
        assertTrue(state.toolbarExpanded)
        state.updateVoiceUiState(visible = true, phase = VoicePhase.CONNECTING)
        assertFalse(state.toolbarExpanded)
        state.hideVoicePanel()

        // Clearing suggestions collapses expanded toolbar
        state.toggleToolbarExpanded()
        assertTrue(state.toolbarExpanded)
        state.updateTypingUi(SuggestionEvaluation.EMPTY, hasComposing = false, proofreadState = AiProofreadUiState.HIDDEN)
        assertFalse(state.toolbarExpanded)
    }

    @Test
    fun adaptiveTabletAndHeightPresetsMaintainZeroDeadZonesStaggerAndSpatialMapping() {
        // 1. Phone Normal preserves exact 328.43 dp baseline; Tablet Portrait (~386.6 dp) and
        //    Tablet Landscape (356.0 dp) scale monotonically across Compact / Normal / Tall.
        val phoneCompact = Theme.resolveMetrics(411, 411, 891, KeyboardHeightPreset.COMPACT)
        val phoneNormal = Theme.resolveMetrics(411, 411, 891, KeyboardHeightPreset.NORMAL)
        val phoneTall = Theme.resolveMetrics(411, 411, 891, KeyboardHeightPreset.TALL)
        assertFalse(phoneNormal.isTablet)
        assertEquals(Theme.TOTAL_HEIGHT_DP, phoneNormal.totalHeightDp, 0.01f)
        assertTrue(phoneCompact.totalHeightDp < phoneNormal.totalHeightDp)
        assertTrue(phoneNormal.totalHeightDp < phoneTall.totalHeightDp)

        val tabPortCompact = Theme.resolveMetrics(824, 824, 1318, KeyboardHeightPreset.COMPACT)
        val tabPortNormal = Theme.resolveMetrics(824, 824, 1318, KeyboardHeightPreset.NORMAL)
        val tabPortTall = Theme.resolveMetrics(824, 824, 1318, KeyboardHeightPreset.TALL)
        assertTrue(tabPortNormal.isTablet)
        assertFalse(tabPortNormal.isLandscape)
        assertEquals(386.6f, tabPortNormal.totalHeightDp, 0.1f)
        assertTrue(tabPortCompact.totalHeightDp < tabPortNormal.totalHeightDp)
        assertTrue(tabPortNormal.totalHeightDp < tabPortTall.totalHeightDp)

        val tabLandNormal = Theme.resolveMetrics(824, 1318, 824, KeyboardHeightPreset.NORMAL)
        assertTrue(tabLandNormal.isTablet)
        assertTrue(tabLandNormal.isLandscape)
        assertEquals(356.0f, tabLandNormal.totalHeightDp, 0.1f)
        assertTrue(tabLandNormal.totalHeightDp in (phoneNormal.totalHeightDp + 15f)..(tabPortNormal.totalHeightDp - 15f))

        // Equal optical clearance above and below top-bar pills across all form factors
        for (m in listOf(phoneNormal, tabPortNormal, tabLandNormal, tabPortTall)) {
            val topGap = m.topBarVisualTopDp
            val botGap = (m.topBarHeightDp + m.paddingTopDp) - (m.topBarVisualTopDp + m.topBarPillHeightDp)
            assertEquals("Top-bar optical symmetry broken for $m", topGap, botGap, 0.02f)
        }

        // 2. Tablet Portrait (1752 px @ 2.125 density = 824.47 dp) staggers EN Row 3 ('a'..'l') cleanly
        //    by half a key pitch and preserves zero dead zones across all pages and presets.
        val tabDensity = 2.125f
        val tabWidthPx = 1752f
        val tabWidthDp = tabWidthPx / tabDensity
        val enTabKeys = LayoutEngine.computeKeys(
            rows = Layouts.buildRows(Language.EN, KeyboardPage.LETTERS, ShiftState.LOWER, tabPortNormal, tabWidthDp),
            totalWidthPx = tabWidthPx,
            density = tabDensity,
            metrics = tabPortNormal,
        )
        val qKey = enTabKeys.first { it.spec.label == "q" }
        val wKey = enTabKeys.first { it.spec.label == "w" }
        val aKey = enTabKeys.first { it.spec.label == "a" }
        val oKey = enTabKeys.first { it.spec.label == "o" }
        val pKey = enTabKeys.first { it.spec.label == "p" }
        val lKey = enTabKeys.first { it.spec.label == "l" }
        assertTrue(
            "Tablet 'a' center (${aKey.drawRect.centerX}) should stagger between 'q' (${qKey.drawRect.centerX}) and 'w' (${wKey.drawRect.centerX})",
            aKey.drawRect.centerX > qKey.drawRect.centerX + 20f && aKey.drawRect.centerX < wKey.drawRect.centerX - 10f,
        )
        assertTrue(
            "Tablet 'l' center (${lKey.drawRect.centerX}) should stagger between 'o' (${oKey.drawRect.centerX}) and 'p' (${pKey.drawRect.centerX})",
            lKey.drawRect.centerX > oKey.drawRect.centerX + 10f && lKey.drawRect.centerX < pKey.drawRect.centerX - 20f,
        )

        for (preset in KeyboardHeightPreset.entries) {
            val m = Theme.resolveMetrics(824, 824, 1318, preset)
            val topBarPx = m.topBarHeightDp * tabDensity
            val heightPx = m.totalHeightDp * tabDensity
            for (page in listOf(KeyboardPage.LETTERS, KeyboardPage.SYMBOLS_1, KeyboardPage.NUMPAD)) {
                val keys = LayoutEngine.computeKeys(
                    rows = Layouts.buildRows(Language.RU, page, ShiftState.CAPS_LOCK, m, tabWidthDp),
                    totalWidthPx = tabWidthPx,
                    density = tabDensity,
                    metrics = m,
                )
                var x = 0f
                while (x <= tabWidthPx) {
                    assertNull(LayoutEngine.findKeyAt(keys, x, topBarPx * 0.5f))
                    var y = topBarPx + 1f
                    while (y <= heightPx - 1f) {
                        assertNotNull("Dead zone on tablet $preset/$page at ($x, $y)", LayoutEngine.findKeyAt(keys, x, y))
                        y += 23f
                    }
                    x += 37f
                }
            }
        }

        // 3. SpatialTouchModel normalizes Y across taller tablet / Tall heights so key-center taps
        //    map to near-zero center distance on every row.
        val spatialEn = SpatialTouchModel(Language.EN)
        val tabHeightPx = tabPortTall.totalHeightDp * tabDensity
        val tabTopBarPx = tabPortTall.topBarHeightDp * tabDensity
        val tallEnKeys = LayoutEngine.computeKeys(
            rows = Layouts.buildRows(Language.EN, KeyboardPage.LETTERS, ShiftState.LOWER, tabPortTall, tabWidthDp),
            totalWidthPx = tabWidthPx,
            density = tabDensity,
            metrics = tabPortTall,
        )
        for (probe in listOf("q", "a", "g", "z", "m")) {
            val pk = tallEnKeys.first { it.spec.label == probe }
            val tap = spatialEn.createTap(
                typedText = probe,
                touchXPx = pk.drawRect.centerX,
                touchYPx = pk.drawRect.centerY,
                viewWidthPx = tabWidthPx,
                density = tabDensity,
                viewHeightPx = tabHeightPx,
                topBarHeightPx = tabTopBarPx,
            )
            assertNotNull(tap)
            val dist = spatialEn.tapCenterDistance(tap!!)
            assertTrue("Expected near-zero spatial center distance for '$probe' on tablet Tall, got $dist", dist in 0f..0.12f)
        }
    }

    @Test
    fun resolveTopBarLayoutClampsOverThreeSuggestionsSafely() {
        val widths = floatArrayOf(60f, 70f, 80f, 90f, 100f)
        val res = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = 1080f,
            density = 2.625f,
            wordSuggestionsVisible = true,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            quickPasteAvailable = false,
            voiceInputAvailable = true,
            aiState = AiProofreadUiState.HIDDEN,
            centerIndex = 1,
            textWidthsAtMaxPx = widths,
            textWidthsAtMinPx = widths,
        )
        assertEquals(3, res.slotLeftsPx.size)
        assertEquals(3, res.slotRightsPx.size)
    }

    @Test
    fun addWordCapsuleToolOrderingPanelSuppressionAnd360dpSixToolBounds() {
        val d = 3.0f
        val narrow360WidthPx = 360f * d
        val edgePx = Theme.TOP_BAR_EDGE_MARGIN_DP * d

        // 1. Collapsible 6-tool capsule on a narrow 360 dp phone fits cleanly inside [edge, width - edge]
        // without overlapping the right-hand ( › ) toggle button
        val sixToolsCollapsible = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = narrow360WidthPx,
            density = d,
            wordSuggestionsVisible = true,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            templatesPanelVisible = false,
            templatesAvailable = true,
            addWordAvailable = true,
            quickPasteAvailable = true,
            voiceInputAvailable = true,
            aiState = AiProofreadUiState.READY,
            centerIndex = 1,
            textWidthsAtMaxPx = floatArrayOf(50f * d, 65f * d, 50f * d),
            textWidthsAtMinPx = floatArrayOf(45f * d, 58f * d, 45f * d),
        )
        assertTrue(sixToolsCollapsible.isCollapsible)
        assertEquals(
            listOf(
                ToolbarTool.SETTINGS,
                ToolbarTool.ADD_TO_DICTIONARY,
                ToolbarTool.AI_PROOFREAD,
                ToolbarTool.CLIPBOARD_HISTORY,
                ToolbarTool.TEMPLATES,
                ToolbarTool.VOICE_INPUT,
            ),
            sixToolsCollapsible.capsuleTools.map { it.tool },
        )
        assertTrue(
            "6-tool expanded capsule left (${sixToolsCollapsible.capsuleExpandedRect.left}) must respect left edge ($edgePx) on 360 dp phone",
            sixToolsCollapsible.capsuleExpandedRect.left >= edgePx,
        )
        assertEquals(narrow360WidthPx - edgePx, sixToolsCollapsible.capsuleExpandedRect.right, 0.01f)
        for (i in sixToolsCollapsible.capsuleTools.indices) {
            val rect = sixToolsCollapsible.capsuleTools[i].rect
            assertEquals(Theme.TOP_BAR_CAPSULE_TOOL_WIDTH_DP * d, rect.width, 0.01f)
            if (i > 0) {
                assertEquals(sixToolsCollapsible.capsuleTools[i - 1].rect.right, rect.left, 0.01f)
            }
        }
        assertTrue(
            "Last tool must stay clear of the right-hand chevron toggle pocket",
            sixToolsCollapsible.capsuleTools.last().rect.right < sixToolsCollapsible.toggleRect!!.left,
        )

        // 2. Idle 6-tool capsule (e.g. cursor touching a word with 0 suggestions) on 360 dp phone
        val sixToolsIdle = LayoutEngine.resolveTopBarLayout(
            totalWidthPx = narrow360WidthPx,
            density = d,
            wordSuggestionsVisible = false,
            inlineAutofillVisible = false,
            clipboardPanelVisible = false,
            addWordAvailable = true,
            quickPasteAvailable = true,
            voiceInputAvailable = true,
            aiState = AiProofreadUiState.READY,
            centerIndex = 0,
            textWidthsAtMaxPx = FloatArray(0),
            textWidthsAtMinPx = FloatArray(0),
        )
        assertFalse(sixToolsIdle.isCollapsible)
        assertEquals(6, sixToolsIdle.capsuleTools.size)
        assertTrue(sixToolsIdle.capsuleExpandedRect.left >= edgePx)
        assertTrue(sixToolsIdle.stripRect.right < sixToolsIdle.capsuleExpandedRect.left)

        // 3. Opening Clipboard, Templates, or Voice panel hides ADD_TO_DICTIONARY
        val state = KeyboardState()
        state.updateTypingUi(
            evaluation = SuggestionEvaluation.EMPTY,
            hasComposing = false,
            proofreadState = AiProofreadUiState.HIDDEN,
            canAddWord = true,
        )
        assertTrue(state.isAddWordToDictionaryVisible)
        state.toggleClipboardPanel()
        assertFalse(state.isAddWordToDictionaryVisible)
        state.toggleTemplatesPanel()
        assertFalse(state.isAddWordToDictionaryVisible)
        state.hideTemplatesPanel()
        assertTrue(state.isAddWordToDictionaryVisible)
        state.updateVoiceUiState(visible = true, phase = VoicePhase.CONNECTING)
        assertFalse(state.isAddWordToDictionaryVisible)
    }

    @Test
    fun shiftTrackpadSelectConsumesHoldPreservesCapsLockAndAvoidsDoubleTapLock() {
        var nowMs = 1_000L
        val state = KeyboardState(clockMs = { nowMs })

        // 1. From LOWER: Shift + trackpad select drops back to LOWER on release and never arms double-tap Caps Lock
        state.onShiftPressed()
        assertEquals(ShiftState.SHIFTED, state.shiftState)
        assertFalse(state.onShiftTrackpadSelectStarted())
        nowMs += 80L
        assertTrue(state.onShiftReleased(cancelled = false))
        assertEquals(ShiftState.LOWER, state.shiftState)
        // Immediate next tap within 350 ms enters single SHIFTED, NOT CAPS_LOCK
        nowMs += 80L
        state.onShiftPressed()
        assertEquals(ShiftState.SHIFTED, state.shiftState)
        nowMs += 80L
        state.onShiftReleased(cancelled = false)

        // 2. From CAPS_LOCK: Shift + trackpad select restores and preserves CAPS_LOCK on release
        nowMs += 80L
        state.onShiftPressed()
        assertEquals(ShiftState.CAPS_LOCK, state.shiftState)
        state.onShiftReleased(cancelled = false)

        nowMs += 500L
        state.onShiftPressed()
        assertEquals(ShiftState.LOWER, state.shiftState)
        assertTrue(state.onShiftTrackpadSelectStarted())
        assertEquals(ShiftState.CAPS_LOCK, state.shiftState)
        assertFalse(state.onShiftReleased(cancelled = false))
        assertEquals(ShiftState.CAPS_LOCK, state.shiftState)

        // Plain tap without trackpad still exits CAPS_LOCK cleanly
        nowMs += 500L
        state.onShiftPressed()
        assertEquals(ShiftState.LOWER, state.shiftState)
        state.onShiftReleased(cancelled = false)
        assertEquals(ShiftState.LOWER, state.shiftState)

        // Mid-scrub re-entry without an active Shift press must not clear auto-caps suppression
        state.onCursorMoved()
        state.applyAutoCaps(true)
        assertEquals(ShiftState.SHIFTED, state.shiftState)
        state.onShiftPressed() // cancels auto-caps
        state.onShiftReleased(cancelled = false)
        assertEquals(ShiftState.LOWER, state.shiftState)
        assertFalse(state.onShiftTrackpadSelectStarted())
        state.applyAutoCaps(true)
        assertEquals(ShiftState.LOWER, state.shiftState)
    }

    @Test
    fun selectionCaseCycleShiftStateRestoresPreTapStateAndBlocksCapsLockArming() {
        var nowMs = 1_000L
        val state = KeyboardState(clockMs = { nowMs })
        state.onStartInput(KeyboardState.TYPE_CLASS_TEXT, KeyboardState.IME_ACTION_NONE_FALLBACK)
        state.updateTypingUi(
            evaluation = SuggestionEvaluation.EMPTY,
            hasComposing = false,
            proofreadState = AiProofreadUiState.READY,
            hasSelection = true,
        )
        assertTrue(state.isSelectionActionsVisible)

        // Rapid 3x taps on Shift keep cycling cleanly without locking Caps Lock
        repeat(3) {
            state.onShiftPressed()
            assertEquals(ShiftState.SHIFTED, state.shiftState)
            assertTrue(state.canCycleSelectionOnShiftRelease(cancelled = false))
            assertTrue(state.onSelectionCaseCycled())
            assertEquals(ShiftState.LOWER, state.shiftState)
            nowMs += 120L
        }

        // Shift hold-chord or Shift + Spacebar trackpad disables case-cycling on release
        state.onShiftPressed()
        state.onShiftHoldActivated()
        assertFalse(state.canCycleSelectionOnShiftRelease(cancelled = false))
        state.onShiftReleased(cancelled = false)

        state.onShiftPressed()
        state.onShiftTrackpadSelectStarted()
        assertFalse(state.canCycleSelectionOnShiftRelease(cancelled = false))
        state.onShiftReleased(cancelled = false)

        // Cancelled release never cycles case
        state.onShiftPressed()
        assertFalse(state.canCycleSelectionOnShiftRelease(cancelled = true))
        state.onShiftReleased(cancelled = true)
        state.onCharacterCommitted() // return to LOWER before locking CAPS_LOCK

        // CAPS_LOCK stays intact when cycling selection case via Shift tap
        state.updateTypingUi(
            evaluation = SuggestionEvaluation.EMPTY,
            hasComposing = false,
            proofreadState = AiProofreadUiState.HIDDEN,
            hasSelection = false,
        )
        state.onShiftPressed()
        state.onShiftReleased(cancelled = false)
        nowMs += 80L
        state.onShiftPressed()
        assertEquals(ShiftState.CAPS_LOCK, state.shiftState)
        state.onShiftReleased(cancelled = false)

        state.updateTypingUi(
            evaluation = SuggestionEvaluation.EMPTY,
            hasComposing = false,
            proofreadState = AiProofreadUiState.READY,
            hasSelection = true,
        )
        state.onShiftPressed()
        assertTrue(state.canCycleSelectionOnShiftRelease(cancelled = false))
        assertTrue(state.onSelectionCaseCycled())
        assertEquals(ShiftState.CAPS_LOCK, state.shiftState)

        // Password field suppresses selection actions and Shift case-cycling
        state.onStartInput(
            KeyboardState.TYPE_CLASS_TEXT or AutoCapitalizer.TYPE_TEXT_VARIATION_PASSWORD,
            KeyboardState.IME_ACTION_NONE_FALLBACK,
        )
        state.updateTypingUi(
            evaluation = SuggestionEvaluation.EMPTY,
            hasComposing = false,
            proofreadState = AiProofreadUiState.HIDDEN,
            hasSelection = true,
        )
        assertFalse(state.isSelectionActionsVisible)
        state.onShiftPressed()
        assertFalse(state.canCycleSelectionOnShiftRelease(cancelled = false))
    }

    @Test
    fun topBarSelectionActionsLayoutCollapsesCapsulePinsAiLeftAndFitsNarrowScreens() {
        val density = 2.625f
        for (widthDp in listOf(360f, 411.43f, 824.5f)) {
            val widthPx = widthDp * density
            val layout = LayoutEngine.resolveTopBarLayout(
                totalWidthPx = widthPx,
                density = density,
                wordSuggestionsVisible = false,
                inlineAutofillVisible = false,
                clipboardPanelVisible = false,
                templatesPanelVisible = false,
                templatesAvailable = true,
                addWordAvailable = false,
                selectionActionsVisible = true,
                copyPillWidthPx = 108f * density,
                cutPillWidthPx = 96f * density,
                quickPasteAvailable = true,
                voiceInputAvailable = true,
                aiState = AiProofreadUiState.READY,
                centerIndex = -1,
                textWidthsAtMaxPx = FloatArray(0),
                textWidthsAtMinPx = FloatArray(0),
            )
            assertTrue("Selection actions should be visible at ${widthDp}dp", layout.showSelectionActions)
            assertTrue("Right capsule must collapse during selection", layout.isCollapsible)
            assertNotNull(layout.toggleRect)
            assertNotNull("AI should pin on far left during selection when READY", layout.pinnedLeftAiRect)
            assertTrue("Compact Quick-Paste should show alongside selection actions", layout.showCompactPaste)
            assertFalse(
                "Pinned AI must not be duplicated inside the right capsule",
                layout.capsuleTools.any { it.tool == ToolbarTool.AI_PROOFREAD },
            )
            val copy = layout.copyRect!!
            val cut = layout.cutRect!!
            assertTrue("Copy must stay inside strip left", copy.left >= layout.stripRect.left - 0.5f)
            assertTrue("Cut must sit cleanly to the right of Copy", cut.left > copy.right)
            assertTrue("Cut must not overflow strip right at ${widthDp}dp", cut.right <= layout.stripRect.right + 0.5f)
            assertTrue("Strip must not overlap collapsed toggle", layout.stripRect.right < layout.toggleRect!!.left)
        }
    }

    @Test
    fun themePresetsResolveDistinctPalettesAndParseSafely() {
        assertEquals(KeyboardThemePreset.SAPPHIRE, KeyboardSettings.DEFAULT_KEYBOARD_THEME_PRESET)
        assertEquals(KeyboardThemePreset.SAPPHIRE, KeyboardThemePreset.fromStorage(null))
        assertEquals(KeyboardThemePreset.SAPPHIRE, KeyboardThemePreset.fromStorage("unknown"))
        assertEquals(KeyboardThemePreset.SAPPHIRE, KeyboardThemePreset.fromStorage("sapphire"))
        assertEquals(KeyboardThemePreset.SLATE, KeyboardThemePreset.fromStorage("SLATE"))
        assertEquals(KeyboardThemePreset.SLATE, KeyboardThemePreset.fromStorage("slate"))

        val sapphire = Theme.resolvePalette(KeyboardThemePreset.SAPPHIRE)
        assertEquals(Theme.BG_COLOR, sapphire.bgColor)
        assertEquals(Theme.KEY_CHAR_BG, sapphire.keyCharBg)
        assertEquals(Theme.KEY_ENTER_BG, sapphire.keyEnterBg)
        assertEquals(Theme.SUGGESTION_DIVIDER, sapphire.toolbarBorderColor)
        assertEquals(Theme.TEXT_HINT, sapphire.textHint)

        val slate = Theme.resolvePalette(KeyboardThemePreset.SLATE)
        assertEquals(0xFF29323D.toInt(), slate.bgColor)
        assertEquals(0, slate.keyCharBg)
        assertEquals(0, slate.keyDigitBg)
        assertEquals(0, slate.keyPunctBg)
        assertEquals(0, slate.keySpaceBg)
        assertEquals(0, slate.keyModBg)
        assertEquals(0, slate.keyEnterBg)
        assertEquals(0xFF3D4651.toInt(), slate.keyCharPressedBg)
        assertEquals(0xFF3D4651.toInt(), slate.keyEnterPressedBg)
        assertEquals(0xFF3D4651.toInt(), slate.toolbarSurfaceBg)
        assertEquals(0, slate.toolbarBorderColor)
        assertEquals(0xFFFFFFFF.toInt(), slate.textPrimary)
        assertEquals(0xFFD4D6D8.toInt(), slate.textHint)
        assertTrue(
            "Slate popup selected cell must contrast with popup background",
            slate.popupSelectedBg != slate.popupBg,
        )
        assertTrue(
            "Slate active capsule circle must contrast with toolbar capsule background",
            slate.activeCapsuleBg != slate.toolbarSurfaceBg,
        )
        assertEquals(0xFFFFFFFF.toInt(), slate.actionAccentBg)
        assertEquals(slate.bgColor, slate.voiceMicActiveIconColor)
        assertEquals(slate.toolbarSurfaceBg, slate.voiceEnterBg)
        assertEquals(slate.toolbarSurfaceBg, slate.accentPillBg)
        assertEquals(0xFF566270.toInt(), slate.popupSelectedBg)

        val state = KeyboardState()
        assertEquals(KeyboardThemePreset.SAPPHIRE, state.themePreset)
        state.setThemePreset(KeyboardThemePreset.SLATE)
        assertEquals(KeyboardThemePreset.SLATE, state.themePreset)
    }
}

private val KeyboardState.Companion.IME_ACTION_NONE_FALLBACK: Int
    get() = 0
