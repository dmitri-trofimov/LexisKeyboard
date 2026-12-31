package dev.vibecoder.lexiskeyboard

import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal enum class ImePanel {
    KEYPAD,
    CLIPBOARD,
    TEMPLATES,
    VOICE,
}

internal class PanelTransitionState(initialPanel: ImePanel = ImePanel.KEYPAD) {
    var current: ImePanel = initialPanel
        private set
    var outgoing: ImePanel? = null
        private set
    var progress: Float = 1f
        private set

    val isTransitioning: Boolean
        get() = outgoing != null && progress < 1f

    val involvesVoice: Boolean
        get() = current == ImePanel.VOICE || outgoing == ImePanel.VOICE

    /**
     * Eased `[0..1]` entrance progress for the incoming panel (Material fade-through:
     * starts at 25% of the transition so the outgoing panel clears first without muddying).
     */
    val incomingEased: Float
        get() {
            if (!isTransitioning) return 1f
            val t = ((progress - INCOMING_START) / (1f - INCOMING_START)).coerceIn(0f, 1f)
            val inv = 1f - t
            return 1f - inv * inv * inv
        }

    val incomingAlpha: Int
        get() = (incomingEased * 255f).roundToInt().coerceIn(0, 255)

    val outgoingAlpha: Int
        get() {
            if (outgoing == null) return 0
            val t = (progress / OUTGOING_END).coerceIn(0f, 1f)
            val smooth = t * t * (3f - 2f * t)
            return ((1f - smooth) * 255f).roundToInt().coerceIn(0, 255)
        }

    fun transitionTo(target: ImePanel, animate: Boolean): Boolean {
        if (target == current) {
            if (!animate) {
                outgoing = null
                progress = 1f
            }
            return false
        }
        if (!animate) {
            current = target
            outgoing = null
            progress = 1f
            return false
        }
        val activeOutgoing = outgoing
        if (activeOutgoing != null && progress < 1f) {
            if (target == activeOutgoing) {
                val reversedProgress = (1f - progress).coerceIn(0f, 1f)
                if (reversedProgress >= 0.995f) {
                    current = target
                    outgoing = null
                    progress = 1f
                    return false
                }
                outgoing = current
                current = target
                progress = reversedProgress
            } else {
                outgoing = if (progress < 0.5f) activeOutgoing else current
                current = target
                progress = 0f
            }
        } else {
            outgoing = current
            current = target
            progress = 0f
        }
        return true
    }

    fun remainingDurationMs(fullDurationMs: Long): Long =
        ((1f - progress.coerceIn(0f, 1f)) * fullDurationMs).roundToLong().coerceAtLeast(1L)

    fun onProgress(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        progress = clamped
        if (clamped >= 1f) {
            outgoing = null
        }
    }

    fun snapTo(target: ImePanel = current) {
        current = target
        outgoing = null
        progress = 1f
    }

    private companion object {
        const val OUTGOING_END: Float = 0.40f
        const val INCOMING_START: Float = 0.25f
    }
}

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

    var themePreset: KeyboardThemePreset = KeyboardSettings.DEFAULT_KEYBOARD_THEME_PRESET
        private set

    var voiceUiState: VoiceUiState = VoiceUiState()
        private set

    var clipboardPanelVisible: Boolean = false
        private set

    var templatesPanelVisible: Boolean = false
        private set

    internal val activePanel: ImePanel
        get() = when {
            voiceUiState.visible -> ImePanel.VOICE
            clipboardPanelVisible -> ImePanel.CLIPBOARD
            templatesPanelVisible -> ImePanel.TEMPLATES
            else -> ImePanel.KEYPAD
        }

    var toolbarExpanded: Boolean = false
        private set

    var suggestionEvaluation: SuggestionEvaluation = SuggestionEvaluation.EMPTY
        private set

    var hasActiveComposingWord: Boolean = false
        private set

    var aiProofreadUiState: AiProofreadUiState = AiProofreadUiState.HIDDEN
        private set

    var addWordToDictionaryAvailable: Boolean = false
        private set

    var hasActiveSelection: Boolean = false
        private set

    val isPasswordField: Boolean
        get() = isPasswordInputType(inputType)

    val isVoiceInputAvailable: Boolean
        get() = voiceInputEnabled && !isPasswordField && page != KeyboardPage.NUMPAD

    val isSelectionActionsVisible: Boolean
        get() = hasActiveSelection &&
            !isPasswordField &&
            !voiceUiState.visible &&
            !clipboardPanelVisible &&
            !templatesPanelVisible &&
            !hasActiveComposingWord

    val isAddWordToDictionaryVisible: Boolean
        get() = addWordToDictionaryAvailable &&
            !voiceUiState.visible &&
            !clipboardPanelVisible &&
            !templatesPanelVisible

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
        canAddWord: Boolean = false,
        hasSelection: Boolean = hasActiveSelection,
    ) {
        suggestionEvaluation = evaluation
        hasActiveComposingWord = hasComposing
        aiProofreadUiState = proofreadState
        addWordToDictionaryAvailable = canAddWord
        hasActiveSelection = hasSelection && !isPasswordField
        if (evaluation.isEmpty && !isSelectionActionsVisible) {
            toolbarExpanded = false
        }
    }

    fun setToolbarExpanded(expanded: Boolean, hasInlineAutofill: Boolean = false) {
        toolbarExpanded = expanded &&
            !voiceUiState.visible &&
            !clipboardPanelVisible &&
            !templatesPanelVisible &&
            (!suggestionEvaluation.isEmpty || hasInlineAutofill || isSelectionActionsVisible)
    }

    fun toggleToolbarExpanded(hasInlineAutofill: Boolean = false) {
        setToolbarExpanded(!toolbarExpanded, hasInlineAutofill = hasInlineAutofill)
    }

    fun collapseToolbar() {
        toolbarExpanded = false
    }

    private var isAutoShifted: Boolean = false
    private var autoCapsSuppressedForCursor: Boolean = false
    private var shiftHeld: Boolean = false
    private var shiftHoldUsed: Boolean = false
    private var shiftDownFromCapsLock: Boolean = false
    private var shiftDownPrevState: ShiftState? = null
    private var shiftDownPrevAutoShifted: Boolean = false
    private var shiftDownPrevAutoCapsSuppressed: Boolean = false
    private var symbolsHeld: Boolean = false
    private var symbolsHoldUsed: Boolean = false
    private var lastShiftDownMs: Long = Long.MIN_VALUE
    private var lastShiftReleaseMs: Long = Long.MIN_VALUE

    val isShiftHeld: Boolean
        get() = shiftHeld

    val isSymbolsHeld: Boolean
        get() = symbolsHeld

    fun currentRows(
        metrics: KeyboardMetrics = Theme.PHONE_NORMAL_METRICS,
        totalWidthDp: Float = SpatialTouchModel.REF_WIDTH,
    ): List<RowSpec> = Layouts.buildRows(language, page, shiftState, metrics, totalWidthDp)

    fun setHeightPreset(preset: KeyboardHeightPreset) {
        heightPreset = preset
    }

    fun setThemePreset(preset: KeyboardThemePreset) {
        themePreset = preset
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
        addWordToDictionaryAvailable = false
        hasActiveSelection = false
        val inputClass = inputType and TYPE_MASK_CLASS
        page = if (inputClass == TYPE_CLASS_NUMBER || inputClass == TYPE_CLASS_PHONE) {
            KeyboardPage.NUMPAD
        } else {
            KeyboardPage.LETTERS
        }
        isAutoShifted = false
        autoCapsSuppressedForCursor = false
        shiftHeld = false
        shiftHoldUsed = false
        shiftDownFromCapsLock = false
        shiftDownPrevState = null
        shiftDownPrevAutoShifted = false
        shiftDownPrevAutoCapsSuppressed = false
        symbolsHeld = false
        symbolsHoldUsed = false
        lastShiftDownMs = Long.MIN_VALUE
        lastShiftReleaseMs = Long.MIN_VALUE
        if (shiftState == ShiftState.SHIFTED || page == KeyboardPage.NUMPAD) {
            shiftState = ShiftState.LOWER
        }
        enterAction = resolveEnterAction(inputType, imeOptions)
    }

    fun onShiftPressed() {
        val now = clockMs()
        shiftDownPrevState = shiftState
        shiftDownPrevAutoShifted = isAutoShifted
        shiftDownPrevAutoCapsSuppressed = autoCapsSuppressedForCursor
        shiftHoldUsed = false
        shiftDownFromCapsLock = false
        when (shiftState) {
            ShiftState.LOWER -> {
                val delta = now - lastShiftReleaseMs
                if (autoCapsSuppressedForCursor &&
                    lastShiftReleaseMs != Long.MIN_VALUE &&
                    delta in 0L..Theme.DOUBLE_TAP_SHIFT_MS
                ) {
                    // Rapid double-tap starting from auto-shifted locks Caps Lock
                    shiftState = ShiftState.CAPS_LOCK
                    isAutoShifted = false
                    autoCapsSuppressedForCursor = false
                    shiftHeld = false
                    lastShiftDownMs = Long.MIN_VALUE
                    lastShiftReleaseMs = Long.MIN_VALUE
                } else {
                    shiftState = ShiftState.SHIFTED
                    isAutoShifted = false
                    autoCapsSuppressedForCursor = false
                    shiftHeld = true
                    lastShiftDownMs = now
                    lastShiftReleaseMs = Long.MIN_VALUE
                }
            }
            ShiftState.SHIFTED -> {
                val delta = now - lastShiftReleaseMs
                if (!isAutoShifted &&
                    lastShiftReleaseMs != Long.MIN_VALUE &&
                    delta in 0L..Theme.DOUBLE_TAP_SHIFT_MS
                ) {
                    shiftState = ShiftState.CAPS_LOCK
                    isAutoShifted = false
                    autoCapsSuppressedForCursor = false
                    shiftHeld = false
                    lastShiftDownMs = Long.MIN_VALUE
                    lastShiftReleaseMs = Long.MIN_VALUE
                } else {
                    val wasAuto = isAutoShifted
                    autoCapsSuppressedForCursor = wasAuto
                    shiftState = ShiftState.LOWER
                    isAutoShifted = false
                    shiftHeld = wasAuto
                    lastShiftDownMs = if (wasAuto) now else Long.MIN_VALUE
                    lastShiftReleaseMs = Long.MIN_VALUE
                }
            }
            ShiftState.CAPS_LOCK -> {
                shiftState = ShiftState.LOWER
                isAutoShifted = false
                autoCapsSuppressedForCursor = true
                shiftHeld = false
                shiftDownFromCapsLock = true
                lastShiftDownMs = Long.MIN_VALUE
                lastShiftReleaseMs = Long.MIN_VALUE
            }
        }
    }

    /**
     * Marks an active Shift press as a Spacebar trackpad selection modifier so releasing Shift
     * never arms double-tap Caps Lock and preserves a pre-existing Caps Lock state.
     * Returns `true` if [shiftState] changed (restoring [ShiftState.CAPS_LOCK]).
     */
    fun onShiftTrackpadSelectStarted(): Boolean {
        if (!shiftHeld && !shiftDownFromCapsLock) return false
        shiftHoldUsed = true
        shiftDownPrevState = null
        lastShiftDownMs = Long.MIN_VALUE
        lastShiftReleaseMs = Long.MIN_VALUE
        autoCapsSuppressedForCursor = false
        if (shiftDownFromCapsLock) {
            shiftDownFromCapsLock = false
            shiftState = ShiftState.CAPS_LOCK
            isAutoShifted = false
            return true
        }
        return false
    }

    /**
     * Marks an active Shift press as a hold-chord (two-finger uppercase typing) or Shift-drag
     * gesture. Returns `true` if [shiftState] changed (e.g. restoring uppercase from an
     * auto-shifted start) so callers can refresh key labels before resolving the target key.
     */
    fun onShiftHoldActivated(): Boolean {
        if (!shiftHeld) return false
        shiftHoldUsed = true
        shiftDownFromCapsLock = false
        shiftDownPrevState = null
        lastShiftDownMs = Long.MIN_VALUE
        lastShiftReleaseMs = Long.MIN_VALUE
        if (shiftState == ShiftState.LOWER) {
            shiftState = ShiftState.SHIFTED
            isAutoShifted = false
            autoCapsSuppressedForCursor = false
            return true
        }
        return false
    }

    /**
     * Returns `true` when releasing the active Shift touch should cycle the active selection's
     * case instead of toggling Shift/Caps Lock.
     */
    fun canCycleSelectionOnShiftRelease(cancelled: Boolean): Boolean =
        !cancelled &&
            !shiftHoldUsed &&
            hasActiveSelection &&
            !isPasswordField &&
            shiftDownPrevState != null

    /**
     * Completes a Shift tap that cycled the active selection's case: restores the pre-tap
     * [ShiftState] and clears double-tap Caps Lock arming so rapid taps keep cycling cleanly.
     * Returns `true` if [shiftState] changed and the keyboard layout should refresh.
     */
    fun onSelectionCaseCycled(): Boolean {
        val prev = shiftDownPrevState
        val oldState = shiftState
        shiftHeld = false
        shiftHoldUsed = false
        shiftDownFromCapsLock = false
        shiftDownPrevState = null
        lastShiftDownMs = Long.MIN_VALUE
        lastShiftReleaseMs = Long.MIN_VALUE
        if (prev != null) {
            shiftState = prev
            isAutoShifted = shiftDownPrevAutoShifted
            autoCapsSuppressedForCursor = shiftDownPrevAutoCapsSuppressed
        }
        return shiftState != oldState
    }

    /**
     * Finishes an active Shift touch (`ACTION_UP`, `ACTION_POINTER_UP`, or cancellation).
     * Returns `true` if [shiftState] changed and the keyboard layout should refresh.
     */
    fun onShiftReleased(cancelled: Boolean = false): Boolean {
        val now = clockMs()
        val wasHeld = shiftHeld
        val wasHoldUsed = shiftHoldUsed
        val downMs = lastShiftDownMs
        shiftHeld = false
        shiftHoldUsed = false
        shiftDownFromCapsLock = false
        shiftDownPrevState = null
        lastShiftDownMs = Long.MIN_VALUE

        if (cancelled || wasHoldUsed) {
            lastShiftReleaseMs = Long.MIN_VALUE
            if (wasHoldUsed && shiftState == ShiftState.SHIFTED) {
                shiftState = ShiftState.LOWER
                isAutoShifted = false
                return true
            }
            return false
        }

        val quickTap = wasHeld &&
            downMs != Long.MIN_VALUE &&
            (now - downMs) in 0L..Theme.DOUBLE_TAP_SHIFT_MAX_HOLD_MS
        lastShiftReleaseMs = if (quickTap && (shiftState == ShiftState.SHIFTED || autoCapsSuppressedForCursor)) {
            now
        } else {
            Long.MIN_VALUE
        }
        return false
    }

    fun onCharacterCommitted() {
        autoCapsSuppressedForCursor = false
        shiftDownFromCapsLock = false
        toolbarExpanded = false
        lastShiftReleaseMs = Long.MIN_VALUE
        if (shiftState == ShiftState.SHIFTED && !shiftHeld) {
            shiftState = ShiftState.LOWER
            isAutoShifted = false
        }
    }

    fun onTextModified() {
        autoCapsSuppressedForCursor = false
        toolbarExpanded = false
        lastShiftReleaseMs = Long.MIN_VALUE
    }

    fun onCursorMoved() {
        if (!shiftHeld) {
            autoCapsSuppressedForCursor = false
        }
    }

    fun applyAutoCaps(shouldCapitalize: Boolean) {
        if (shiftState == ShiftState.CAPS_LOCK || shiftHeld) return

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
        symbolsHeld = false
        symbolsHoldUsed = false
        toolbarExpanded = false
        lastShiftReleaseMs = Long.MIN_VALUE
        if (!isAutoShifted && !shiftHeld && shiftState == ShiftState.SHIFTED) {
            shiftState = ShiftState.LOWER
        }
    }

    /**
     * Switches from [KeyboardPage.LETTERS] to [KeyboardPage.SYMBOLS_1] while arming a temporary
     * hold session for 1-finger `#1?`-drag or two-hand chording.
     */
    fun onSymbolsHoldStarted(): Boolean {
        val fromLetters = page == KeyboardPage.LETTERS
        onSwitchPage(KeyboardPage.SYMBOLS_1)
        if (fromLetters) {
            symbolsHeld = true
            symbolsHoldUsed = false
        }
        return fromLetters
    }

    fun onSymbolsHoldActivated() {
        if (symbolsHeld) {
            symbolsHoldUsed = true
        }
    }

    /**
     * Finishes an active `#1?` touch (`ACTION_UP`, `ACTION_POINTER_UP`, or cancellation).
     * Returns `true` if [page] returned to [KeyboardPage.LETTERS] and the keyboard layout should refresh.
     */
    fun onSymbolsReleased(cancelled: Boolean = false): Boolean {
        val wasHeld = symbolsHeld
        val wasHoldUsed = symbolsHoldUsed
        symbolsHeld = false
        symbolsHoldUsed = false
        if (!wasHeld) return false
        if ((cancelled || wasHoldUsed) && (page == KeyboardPage.SYMBOLS_1 || page == KeyboardPage.SYMBOLS_2)) {
            onSwitchPage(KeyboardPage.LETTERS)
            return true
        }
        return false
    }

    fun onSwitchPage(target: KeyboardPage) {
        page = target
        toolbarExpanded = false
        lastShiftReleaseMs = Long.MIN_VALUE
        if (target != KeyboardPage.LETTERS) {
            val wasHoldUsed = shiftHoldUsed
            shiftHeld = false
            shiftHoldUsed = false
            shiftDownFromCapsLock = false
            lastShiftDownMs = Long.MIN_VALUE
            if (wasHoldUsed && shiftState == ShiftState.SHIFTED) {
                shiftState = ShiftState.LOWER
                isAutoShifted = false
            }
        }
        if (target != KeyboardPage.SYMBOLS_1 && target != KeyboardPage.SYMBOLS_2) {
            symbolsHeld = false
            symbolsHoldUsed = false
        }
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
