package dev.vibecoder.lexiskeyboard

class KeyboardState(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    autoCapitalizationEnabled: Boolean = KeyboardSettings.DEFAULT_AUTO_CAPITALIZATION,
    voiceInputEnabled: Boolean = KeyboardSettings.DEFAULT_VOICE_INPUT_ENABLED,
    templatesAvailable: Boolean = true,
) {
    var language: Language = Language.EN
        private set

    var shiftState: ShiftState = ShiftState.LOWER
        private set

    var page: KeyboardPage = KeyboardPage.LETTERS
        private set

    var enterAction: EnterAction = EnterAction.NEWLINE
        private set

    var inputType: Int = 0
        private set

    var autoCapitalizationEnabled: Boolean = autoCapitalizationEnabled
        private set

    var voiceInputEnabled: Boolean = voiceInputEnabled
        private set

    var templatesAvailable: Boolean = templatesAvailable
        private set

    var heightPreset: KeyboardHeightPreset = KeyboardSettings.DEFAULT_KEYBOARD_HEIGHT_PRESET
        private set

    var voiceUiState: VoiceUiState = VoiceUiState()
        private set

    var clipboardPanelVisible: Boolean = false
        private set

    var templatesPanelVisible: Boolean = false
        private set

    var toolbarExpanded: Boolean = false
        private set

    var suggestionEvaluation: SuggestionEvaluation = SuggestionEvaluation.EMPTY
        private set

    var hasActiveComposingWord: Boolean = false
        private set

    var aiProofreadUiState: AiProofreadUiState = AiProofreadUiState.HIDDEN
        private set

    val isPasswordField: Boolean
        get() = isPasswordInputType(inputType)

    val isVoiceInputAvailable: Boolean
        get() = voiceInputEnabled && !isPasswordField && page != KeyboardPage.NUMPAD

    fun isShowingWordSuggestions(hasInlineAutofill: Boolean): Boolean =
        !voiceUiState.visible &&
            !clipboardPanelVisible &&
            !templatesPanelVisible &&
            !suggestionEvaluation.isEmpty &&
            (hasActiveComposingWord || !hasInlineAutofill)

    fun updateTypingUi(
        evaluation: SuggestionEvaluation,
        hasComposing: Boolean,
        proofreadState: AiProofreadUiState,
    ) {
        suggestionEvaluation = evaluation
        hasActiveComposingWord = hasComposing
        aiProofreadUiState = proofreadState
        if (evaluation.isEmpty) {
            toolbarExpanded = false
        }
    }

    fun setToolbarExpanded(expanded: Boolean, hasInlineAutofill: Boolean = false) {
        toolbarExpanded = expanded &&
            !voiceUiState.visible &&
            !clipboardPanelVisible &&
            !templatesPanelVisible &&
            (!suggestionEvaluation.isEmpty || hasInlineAutofill)
    }

    fun toggleToolbarExpanded(hasInlineAutofill: Boolean = false) {
        setToolbarExpanded(!toolbarExpanded, hasInlineAutofill = hasInlineAutofill)
    }

    fun collapseToolbar() {
        toolbarExpanded = false
    }

    private var isAutoShifted: Boolean = false
    private var autoCapsSuppressedForCursor: Boolean = false
    private var lastShiftTapMs: Long = Long.MIN_VALUE

    fun currentRows(
        metrics: KeyboardMetrics = Theme.PHONE_NORMAL_METRICS,
        totalWidthDp: Float = SpatialTouchModel.REF_WIDTH,
    ): List<RowSpec> = Layouts.buildRows(language, page, shiftState, metrics, totalWidthDp)

    fun setHeightPreset(preset: KeyboardHeightPreset) {
        heightPreset = preset
    }

    fun setAutoCapitalizationEnabled(enabled: Boolean) {
        autoCapitalizationEnabled = enabled
        if (!enabled && isAutoShifted && shiftState == ShiftState.SHIFTED) {
            shiftState = ShiftState.LOWER
            isAutoShifted = false
        }
    }

    fun setVoiceInputEnabled(enabled: Boolean) {
        voiceInputEnabled = enabled
        if (!enabled) {
            voiceUiState = VoiceUiState()
        }
    }

    fun setTemplatesAvailable(available: Boolean) {
        templatesAvailable = available
        if (!available) {
            templatesPanelVisible = false
        }
    }

    fun updateVoiceUiState(
        visible: Boolean = voiceUiState.visible,
        phase: VoicePhase = voiceUiState.phase,
        amplitude: Float = voiceUiState.amplitude,
        errorKind: VoiceErrorKind? = voiceUiState.errorKind,
    ) {
        if (visible) {
            clipboardPanelVisible = false
            templatesPanelVisible = false
            toolbarExpanded = false
        }
        voiceUiState = VoiceUiState(
            visible = visible,
            phase = phase,
            amplitude = amplitude.coerceIn(0f, 1f),
            errorKind = errorKind,
        )
    }

    fun hideVoicePanel() {
        voiceUiState = VoiceUiState()
    }

    fun toggleClipboardPanel() {
        clipboardPanelVisible = !clipboardPanelVisible
        if (clipboardPanelVisible) {
            templatesPanelVisible = false
            voiceUiState = VoiceUiState()
            toolbarExpanded = false
        }
    }

    fun hideClipboardPanel() {
        clipboardPanelVisible = false
    }

    fun toggleTemplatesPanel() {
        if (!templatesAvailable) return
        templatesPanelVisible = !templatesPanelVisible
        if (templatesPanelVisible) {
            clipboardPanelVisible = false
            voiceUiState = VoiceUiState()
            toolbarExpanded = false
        }
    }

    fun hideTemplatesPanel() {
        templatesPanelVisible = false
    }

    fun onStartInput(inputType: Int, imeOptions: Int) {
        this.inputType = inputType
        voiceUiState = VoiceUiState()
        clipboardPanelVisible = false
        templatesPanelVisible = false
        toolbarExpanded = false
        suggestionEvaluation = SuggestionEvaluation.EMPTY
        hasActiveComposingWord = false
        aiProofreadUiState = AiProofreadUiState.HIDDEN
        val inputClass = inputType and TYPE_MASK_CLASS
        page = if (inputClass == TYPE_CLASS_NUMBER || inputClass == TYPE_CLASS_PHONE) {
            KeyboardPage.NUMPAD
        } else {
            KeyboardPage.LETTERS
        }
        isAutoShifted = false
        autoCapsSuppressedForCursor = false
        lastShiftTapMs = Long.MIN_VALUE
        if (shiftState == ShiftState.SHIFTED || page == KeyboardPage.NUMPAD) {
            shiftState = ShiftState.LOWER
        }
        enterAction = resolveEnterAction(inputType, imeOptions)
    }

    fun onShiftPressed() {
        val now = clockMs()
        when (shiftState) {
            ShiftState.LOWER -> {
                val delta = now - lastShiftTapMs
                if (autoCapsSuppressedForCursor &&
                    lastShiftTapMs != Long.MIN_VALUE &&
                    delta in 0L..Theme.DOUBLE_TAP_SHIFT_MS
                ) {
                    // Rapid double-tap starting from auto-shifted locks Caps Lock
                    shiftState = ShiftState.CAPS_LOCK
                    isAutoShifted = false
                    autoCapsSuppressedForCursor = false
                    lastShiftTapMs = Long.MIN_VALUE
                } else {
                    lastShiftTapMs = now
                    shiftState = ShiftState.SHIFTED
                    isAutoShifted = false
                    autoCapsSuppressedForCursor = false
                }
            }
            ShiftState.SHIFTED -> {
                val delta = now - lastShiftTapMs
                if (!isAutoShifted &&
                    lastShiftTapMs != Long.MIN_VALUE &&
                    delta in 0L..Theme.DOUBLE_TAP_SHIFT_MS
                ) {
                    shiftState = ShiftState.CAPS_LOCK
                    isAutoShifted = false
                    autoCapsSuppressedForCursor = false
                    lastShiftTapMs = Long.MIN_VALUE
                } else {
                    lastShiftTapMs = if (isAutoShifted) now else Long.MIN_VALUE
                    autoCapsSuppressedForCursor = isAutoShifted
                    shiftState = ShiftState.LOWER
                    isAutoShifted = false
                }
            }
            ShiftState.CAPS_LOCK -> {
                shiftState = ShiftState.LOWER
                isAutoShifted = false
                autoCapsSuppressedForCursor = true
                lastShiftTapMs = Long.MIN_VALUE
            }
        }
    }

    fun onCharacterCommitted() {
        autoCapsSuppressedForCursor = false
        toolbarExpanded = false
        if (shiftState == ShiftState.SHIFTED) {
            shiftState = ShiftState.LOWER
            isAutoShifted = false
        }
    }

    fun onTextModified() {
        autoCapsSuppressedForCursor = false
        toolbarExpanded = false
    }

    fun onCursorMoved() {
        autoCapsSuppressedForCursor = false
    }

    fun applyAutoCaps(shouldCapitalize: Boolean) {
        if (shiftState == ShiftState.CAPS_LOCK) return

        if (!autoCapitalizationEnabled || page == KeyboardPage.NUMPAD) {
            if (isAutoShifted && shiftState == ShiftState.SHIFTED) {
                shiftState = ShiftState.LOWER
                isAutoShifted = false
            }
            return
        }

        if (shouldCapitalize) {
            if (autoCapsSuppressedForCursor) return
            if (shiftState == ShiftState.LOWER) {
                shiftState = ShiftState.SHIFTED
                isAutoShifted = true
            }
        } else {
            autoCapsSuppressedForCursor = false
            if (isAutoShifted && shiftState == ShiftState.SHIFTED) {
                shiftState = ShiftState.LOWER
                isAutoShifted = false
            }
        }
    }

    fun onToggleLanguage() {
        language = if (language == Language.EN) Language.RU else Language.EN
        page = KeyboardPage.LETTERS
        toolbarExpanded = false
        if (!isAutoShifted && shiftState == ShiftState.SHIFTED) {
            shiftState = ShiftState.LOWER
        }
    }

    fun onSwitchPage(target: KeyboardPage) {
        page = target
        toolbarExpanded = false
    }

    companion object {
        // Android InputType & EditorInfo bitmasks mirrored as pure constants for JVM unit tests
        const val TYPE_MASK_CLASS: Int = 0x0000000f
        const val TYPE_MASK_VARIATION: Int = 0x00000ff0
        const val TYPE_CLASS_TEXT: Int = 0x00000001
        const val TYPE_CLASS_NUMBER: Int = 0x00000002
        const val TYPE_CLASS_PHONE: Int = 0x00000003
        const val TYPE_TEXT_FLAG_MULTI_LINE: Int = 0x00020000
        const val TYPE_TEXT_VARIATION_PASSWORD: Int = 0x00000080
        const val TYPE_TEXT_VARIATION_VISIBLE_PASSWORD: Int = 0x00000090
        const val TYPE_TEXT_VARIATION_WEB_PASSWORD: Int = 0x000000e0
        const val TYPE_NUMBER_VARIATION_PASSWORD: Int = 0x00000010

        const val IME_MASK_ACTION: Int = 0x000000ff
        const val IME_FLAG_NO_ENTER_ACTION: Int = 0x40000000
        const val IME_ACTION_GO: Int = 0x00000002
        const val IME_ACTION_SEARCH: Int = 0x00000003
        const val IME_ACTION_SEND: Int = 0x00000004
        const val IME_ACTION_NEXT: Int = 0x00000005
        const val IME_ACTION_DONE: Int = 0x00000006

        fun isPasswordInputType(inputType: Int): Boolean {
            val cls = inputType and TYPE_MASK_CLASS
            val variation = inputType and TYPE_MASK_VARIATION
            return when (cls) {
                TYPE_CLASS_TEXT ->
                    variation == TYPE_TEXT_VARIATION_PASSWORD ||
                        variation == TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                        variation == TYPE_TEXT_VARIATION_WEB_PASSWORD
                TYPE_CLASS_NUMBER -> variation == TYPE_NUMBER_VARIATION_PASSWORD
                else -> false
            }
        }

        fun resolveEnterAction(inputType: Int, imeOptions: Int): EnterAction {
            if ((imeOptions and IME_FLAG_NO_ENTER_ACTION) != 0) {
                return EnterAction.NEWLINE
            }
            val isMultiLine = (inputType and TYPE_MASK_CLASS) == TYPE_CLASS_TEXT &&
                (inputType and TYPE_TEXT_FLAG_MULTI_LINE) != 0
            if (isMultiLine) {
                return EnterAction.NEWLINE
            }
            return when (imeOptions and IME_MASK_ACTION) {
                IME_ACTION_SEARCH -> EnterAction.SEARCH
                IME_ACTION_GO -> EnterAction.GO
                IME_ACTION_SEND -> EnterAction.SEND
                IME_ACTION_NEXT -> EnterAction.NEXT
                IME_ACTION_DONE -> EnterAction.DONE
                else -> EnterAction.NEWLINE
            }
        }
    }
}
