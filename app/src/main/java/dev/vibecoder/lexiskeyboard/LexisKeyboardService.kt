package dev.vibecoder.lexiskeyboard

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import androidx.annotation.RequiresApi

class LexisKeyboardService : InputMethodService(), KeyboardView.Listener {

    private val state = KeyboardState()
    private val clipboardController = ClipboardController()
    private val inlineAutofillController = InlineAutofillController()
    private val inputController = InputController()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val voiceInputController = VoiceInputController(
        onTextCommitted = {
            state.onCharacterCommitted()
            typingController.refreshProofreadAvailability(typingEditorAccessor)
            syncTypingAndTopBarUi()
            syncAutoCapsFromConnection(forceRefresh = true)
        },
    )
    private val geminiTextAssistant = GeminiTextAssistant()
    private var predictionEngine: PredictionEngine? = null
    private var serviceDestroyed: Boolean = false
    private var userUnlocked: Boolean = true
    private var preferenceListenerRegistered: Boolean = false
    private var templateListenerRegistered: Boolean = false
    private var userUnlockedReceiverRegistered: Boolean = false
    private lateinit var personalDictionary: PersonalDictionary
    private lateinit var templateStore: TemplateStore
    private lateinit var hapticEngine: HapticEngine
    private val typingController: TypingSessionController = TypingSessionController(
        getEngine = { predictionEngine },
        assistant = geminiTextAssistant,
        scheduleDelayed = { delayMs, task -> mainHandler.postDelayed(task, delayMs) },
        cancelScheduled = { task -> mainHandler.removeCallbacks(task) },
        onUiStateChanged = { syncTypingAndTopBarUi() },
    ).apply {
        apiKeyProvider = { KeyboardSettings.getGeminiApiKey(this@LexisKeyboardService) }
    }
    private var clipboardManager: ClipboardManager? = null
    private var transcriber: GeminiLiveTranscriber? = null
    private var imeRootView: ImeRootView? = null
    private var keyboardView: KeyboardView? = null
    private var inlineBarView: InlineAutofillBarView? = null
    private var pendingInflatedChips: List<InflatedInlineChip>? = null
    private var pendingEnterAfterVoiceStop: Boolean = false
    private var pendingStartVoiceAfterPermission: Boolean = false
    private var lastSelectionStart: Int = -1
    private var lastSelectionEnd: Int = -1

    private val quickPasteExpiryRunnable = Runnable {
        syncTopBarUi()
    }

    private val primaryClipChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
        syncFromSystemClipboard(isChangeEvent = true)
    }

    private val userUnlockedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_USER_UNLOCKED) {
                onUserUnlockedIfNeeded()
            }
        }
    }

    private val editorSink: VoiceInputController.EditorSink?
        get() {
            val ic = currentInputConnection ?: return null
            return object : VoiceInputController.EditorSink {
                override fun textBeforeCursor(maxChars: Int): CharSequence? =
                    ic.getTextBeforeCursor(maxChars, 0)

                override fun hasSelection(): Boolean =
                    !ic.getSelectedText(0).isNullOrEmpty()

                override fun setComposingText(text: String) {
                    ic.setComposingText(text, 1)
                }

                override fun commitText(text: String) {
                    ic.commitText(text, 1)
                }

                override fun finishComposingText() {
                    ic.finishComposingText()
                }

                override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
                    ic.deleteSurroundingText(beforeLength, afterLength)
                }

                override fun beginBatchEdit() {
                    ic.beginBatchEdit()
                }

                override fun endBatchEdit() {
                    ic.endBatchEdit()
                }
            }
        }

    private val typingEditorAccessor: TypingSessionController.EditorAccessor =
        object : TypingSessionController.EditorAccessor {
            override fun textBeforeCursor(maxChars: Int): CharSequence? =
                currentInputConnection?.getTextBeforeCursor(maxChars, 0)

            override fun textAfterCursor(maxChars: Int): CharSequence? =
                currentInputConnection?.getTextAfterCursor(maxChars, 0)

            override fun selectedText(): CharSequence? =
                currentInputConnection?.getSelectedText(0)

            override fun fullFieldText(): String? {
                val ic = currentInputConnection ?: return null
                val extracted = runCatching {
                    ic.getExtractedText(ExtractedTextRequest(), 0)
                }.getOrNull() ?: return null
                if (extracted.startOffset != 0) return null
                val text = extracted.text?.toString() ?: return null
                if (text.isEmpty() &&
                    (!ic.getTextBeforeCursor(1, 0).isNullOrEmpty() || !ic.getTextAfterCursor(1, 0).isNullOrEmpty())
                ) {
                    return null
                }
                return text
            }

            override fun setComposingText(text: String) {
                currentInputConnection?.setComposingText(text, 1)
            }

            override fun commitText(text: String) {
                currentInputConnection?.commitText(text, 1)
            }

            override fun finishComposingText() {
                currentInputConnection?.finishComposingText()
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
                currentInputConnection?.deleteSurroundingText(beforeLength, afterLength)
            }

            override fun replaceAllText(newText: String) {
                val ic = currentInputConnection ?: return
                ic.beginBatchEdit()
                ic.finishComposingText()
                if (!ic.getSelectedText(0).isNullOrEmpty()) {
                    ic.commitText("", 1)
                }
                val bLen = ic.getTextBeforeCursor(MAX_REPLACE_ALL_CHARS, 0)?.length ?: 0
                val aLen = ic.getTextAfterCursor(MAX_REPLACE_ALL_CHARS, 0)?.length ?: 0
                if (bLen > 0 || aLen > 0) {
                    ic.deleteSurroundingText(bLen, aLen)
                }
                ic.commitText(newText, 1)
                ic.endBatchEdit()
            }

            override fun setSelection(start: Int, end: Int): Boolean {
                val ok = currentInputConnection?.setSelection(start, end) == true
                if (ok) {
                    lastSelectionStart = start
                    lastSelectionEnd = end
                }
                return ok
            }

            override fun selectionRange(): Pair<Int, Int>? {
                val ic = currentInputConnection ?: return null
                val extracted = runCatching {
                    ic.getExtractedText(ExtractedTextRequest(), 0)
                }.getOrNull()
                if (extracted != null &&
                    extracted.selectionStart >= 0 &&
                    extracted.selectionEnd >= 0
                ) {
                    return (extracted.startOffset + extracted.selectionStart) to
                        (extracted.startOffset + extracted.selectionEnd)
                }
                return if (lastSelectionStart >= 0 && lastSelectionEnd >= 0) {
                    lastSelectionStart to lastSelectionEnd
                } else {
                    null
                }
            }

            override fun beginBatchEdit() {
                currentInputConnection?.beginBatchEdit()
            }

            override fun endBatchEdit() {
                currentInputConnection?.endBatchEdit()
            }
        }

    private val backspaceSwipeTarget: InputController.BackspaceSwipeTarget =
        object : InputController.BackspaceSwipeTarget {
            override fun selectedText(): CharSequence? =
                currentInputConnection?.getSelectedText(0)

            override fun textBeforeCursor(maxChars: Int): CharSequence? =
                currentInputConnection?.getTextBeforeCursor(maxChars, 0)

            override fun resolveCursorPosition(): Int {
                val ic = currentInputConnection ?: return -1
                val extracted = runCatching {
                    ic.getExtractedText(ExtractedTextRequest(), 0)
                }.getOrNull()
                if (extracted != null &&
                    extracted.selectionStart >= 0 &&
                    extracted.selectionStart == extracted.selectionEnd
                ) {
                    return extracted.startOffset + extracted.selectionEnd
                }
                return if (lastSelectionStart >= 0 && lastSelectionStart == lastSelectionEnd) {
                    lastSelectionEnd
                } else {
                    -1
                }
            }

            override fun setSelection(start: Int, end: Int): Boolean {
                val ok = currentInputConnection?.setSelection(start, end) == true
                if (ok) {
                    lastSelectionStart = start
                    lastSelectionEnd = end
                }
                return ok
            }

            override fun commitEmptyToDeleteSelection() {
                currentInputConnection?.commitText("", 1)
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
                currentInputConnection?.deleteSurroundingText(beforeLength, afterLength)
            }

            override fun beginBatchEdit() {
                currentInputConnection?.beginBatchEdit()
            }

            override fun endBatchEdit() {
                currentInputConnection?.endBatchEdit()
            }
        }

    private val spaceTrackpadTarget: InputController.SpaceTrackpadTarget =
        object : InputController.SpaceTrackpadTarget {
            override fun extractedTextSnapshot(): InputController.ExtractedSnapshot? {
                val ic = currentInputConnection ?: return null
                val extracted = runCatching {
                    ic.getExtractedText(ExtractedTextRequest(), 0)
                }.getOrNull() ?: return null
                val text = extracted.text?.toString() ?: return null
                return InputController.ExtractedSnapshot(
                    text = text,
                    selectionStart = extracted.selectionStart,
                    selectionEnd = extracted.selectionEnd,
                    startOffset = extracted.startOffset,
                )
            }

            override fun selectedText(): CharSequence? =
                currentInputConnection?.getSelectedText(0)

            override fun textBeforeCursor(maxChars: Int): CharSequence? =
                currentInputConnection?.getTextBeforeCursor(maxChars, 0)

            override fun textAfterCursor(maxChars: Int): CharSequence? =
                currentInputConnection?.getTextAfterCursor(maxChars, 0)

            override fun setSelection(start: Int, end: Int): Boolean {
                val ok = currentInputConnection?.setSelection(start, end) == true
                if (ok) {
                    lastSelectionStart = start
                    lastSelectionEnd = end
                }
                return ok
            }

            override fun sendDpadHorizontal(moveRight: Boolean, select: Boolean) {
                val ic = currentInputConnection ?: return
                val code = if (moveRight) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                val now = SystemClock.uptimeMillis()
                val meta = if (select) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
                ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta))
                ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta))
            }
        }

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            KeyboardSettings.KEY_AUTO_CAPITALIZATION -> {
                val enabled = KeyboardSettings.isAutoCapitalizationEnabled(this)
                state.setAutoCapitalizationEnabled(enabled)
                typingController.autoCapitalizationEnabled = enabled
                syncAutoCapsFromConnection(forceRefresh = true)
            }
            KeyboardSettings.KEY_VOICE_INPUT_ENABLED -> {
                val enabled = userUnlocked && KeyboardSettings.isVoiceInputEnabled(this)
                if (!enabled && state.voiceUiState.visible) {
                    abortVoiceSession(animatePanelTransition = false)
                }
                state.setVoiceInputEnabled(enabled)
                syncInlineStripState()
                keyboardView?.refreshLayout(animatePanelTransition = false)
            }
            KeyboardSettings.KEY_KEYBOARD_HEIGHT_PRESET -> {
                state.setHeightPreset(KeyboardSettings.getKeyboardHeightPreset(this))
                imeRootView?.requestLayout()
                inlineBarView?.requestLayout()
                keyboardView?.requestLayout()
                keyboardView?.refreshLayout()
            }
            KeyboardSettings.KEY_KEYBOARD_THEME_PRESET -> {
                applyThemePreset(KeyboardSettings.getKeyboardThemePreset(this))
            }
            KeyboardSettings.KEY_HAPTIC_FEEDBACK_PRESET -> {
                if (::hapticEngine.isInitialized) {
                    hapticEngine.preset = KeyboardSettings.getHapticFeedbackPreset(this)
                }
            }
            KeyboardSettings.KEY_SUGGESTIONS_ENABLED,
            KeyboardSettings.KEY_AUTOCORRECT_ENABLED,
            KeyboardSettings.KEY_RESTORE_RUSSIAN_YO,
            KeyboardSettings.KEY_DOUBLE_SPACE_PERIOD,
            KeyboardSettings.KEY_CLOUD_SUGGESTIONS_ENABLED,
            KeyboardSettings.KEY_AI_PROOFREAD_ENABLED,
            KeyboardSettings.KEY_GEMINI_API_KEY_ENC,
            -> {
                syncTypingSettingsFromPrefs()
                typingController.onPreferencesUpdated(typingEditorAccessor)
                syncTypingAndTopBarUi()
            }
        }
    }

    // Dispatched on mainHandler when the Settings editor mutates the shared PersonalDictionary; cancelled in onDestroy().
    private val refreshAfterDictEditRunnable = Runnable {
        if (!serviceDestroyed) {
            typingController.onPreferencesUpdated(typingEditorAccessor)
            syncTypingAndTopBarUi()
        }
    }

    private val personalDictionaryListener: (PersonalDictionary.ChangeSource) -> Unit = { source ->
        if (source == PersonalDictionary.ChangeSource.EDITOR && !serviceDestroyed) {
            mainHandler.removeCallbacks(refreshAfterDictEditRunnable)
            mainHandler.post(refreshAfterDictEditRunnable)
        }
    }

    private val templatePreferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == TemplateStore.KEY_TEMPLATES_JSON && ::templateStore.isInitialized) {
            templateStore.reloadFromStorage()
            keyboardView?.invalidate()
        }
    }

    override fun onCreate() {
        super.onCreate()
        serviceDestroyed = false
        userUnlocked = KeyboardSettings.isUserUnlocked(this)
        personalDictionary = PersonalDictionary.shared(this)
        personalDictionary.addListener(personalDictionaryListener)
        templateStore = TemplateStore.create(this)
        hapticEngine = HapticEngine.create(this, KeyboardSettings.getHapticFeedbackPreset(this))
        typingController.userUnlocked = userUnlocked
        syncTypingSettingsFromPrefs()
        startPredictionEngineLoader()

        state.setAutoCapitalizationEnabled(KeyboardSettings.isAutoCapitalizationEnabled(this))
        state.setVoiceInputEnabled(userUnlocked && KeyboardSettings.isVoiceInputEnabled(this))
        state.setTemplatesAvailable(userUnlocked)
        state.setHeightPreset(KeyboardSettings.getKeyboardHeightPreset(this))
        state.setThemePreset(KeyboardSettings.getKeyboardThemePreset(this))
        preferenceListenerRegistered = KeyboardSettings.registerListener(this, preferenceListener)
        templateListenerRegistered = TemplateStore.registerListener(this, templatePreferenceListener)
        if (!userUnlocked) {
            registerUserUnlockedReceiver()
            if (KeyboardSettings.isUserUnlocked(this)) {
                onUserUnlockedIfNeeded()
            }
        }

        clipboardManager = runCatching { getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager }
            .getOrNull()
            ?.also { cm ->
                runCatching { cm.addPrimaryClipChangedListener(primaryClipChangedListener) }
            }
        syncFromSystemClipboard(isChangeEvent = false)

        transcriber = GeminiLiveTranscriber(
            context = this,
            callbacks = object : GeminiLiveTranscriber.Callbacks {
                override fun onPhaseChanged(phase: VoicePhase, errorKind: VoiceErrorKind?) {
                    if (!state.voiceUiState.visible) return
                    if (phase == VoicePhase.ERROR) {
                        pendingEnterAfterVoiceStop = false
                        voiceInputController.endSession(editorSink)
                    }
                    state.updateVoiceUiState(
                        visible = true,
                        phase = phase,
                        amplitude = if (phase == VoicePhase.ERROR) 0f else state.voiceUiState.amplitude,
                        errorKind = errorKind,
                    )
                    keyboardView?.onVoiceUiUpdated()
                }

                override fun onAmplitudeChanged(amplitude: Float) {
                    if (!state.voiceUiState.visible) return
                    state.updateVoiceUiState(amplitude = amplitude)
                    keyboardView?.onVoiceUiUpdated()
                }

                override fun onInterimTranscript(text: String) {
                    if (!state.voiceUiState.visible) return
                    voiceInputController.onInterimTranscript(editorSink, text)
                }

                override fun onFinalTranscript(text: String) {
                    if (!state.voiceUiState.visible) return
                    voiceInputController.onFinalTranscript(editorSink, text)
                }

                override fun onSessionFinished() {
                    val runEnter = pendingEnterAfterVoiceStop
                    pendingEnterAfterVoiceStop = false
                    voiceInputController.endSession(editorSink)
                    state.hideVoicePanel()
                    keyboardView?.resetTouchState()
                    keyboardView?.refreshLayout()
                    syncInlineStripState()
                    if (runEnter) {
                        onEnter()
                    }
                }
            },
        )

        MicPermissionActivity.onPermissionGranted = {
            if (isInputViewShown && state.isVoiceInputAvailable) {
                onStartVoiceInput()
            } else if (state.isVoiceInputAvailable) {
                pendingStartVoiceAfterPermission = true
            }
        }
    }

    override fun onDestroy() {
        serviceDestroyed = true
        mainHandler.removeCallbacks(quickPasteExpiryRunnable)
        mainHandler.removeCallbacks(refreshAfterDictEditRunnable)
        if (::personalDictionary.isInitialized) {
            personalDictionary.removeListener(personalDictionaryListener)
        }
        inputController.resetSwipeState()
        inputController.finishSpaceTrackpad()
        geminiTextAssistant.cancelAll()
        typingController.onFinishInput()
        clearInlineAutofill()
        inlineBarView = null
        imeRootView = null
        keyboardView = null
        clipboardManager?.let { cm ->
            runCatching { cm.removePrimaryClipChangedListener(primaryClipChangedListener) }
        }
        clipboardManager = null
        MicPermissionActivity.onPermissionGranted = null
        unregisterUserUnlockedReceiver()
        if (preferenceListenerRegistered) {
            KeyboardSettings.unregisterListener(this, preferenceListener)
            preferenceListenerRegistered = false
        }
        if (templateListenerRegistered) {
            TemplateStore.unregisterListener(this, templatePreferenceListener)
            templateListenerRegistered = false
        }
        transcriber?.shutdown()
        transcriber = null
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        styleNavigationBar()
        val kv = KeyboardView(
            context = this,
            state = state,
            clipboardController = clipboardController,
            inlineAutofillController = inlineAutofillController,
            listener = this,
            templateStore = templateStore,
            hapticEngine = hapticEngine,
        )
        val bar = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            InlineAutofillBarView(
                context = this,
                state = state,
                clipboardController = clipboardController,
                inlineAutofillController = inlineAutofillController,
                onQuickPasteTapped = { onQuickPasteTapped() },
                onChipTapHaptic = { hapticEngine.perform(HapticEvent.MODIFIER_TAP) },
            )
        } else {
            null
        }
        kv.onPopupShowingChanged = { showing ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                bar?.setPopupShowing(showing)
            }
        }
        kv.onVoiceTransitionActiveChanged = { active ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                bar?.setVoiceTransitionActive(active)
            }
        }
        keyboardView = kv
        inlineBarView = bar
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && bar != null) {
            val pending = pendingInflatedChips
            pendingInflatedChips = null
            if (!pending.isNullOrEmpty() && inlineAutofillController.hasSuggestions) {
                bar.setSuggestions(pending, kv.isPopupShowing)
            }
        }
        return ImeRootView(this, state, kv, bar).also { imeRootView = it }
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        if (!restarting) {
            clearInlineAutofill()
        }
    }

    override fun onStartInputView(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(editorInfo, restarting)
        styleNavigationBar()
        inputController.resetSwipeState()
        inputController.finishSpaceTrackpad()
        lastSelectionStart = editorInfo?.initialSelStart ?: -1
        lastSelectionEnd = editorInfo?.initialSelEnd ?: -1
        if (!userUnlocked && KeyboardSettings.isUserUnlocked(this)) {
            onUserUnlockedIfNeeded()
        }
        if (state.voiceUiState.visible) {
            abortVoiceSession(animatePanelTransition = false)
        }
        val inType = editorInfo?.inputType ?: 0
        val imeOpts = editorInfo?.imeOptions ?: 0
        val prevPreset = state.heightPreset
        val nextPreset = KeyboardSettings.getKeyboardHeightPreset(this)
        state.setHeightPreset(nextPreset)
        applyThemePreset(KeyboardSettings.getKeyboardThemePreset(this))
        if (::hapticEngine.isInitialized) {
            hapticEngine.preset = KeyboardSettings.getHapticFeedbackPreset(this)
        }
        state.setAutoCapitalizationEnabled(KeyboardSettings.isAutoCapitalizationEnabled(this))
        state.setVoiceInputEnabled(userUnlocked && KeyboardSettings.isVoiceInputEnabled(this))
        state.setTemplatesAvailable(userUnlocked)
        if (userUnlocked && ::templateStore.isInitialized) {
            templateStore.reloadFromStorage()
        }
        if (prevPreset != nextPreset) {
            imeRootView?.requestLayout()
            keyboardView?.requestLayout()
        }
        typingController.userUnlocked = userUnlocked
        syncTypingSettingsFromPrefs()
        state.onStartInput(
            inputType = inType,
            imeOptions = imeOpts,
        )
        typingController.onStartInput(
            inputType = inType,
            imeOptions = imeOpts,
            language = state.language,
            page = state.page,
            editor = typingEditorAccessor,
        )
        syncFromSystemClipboard(isChangeEvent = false)
        syncAutoCapsFromConnection(forceRefresh = false)
        keyboardView?.resetTouchState()
        if (pendingStartVoiceAfterPermission) {
            pendingStartVoiceAfterPermission = false
            if (state.isVoiceInputAvailable) {
                onStartVoiceInput()
            }
        }
        syncTypingAndTopBarUi()
        keyboardView?.refreshLayout(animatePanelTransition = false)
        scheduleQuickPasteExpiryIfNeeded()
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(
            oldSelStart,
            oldSelEnd,
            newSelStart,
            newSelEnd,
            candidatesStart,
            candidatesEnd,
        )
        if (inputController.isBackspaceSwipeActive) {
            return
        }
        if (inputController.isSpaceTrackpadActive) {
            lastSelectionStart = newSelStart
            lastSelectionEnd = newSelEnd
            if (oldSelStart != newSelStart || oldSelEnd != newSelEnd) {
                state.onCursorMoved()
            }
            return
        }
        lastSelectionStart = newSelStart
        lastSelectionEnd = newSelEnd
        voiceInputController.onExternalCursorResetIfNoComposing(candidatesStart, candidatesEnd)
        val wasInternalEcho = if (!voiceInputController.hasActiveComposing) {
            typingController.onSelectionUpdated(
                oldSelStart = oldSelStart,
                oldSelEnd = oldSelEnd,
                newSelStart = newSelStart,
                newSelEnd = newSelEnd,
                candidatesStart = candidatesStart,
                candidatesEnd = candidatesEnd,
                editor = typingEditorAccessor,
            )
        } else {
            false
        }
        if (!wasInternalEcho && (oldSelStart != newSelStart || oldSelEnd != newSelEnd)) {
            state.onCursorMoved()
        }
        if (!wasInternalEcho && !voiceInputController.hasActiveComposing && !typingController.hasActiveComposing) {
            syncAutoCapsFromConnection(forceRefresh = true)
        }
        if (state.hasActiveSelection != hasNonEmptySelection()) {
            syncTypingAndTopBarUi()
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        mainHandler.removeCallbacks(quickPasteExpiryRunnable)
        if (inputController.isBackspaceSwipeActive) {
            inputController.finishBackspaceSwipe(backspaceSwipeTarget, commit = false)
        }
        if (inputController.isSpaceTrackpadActive) {
            inputController.finishSpaceTrackpad()
        }
        lastSelectionStart = -1
        lastSelectionEnd = -1
        if (state.voiceUiState.visible) {
            abortVoiceSession(animatePanelTransition = false)
        }
        typingController.finalizeActiveComposingIfAny(typingEditorAccessor)
        typingController.onFinishInput()
        state.hideClipboardPanel()
        state.hideTemplatesPanel()
        keyboardView?.resetTouchState()
        keyboardView?.snapPanelTransition()
        syncTypingAndTopBarUi()
    }

    override fun onFinishInput() {
        super.onFinishInput()
        typingController.onFinishInput()
        clearInlineAutofill()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        val totalWidthPx = (imeRootView?.width?.takeIf { it > 0 }
            ?: resources.displayMetrics.widthPixels).toFloat()
        val density = resources.displayMetrics.density
        val metrics = Theme.resolveMetrics(this, state.heightPreset)
        val strip = LayoutEngine.computeTopBarAutofillStrip(
            totalWidthPx = totalWidthPx,
            density = density,
            metrics = metrics,
        )
        return InlineAutofillController.buildInlineSuggestionsRequest(
            context = this,
            uiExtras = uiExtras,
            centerStripWidthPx = strip.width,
            density = density,
            pillHeightDp = metrics.topBarPillHeightDp,
            themePreset = state.themePreset,
        )
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        val suggestions = response.inlineSuggestions
        if (suggestions.isEmpty()) {
            clearInlineAutofill()
            return true
        }

        val count = suggestions.size.coerceAtMost(InlineAutofillController.MAX_SUGGESTION_COUNT)
        val gen = inlineAutofillController.nextGeneration()
        val results = arrayOfNulls<InflatedInlineChip>(count)
        var remaining = count

        fun onOneCompleted() {
            remaining -= 1
            if (remaining > 0 || gen != inlineAutofillController.generationId) return
            val chips = results.filterNotNull()
            if (!inlineAutofillController.onSuggestionsReady(gen, chips.size)) return
            val bar = inlineBarView
            if (bar != null) {
                pendingInflatedChips = null
                bar.setSuggestions(chips, keyboardView?.isPopupShowing == true)
            } else {
                pendingInflatedChips = chips.takeIf { it.isNotEmpty() }
            }
            keyboardView?.onTypingUiChanged()
        }

        for (index in 0 until count) {
            val suggestion = suggestions[index]
            val minHeightPx = suggestion.info.inlinePresentationSpec.minSize.height
            val targetSize = Size(ViewGroup.LayoutParams.WRAP_CONTENT, minHeightPx)
            runCatching {
                suggestion.inflate(this, targetSize, mainExecutor) { view ->
                    if (gen != inlineAutofillController.generationId) return@inflate
                    if (view != null) {
                        results[index] = InflatedInlineChip(
                            view = view,
                            isPinned = suggestion.info.isPinned,
                        )
                    }
                    onOneCompleted()
                }
            }.onFailure {
                onOneCompleted()
            }
        }
        return true
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        imeRootView?.requestLayout()
        syncInlineStripState()
        keyboardView?.requestLayout()
        keyboardView?.refreshLayout(animatePanelTransition = false)
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onToggleToolbarExpanded() {
        state.toggleToolbarExpanded(hasInlineAutofill = inlineAutofillController.hasSuggestions)
        syncInlineStripState()
        keyboardView?.onTypingUiChanged()
    }

    override fun onCollapseToolbar() {
        if (!state.toolbarExpanded) return
        state.collapseToolbar()
        syncInlineStripState()
        keyboardView?.onTypingUiChanged()
    }

    override fun onAddWordToDictionary() {
        state.collapseToolbar()
        val committed = typingController.onAddCurrentWordToDictionary(
            editor = typingEditorAccessor,
            shouldCapitalizeNextEvaluator = { suffix -> evaluateAutoCapsForUpcomingCommit(suffix) },
        )
        if (committed != null) {
            updateAutoCapsAfterCommittedSuffix(committed)
        }
        syncTypingAndTopBarUi()
    }

    override fun onTopBarLeftActionTapped() {
        state.collapseToolbar()
        val handledByAi = typingController.onTopLeftAiOrSettingsTapped(typingEditorAccessor)
        if (handledByAi) {
            syncTypingAndTopBarUi()
            syncAutoCapsFromConnection(forceRefresh = true)
        } else {
            keyboardView?.onTypingUiChanged()
        }
    }

    override fun onAiTranslateSelected(target: AiTranslateTarget) {
        state.collapseToolbar()
        if (typingController.onAiTranslateRequested(typingEditorAccessor, target)) {
            syncTypingAndTopBarUi()
        } else {
            keyboardView?.onTypingUiChanged()
        }
    }

    override fun onSelectionCopyTapped() {
        if (state.isPasswordField) return
        state.collapseToolbar()
        typingController.cancelPendingAi(typingEditorAccessor)
        val ic = currentInputConnection ?: return
        val handled = runCatching { ic.performContextMenuAction(android.R.id.copy) }.getOrDefault(false)
        if (!handled) {
            val selected = ic.getSelectedText(0)?.toString()
            if (!selected.isNullOrEmpty()) {
                writePlainTextToClipboard(selected)
            }
        }
        syncTypingAndTopBarUi()
    }

    override fun onSelectionCutTapped() {
        if (state.isPasswordField) return
        state.collapseToolbar()
        typingController.onEnterOrExternalInsertion(typingEditorAccessor, finalizeFirst = false)
        val ic = currentInputConnection ?: return
        val handled = runCatching { ic.performContextMenuAction(android.R.id.cut) }.getOrDefault(false)
        if (!handled) {
            val selected = ic.getSelectedText(0)?.toString()
            if (!selected.isNullOrEmpty()) {
                writePlainTextToClipboard(selected)
                ic.beginBatchEdit()
                ic.commitText("", 1)
                ic.endBatchEdit()
                lastSelectionStart = -1
                lastSelectionEnd = -1
            }
        }
        state.onTextModified()
        typingController.refreshProofreadAvailability(typingEditorAccessor)
        syncTypingAndTopBarUi()
        syncAutoCapsFromConnection(forceRefresh = true)
    }

    private fun writePlainTextToClipboard(text: String) {
        val cm = clipboardManager ?: runCatching {
            getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
        }.getOrNull()?.also { clipboardManager = it } ?: return
        runCatching { cm.setPrimaryClip(ClipData.newPlainText("", text)) }
    }

    override fun onSuggestionTapped(index: Int) {
        val editor = typingEditorAccessor
        val committed = typingController.onSuggestionSlotTapped(
            slotIndex = index,
            editor = editor,
            shouldCapitalizeNextEvaluator = { suffix -> evaluateAutoCapsForUpcomingCommit(suffix) },
        )
        if (committed != null) {
            updateAutoCapsAfterCommittedSuffix(committed)
        }
        syncTypingAndTopBarUi()
    }

    override fun onOpenSettings() {
        state.collapseToolbar()
        if (!userUnlocked && !KeyboardSettings.isUserUnlocked(this)) {
            keyboardView?.onTypingUiChanged()
            return
        }
        if (state.voiceUiState.visible) {
            abortVoiceSession(animatePanelTransition = false)
        }
        typingController.finalizeActiveComposingIfAny(typingEditorAccessor)
        typingController.cancelPendingAi(typingEditorAccessor)
        state.hideClipboardPanel()
        state.hideTemplatesPanel()
        keyboardView?.resetTouchState()
        syncTypingAndTopBarUi()
        keyboardView?.refreshLayout(animatePanelTransition = false)
        runCatching {
            startActivity(
                Intent(this, SettingsActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                },
            )
        }
    }

    override fun onQuickPasteTapped() {
        val text = readCurrentSystemClipText()
        clipboardController.consumeQuickPaste()
        mainHandler.removeCallbacks(quickPasteExpiryRunnable)
        if (!text.isNullOrEmpty()) {
            typingController.onEnterOrExternalInsertion(typingEditorAccessor, finalizeFirst = true)
            commitDirectTextAndUpdateAutoCaps(text)
            typingController.refreshProofreadAvailability(typingEditorAccessor)
        }
        syncTypingAndTopBarUi()
    }

    override fun onToggleClipboardPanel() {
        state.collapseToolbar()
        if (!state.clipboardPanelVisible) {
            syncFromSystemClipboard(isChangeEvent = false)
        }
        state.toggleClipboardPanel()
        keyboardView?.resetTouchState()
        syncInlineStripState()
        keyboardView?.refreshLayout()
    }

    override fun onClipboardEntryTapped(entry: ClipboardEntry) {
        clipboardController.onHistoryEntryPasted(entry.text)
        if (!clipboardController.isQuickPasteVisible()) {
            mainHandler.removeCallbacks(quickPasteExpiryRunnable)
        }
        state.hideClipboardPanel()
        typingController.onEnterOrExternalInsertion(typingEditorAccessor, finalizeFirst = true)
        commitDirectTextAndUpdateAutoCaps(entry.text)
        typingController.refreshProofreadAvailability(typingEditorAccessor)
        keyboardView?.resetTouchState()
        syncTypingAndTopBarUi()
        keyboardView?.refreshLayout()
    }

    override fun onClipboardEntryDeleted(entryId: Long) {
        if (clipboardController.removeEntry(entryId)) {
            if (!clipboardController.isQuickPasteVisible()) {
                mainHandler.removeCallbacks(quickPasteExpiryRunnable)
            }
            syncTopBarUi()
        }
    }

    override fun onClipboardClearAll() {
        clipboardController.clearHistory()
        mainHandler.removeCallbacks(quickPasteExpiryRunnable)
        syncTopBarUi()
    }

    override fun onToggleTemplatesPanel() {
        state.collapseToolbar()
        if (!userUnlocked && !KeyboardSettings.isUserUnlocked(this)) {
            keyboardView?.onTypingUiChanged()
            return
        }
        if (!state.templatesPanelVisible && ::templateStore.isInitialized) {
            templateStore.reloadFromStorage()
        }
        state.toggleTemplatesPanel()
        keyboardView?.resetTouchState()
        syncInlineStripState()
        keyboardView?.refreshLayout()
    }

    override fun onTemplateEntryTapped(entry: TemplateEntry) {
        state.hideTemplatesPanel()
        typingController.onEnterOrExternalInsertion(typingEditorAccessor, finalizeFirst = true)
        commitDirectTextAndUpdateAutoCaps(entry.text)
        typingController.refreshProofreadAvailability(typingEditorAccessor)
        keyboardView?.resetTouchState()
        syncTypingAndTopBarUi()
        keyboardView?.refreshLayout()
    }

    override fun onOpenTemplatesManager() {
        state.collapseToolbar()
        if (!userUnlocked && !KeyboardSettings.isUserUnlocked(this)) {
            keyboardView?.onTypingUiChanged()
            return
        }
        if (state.voiceUiState.visible) {
            abortVoiceSession(animatePanelTransition = false)
        }
        typingController.finalizeActiveComposingIfAny(typingEditorAccessor)
        typingController.cancelPendingAi(typingEditorAccessor)
        state.hideClipboardPanel()
        state.hideTemplatesPanel()
        keyboardView?.resetTouchState()
        syncTypingAndTopBarUi()
        keyboardView?.refreshLayout(animatePanelTransition = false)
        val fromExternalHost = currentInputEditorInfo?.packageName != packageName
        val launchFlags = if (fromExternalHost) {
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        } else {
            Intent.FLAG_ACTIVITY_NEW_TASK
        }
        runCatching {
            startActivity(
                Intent(this, SettingsActivity::class.java).apply {
                    addFlags(launchFlags)
                    putExtra(SettingsActivity.EXTRA_OPEN_TEMPLATES, true)
                },
            )
        }
    }

    override fun onStartVoiceInput() {
        state.collapseToolbar()
        if (!userUnlocked && !KeyboardSettings.isUserUnlocked(this)) {
            keyboardView?.onTypingUiChanged()
            return
        }
        if (!state.isVoiceInputAvailable) return
        typingController.onEnterOrExternalInsertion(typingEditorAccessor, finalizeFirst = true)
        syncTypingAndTopBarUi()

        val apiKey = KeyboardSettings.getGeminiApiKey(this)
        if (apiKey.isBlank()) {
            runCatching {
                startActivity(
                    Intent(this, SettingsActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        putExtra(SettingsActivity.EXTRA_FOCUS_API_KEY, true)
                    },
                )
            }
            return
        }

        if (!KeyboardSettings.hasMicPermission(this)) {
            runCatching {
                startActivity(
                    Intent(this, MicPermissionActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                )
            }
            return
        }

        pendingEnterAfterVoiceStop = false
        val transcriptionMode = KeyboardSettings.getVoiceTranscriptionMode(this)
        voiceInputController.startSession(transcriptionMode)
        state.updateVoiceUiState(
            visible = true,
            phase = VoicePhase.CONNECTING,
            amplitude = 0f,
            errorKind = null,
        )
        syncInlineStripState()
        keyboardView?.onVoiceUiUpdated()
        transcriber?.start(
            apiKey = apiKey,
            mode = transcriptionMode,
            primaryLanguage = state.language,
        )
    }

    override fun onVoiceMicTapped() {
        val phase = state.voiceUiState.phase
        if (phase == VoicePhase.ERROR) {
            onStartVoiceInput()
        } else {
            transcriber?.stop(flush = true)
        }
    }

    override fun onVoiceCloseTapped() {
        pendingEnterAfterVoiceStop = false
        val phase = state.voiceUiState.phase
        if (phase == VoicePhase.ERROR || phase == VoicePhase.IDLE) {
            abortVoiceSession()
            keyboardView?.refreshLayout()
        } else {
            transcriber?.stop(flush = true)
        }
    }

    override fun onVoiceEnterTapped() {
        val phase = state.voiceUiState.phase
        if (phase == VoicePhase.ERROR || phase == VoicePhase.IDLE) {
            abortVoiceSession()
            keyboardView?.refreshLayout()
            onEnter()
        } else {
            pendingEnterAfterVoiceStop = true
            transcriber?.stop(flush = true)
        }
    }

    private fun abortVoiceSession(animatePanelTransition: Boolean = true) {
        pendingEnterAfterVoiceStop = false
        transcriber?.stop(flush = false)
        voiceInputController.endSession(editorSink)
        state.hideVoicePanel()
        keyboardView?.onVoiceUiUpdated(animatePanelTransition = animatePanelTransition)
        syncInlineStripState()
    }

    override fun onKeyAction(
        action: KeyAction,
        touchXPx: Float,
        touchYPx: Float,
        viewWidthPx: Float,
        density: Float,
        viewHeightPx: Float,
        topBarHeightPx: Float,
    ) {
        state.collapseToolbar()
        when (action) {
            is KeyAction.CommitText -> handleKeyCommitText(
                text = action.text,
                touchXPx = touchXPx,
                touchYPx = touchYPx,
                viewWidthPx = viewWidthPx,
                density = density,
                viewHeightPx = viewHeightPx,
                topBarHeightPx = topBarHeightPx,
            )
            KeyAction.Space -> handleSpaceKey()
            KeyAction.Backspace -> onBackspace()
            KeyAction.Enter -> onEnter()
            KeyAction.Shift -> {
                state.onShiftPressed()
                keyboardView?.refreshLayout()
            }
            KeyAction.ToggleLanguage -> {
                state.onToggleLanguage()
                typingController.onLanguageOrPageChanged(
                    language = state.language,
                    page = state.page,
                    editor = typingEditorAccessor,
                    finalizeComposing = true,
                )
                syncAutoCapsFromConnection(forceRefresh = false)
                syncTypingAndTopBarUi()
                keyboardView?.refreshLayout()
            }
            KeyAction.SwitchToSymbols1 -> switchPage(KeyboardPage.SYMBOLS_1, finalizeComposing = false, syncCaps = false)
            KeyAction.SwitchToSymbols2 -> switchPage(KeyboardPage.SYMBOLS_2, finalizeComposing = false, syncCaps = false)
            KeyAction.SwitchToLetters -> switchPage(KeyboardPage.LETTERS, finalizeComposing = false, syncCaps = true)
            KeyAction.SwitchToNumpad -> switchPage(KeyboardPage.NUMPAD, finalizeComposing = true, syncCaps = false)
        }
    }

    override fun onShiftHoldActivated(): Boolean {
        val changed = state.onShiftHoldActivated()
        if (changed) {
            keyboardView?.refreshLayout()
        }
        return changed
    }

    override fun onShiftReleased(cancelled: Boolean, allowSelectionCaseCycle: Boolean) {
        if (allowSelectionCaseCycle &&
            state.canCycleSelectionOnShiftRelease(cancelled = cancelled) &&
            cycleActiveSelectionCase()
        ) {
            if (state.onSelectionCaseCycled()) {
                keyboardView?.refreshLayout()
            }
            syncTypingAndTopBarUi()
            return
        }
        if (state.onShiftReleased(cancelled = cancelled)) {
            keyboardView?.refreshLayout()
            if (!cancelled && !inputController.isSpaceTrackpadActive) {
                syncAutoCapsFromConnection(forceRefresh = true)
            }
        }
    }

    private fun cycleActiveSelectionCase(): Boolean {
        if (state.isPasswordField) return false
        val ic = currentInputConnection ?: return false
        val selected = ic.getSelectedText(0)?.toString() ?: return false
        val transformed = InputController.cycleSelectionCase(selected) ?: return false
        val range = typingEditorAccessor.selectionRange() ?: return false
        val selStart = minOf(range.first, range.second)
        val selEnd = maxOf(range.first, range.second)
        if (selStart < 0 || selEnd - selStart != selected.length) return false

        typingController.onEnterOrExternalInsertion(typingEditorAccessor, finalizeFirst = false)
        ic.beginBatchEdit()
        ic.finishComposingText()
        ic.commitText(transformed, 1)
        val reselected = ic.setSelection(selStart, selStart + transformed.length)
        ic.endBatchEdit()
        if (reselected) {
            lastSelectionStart = selStart
            lastSelectionEnd = selStart + transformed.length
        } else {
            lastSelectionStart = selStart + transformed.length
            lastSelectionEnd = selStart + transformed.length
        }
        typingController.refreshProofreadAvailability(typingEditorAccessor)
        return true
    }

    override fun onSymbolsHoldStarted(): Boolean {
        val started = state.onSymbolsHoldStarted()
        completePageSwitch(finalizeComposing = false, syncCaps = false)
        return started
    }

    override fun onSymbolsHoldActivated() {
        state.onSymbolsHoldActivated()
    }

    override fun onSymbolsReleased(cancelled: Boolean) {
        if (state.onSymbolsReleased(cancelled = cancelled)) {
            completePageSwitch(finalizeComposing = false, syncCaps = true)
        }
    }

    private fun switchPage(
        page: KeyboardPage,
        finalizeComposing: Boolean,
        syncCaps: Boolean,
    ) {
        state.onSwitchPage(page)
        completePageSwitch(finalizeComposing = finalizeComposing, syncCaps = syncCaps)
    }

    private fun completePageSwitch(
        finalizeComposing: Boolean,
        syncCaps: Boolean,
    ) {
        typingController.onLanguageOrPageChanged(
            language = state.language,
            page = state.page,
            editor = typingEditorAccessor,
            finalizeComposing = finalizeComposing,
        )
        if (syncCaps) {
            syncAutoCapsFromConnection(forceRefresh = false)
        }
        syncTypingAndTopBarUi()
        keyboardView?.refreshLayout()
    }

    override fun onCommitText(text: String) {
        handleKeyCommitText(
            text = text,
            touchXPx = -1f,
            touchYPx = -1f,
            viewWidthPx = 0f,
            density = 1f,
            viewHeightPx = 0f,
            topBarHeightPx = 0f,
        )
    }

    private fun handleKeyCommitText(
        text: String,
        touchXPx: Float,
        touchYPx: Float,
        viewWidthPx: Float,
        density: Float,
        viewHeightPx: Float,
        topBarHeightPx: Float,
    ) {
        val committed = typingController.onTextKeyCommitted(
            text = text,
            editor = typingEditorAccessor,
            touchXPx = touchXPx,
            touchYPx = touchYPx,
            viewWidthPx = viewWidthPx,
            density = density,
            viewHeightPx = viewHeightPx,
            topBarHeightPx = topBarHeightPx,
        )
        updateAutoCapsAfterCommittedSuffix(committed)
        syncTypingAndTopBarUi()
    }

    private fun handleSpaceKey() {
        val committed = typingController.onSpacePressed(
            editor = typingEditorAccessor,
            shouldCapitalizeNextEvaluator = { suffix -> evaluateAutoCapsForUpcomingCommit(suffix) },
        )
        updateAutoCapsAfterCommittedSuffix(committed)
        syncTypingAndTopBarUi()
    }

    private fun commitDirectTextAndUpdateAutoCaps(text: String) {
        currentInputConnection?.commitText(text, 1)
        updateAutoCapsAfterCommittedSuffix(text)
    }

    private fun shouldCapitalizeAfterCommit(
        committedSuffix: String,
        allowCursorCapsFallback: Boolean,
    ): Boolean {
        val effectiveModes = AutoCapitalizer.effectiveCapsMode(state.inputType)
        if (!state.autoCapitalizationEnabled || effectiveModes == 0 || state.page == KeyboardPage.NUMPAD) {
            return false
        }
        if ((effectiveModes and AutoCapitalizer.TYPE_TEXT_FLAG_CAP_CHARACTERS) != 0) return true
        if (committedSuffix.endsWith("\n")) return true
        if (!AutoCapitalizer.mayTriggerBoundaryAfterCommit(committedSuffix)) return false
        val ic = currentInputConnection ?: return false
        val beforeNow = ic.getTextBeforeCursor(AutoCapitalizer.MAX_LOOKBACK_CHARS, 0)
        return if (beforeNow != null) {
            evaluatePrefix(
                text = beforeNow,
                truncated = beforeNow.length >= AutoCapitalizer.MAX_LOOKBACK_CHARS,
                effectiveModes = effectiveModes,
            )
        } else if (allowCursorCapsFallback) {
            ic.getCursorCapsMode(effectiveModes) != 0
        } else {
            false
        }
    }

    private fun evaluateAutoCapsForUpcomingCommit(committedSuffix: String): Boolean =
        shouldCapitalizeAfterCommit(committedSuffix, allowCursorCapsFallback = false)

    private fun updateAutoCapsAfterCommittedSuffix(text: String) {
        val prevShift = state.shiftState
        state.onCharacterCommitted()
        val shouldCap = shouldCapitalizeAfterCommit(text, allowCursorCapsFallback = true)
        state.applyAutoCaps(shouldCap)
        if (state.shiftState != prevShift) {
            keyboardView?.refreshLayout()
        }
    }

    override fun onBackspace(graphemeCount: Int, isRepeat: Boolean): Boolean {
        if (voiceInputController.hasActiveComposing) {
            voiceInputController.flushPendingComposing(editorSink)
        }
        if (state.voiceUiState.visible) {
            voiceInputController.onEditorEdited()
        }
        if (!isRepeat && graphemeCount == 1) {
            if (typingController.onBackspacePressed(typingEditorAccessor)) {
                state.onTextModified()
                syncTypingAndTopBarUi()
                syncAutoCapsFromConnection(forceRefresh = true)
                return true
            }
            val predictedPrefix = inputController.deleteBackward(currentInputConnection, graphemeCount = 1)
            typingController.onAfterNormalBackspace(typingEditorAccessor, isRepeat = false)
            state.onTextModified()
            syncTypingAndTopBarUi()
            if (predictedPrefix != null) {
                applyAutoCapsFromPrefix(predictedPrefix.text, predictedPrefix.truncated, forceRefresh = true)
            } else {
                syncAutoCapsFromConnection(forceRefresh = true)
            }
            return predictedPrefix?.deleted == true
        }

        val remaining = typingController.onBackspaceRepeat(typingEditorAccessor, graphemeCount)
        val deletedComposing = remaining < graphemeCount
        val predictedPrefix = if (remaining > 0) {
            inputController.deleteBackward(currentInputConnection, graphemeCount = remaining)
        } else {
            null
        }
        if (remaining > 0) {
            typingController.onAfterNormalBackspace(typingEditorAccessor, isRepeat = true)
        }
        state.onTextModified()
        syncTypingAndTopBarUi()
        if (predictedPrefix != null) {
            applyAutoCapsFromPrefix(predictedPrefix.text, predictedPrefix.truncated, forceRefresh = true)
        } else {
            syncAutoCapsFromConnection(forceRefresh = true)
        }
        return deletedComposing || predictedPrefix?.deleted == true
    }

    override fun onBackspaceSwipeStart(): Int {
        state.collapseToolbar()
        if (voiceInputController.hasActiveComposing) {
            voiceInputController.flushPendingComposing(editorSink)
        }
        typingController.onEnterOrExternalInsertion(typingEditorAccessor, finalizeFirst = true)
        syncTypingAndTopBarUi()
        return inputController.startBackspaceSwipe(backspaceSwipeTarget)
    }

    override fun onBackspaceSwipeUpdate(step: Int): Boolean =
        inputController.updateBackspaceSwipe(backspaceSwipeTarget, step)

    override fun onBackspaceSwipeEnd(commit: Boolean) {
        val deletedChars = inputController.finishBackspaceSwipe(backspaceSwipeTarget, commit)
        if (deletedChars > 0) {
            if (lastSelectionStart >= deletedChars && lastSelectionStart == lastSelectionEnd) {
                lastSelectionStart -= deletedChars
                lastSelectionEnd -= deletedChars
            } else {
                lastSelectionStart = -1
                lastSelectionEnd = -1
            }
            typingController.onAfterNormalBackspace(typingEditorAccessor, isRepeat = false)
            state.onTextModified()
            syncTypingAndTopBarUi()
            syncAutoCapsFromConnection(forceRefresh = true)
        } else {
            syncTypingAndTopBarUi()
        }
    }

    override fun onSpaceTrackpadStart(selectMode: Boolean): InputController.TrackpadBounds {
        state.collapseToolbar()
        if (voiceInputController.hasActiveComposing) {
            voiceInputController.flushPendingComposing(editorSink)
        }
        if (selectMode && state.onShiftTrackpadSelectStarted()) {
            keyboardView?.refreshLayout()
        }
        typingController.onCursorTrackpadStarted(typingEditorAccessor)
        val bounds = inputController.startSpaceTrackpad(spaceTrackpadTarget, selectMode = selectMode)
        syncTypingAndTopBarUi()
        return bounds
    }

    override fun onSpaceTrackpadSelectModeChanged(selectMode: Boolean): InputController.TrackpadBounds =
        inputController.setSpaceTrackpadSelectMode(selectMode)

    override fun onSpaceTrackpadStep(direction: Int): Boolean =
        inputController.stepSpaceTrackpad(spaceTrackpadTarget, direction)

    override fun onSpaceTrackpadEnd() {
        inputController.finishSpaceTrackpad()
        typingController.onCursorTrackpadFinished(typingEditorAccessor)
        syncTypingAndTopBarUi()
        syncAutoCapsFromConnection(forceRefresh = true)
    }

    private fun onEnter() {
        typingController.onEnterOrExternalInsertion(typingEditorAccessor, finalizeFirst = true)
        val committedNewline = inputController.performEnter(currentInputConnection, state.enterAction)
        typingController.refreshProofreadAvailability(typingEditorAccessor)
        syncTypingAndTopBarUi()
        if (committedNewline) {
            state.onTextModified()
            val effectiveModes = AutoCapitalizer.effectiveCapsMode(state.inputType)
            val shouldCap = state.autoCapitalizationEnabled &&
                effectiveModes != 0 &&
                state.page != KeyboardPage.NUMPAD
            applyAutoCapsState(shouldCap, forceRefresh = true)
        }
    }

    private fun syncFromSystemClipboard(isChangeEvent: Boolean) {
        val cm = clipboardManager ?: runCatching {
            getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
        }.getOrNull()?.also {
            clipboardManager = it
        } ?: return

        val hasClip = runCatching { cm.hasPrimaryClip() }.getOrDefault(false)
        if (!hasClip) {
            clipboardController.onSystemClipboardCleared()
            mainHandler.removeCallbacks(quickPasteExpiryRunnable)
            syncTopBarUi()
            return
        }

        val desc = runCatching { cm.primaryClipDescription }.getOrNull()
        if (desc == null || !hasTextMimeType(desc)) {
            clipboardController.onSystemClipboardCleared()
            mainHandler.removeCallbacks(quickPasteExpiryRunnable)
            syncTopBarUi()
            return
        }

        val clipTimestampMs = desc.timestamp
        val isSensitive = desc.extras?.getBoolean(EXTRA_IS_SENSITIVE_KEY, false) == true
        if (isSensitive) {
            clipboardController.onSensitiveSystemClip(
                clipTimestampMs = clipTimestampMs,
                isChangeEvent = isChangeEvent,
            )
        } else if (isChangeEvent || clipboardController.shouldInspectPassiveTextClip(clipTimestampMs)) {
            val text = readCurrentSystemClipText()
            if (text.isNullOrBlank()) {
                clipboardController.onSystemClipboardCleared()
            } else {
                clipboardController.onTextSystemClip(
                    rawText = text,
                    clipTimestampMs = clipTimestampMs,
                    isChangeEvent = isChangeEvent,
                )
            }
        }

        if (isChangeEvent && !typingController.hasActiveComposing && clipboardController.isQuickPasteVisible()) {
            typingController.onEnterOrExternalInsertion(typingEditorAccessor, finalizeFirst = false)
        }
        scheduleQuickPasteExpiryIfNeeded()
        syncTypingAndTopBarUi()
    }

    private fun startPredictionEngineLoader() {
        val appCtx = applicationContext
        val dict = personalDictionary
        Thread(
            {
                val enLex = BinaryLexicon.loadFromAssets(appCtx, "lexicon_en.bin")
                val etLex = BinaryLexicon.loadFromAssets(appCtx, "lexicon_et.bin")
                val ruLex = BinaryLexicon.loadFromAssets(appCtx, "lexicon_ru.bin")
                val enLm = QuantizedMiniLm.loadFromAssets(appCtx, "minilm_en.bin")
                val etLm = QuantizedMiniLm.loadFromAssets(appCtx, "minilm_et.bin")
                val ruLm = QuantizedMiniLm.loadFromAssets(appCtx, "minilm_ru.bin")
                val built = PredictionEngine(
                    enLexicon = enLex,
                    etLexicon = etLex,
                    ruLexicon = ruLex,
                    enMiniLm = enLm,
                    etMiniLm = etLm,
                    ruMiniLm = ruLm,
                    personalDictionary = dict,
                )
                mainHandler.post {
                    if (!serviceDestroyed) {
                        predictionEngine = built
                        typingController.onEngineReady(typingEditorAccessor)
                        syncTypingAndTopBarUi()
                    }
                }
            },
            "lexis-engine-loader",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun registerUserUnlockedReceiver() {
        if (userUnlockedReceiverRegistered) return
        val filter = IntentFilter(Intent.ACTION_USER_UNLOCKED)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(userUnlockedReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(userUnlockedReceiver, filter)
            }
            userUnlockedReceiverRegistered = true
        }
    }

    private fun unregisterUserUnlockedReceiver() {
        if (!userUnlockedReceiverRegistered) return
        runCatching { unregisterReceiver(userUnlockedReceiver) }
        userUnlockedReceiverRegistered = false
    }

    private fun onUserUnlockedIfNeeded() {
        if (serviceDestroyed || !KeyboardSettings.isUserUnlocked(this)) return
        unregisterUserUnlockedReceiver()
        if (userUnlocked && preferenceListenerRegistered) return
        userUnlocked = true
        KeyboardSettings.syncDeviceProtectedPrefs(this)
        if (::personalDictionary.isInitialized) {
            personalDictionary.attachToContext(this)
        }
        if (::templateStore.isInitialized) {
            templateStore.attachToContext(this)
        }
        if (!preferenceListenerRegistered) {
            preferenceListenerRegistered = KeyboardSettings.registerListener(this, preferenceListener)
        }
        if (!templateListenerRegistered) {
            templateListenerRegistered = TemplateStore.registerListener(this, templatePreferenceListener)
        }
        typingController.userUnlocked = true
        state.setHeightPreset(KeyboardSettings.getKeyboardHeightPreset(this))
        applyThemePreset(KeyboardSettings.getKeyboardThemePreset(this))
        if (::hapticEngine.isInitialized) {
            hapticEngine.preset = KeyboardSettings.getHapticFeedbackPreset(this)
        }
        state.setAutoCapitalizationEnabled(KeyboardSettings.isAutoCapitalizationEnabled(this))
        state.setVoiceInputEnabled(KeyboardSettings.isVoiceInputEnabled(this))
        state.setTemplatesAvailable(true)
        syncTypingSettingsFromPrefs()
        typingController.onPreferencesUpdated(typingEditorAccessor)
        syncFromSystemClipboard(isChangeEvent = false)
        syncTypingAndTopBarUi()
        imeRootView?.requestLayout()
        keyboardView?.requestLayout()
        keyboardView?.refreshLayout()
    }

    private fun syncTypingSettingsFromPrefs() {
        typingController.suggestionsEnabled = KeyboardSettings.isSuggestionsEnabled(this)
        typingController.autoCorrectEnabled = KeyboardSettings.isAutoCorrectEnabled(this)
        typingController.restoreRussianYoEnabled = KeyboardSettings.isRestoreRussianYoEnabled(this)
        typingController.autoCapitalizationEnabled = KeyboardSettings.isAutoCapitalizationEnabled(this)
        typingController.doubleSpacePeriodEnabled = KeyboardSettings.isDoubleSpacePeriodEnabled(this)
        typingController.cloudSuggestionsEnabled = KeyboardSettings.isCloudSuggestionsEnabled(this)
        typingController.aiProofreadEnabled = KeyboardSettings.isAiProofreadEnabled(this)
    }

    private fun hasNonEmptySelection(): Boolean {
        if (state.isPasswordField) return false
        if (lastSelectionStart >= 0 && lastSelectionEnd >= 0 && lastSelectionStart == lastSelectionEnd) {
            return false
        }
        return !currentInputConnection?.getSelectedText(0).isNullOrEmpty()
    }

    private fun syncTypingAndTopBarUi() {
        state.updateTypingUi(
            evaluation = typingController.currentEvaluation,
            hasComposing = typingController.hasActiveComposing,
            proofreadState = typingController.aiProofreadUiState,
            canAddWord = typingController.canAddCurrentWordToDictionary,
            hasSelection = hasNonEmptySelection(),
        )
        syncInlineStripState()
        keyboardView?.onTypingUiChanged()
    }

    private fun clearInlineAutofill() {
        pendingInflatedChips = null
        inlineAutofillController.clear()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            inlineBarView?.clearSuggestions()
        }
        keyboardView?.onTypingUiChanged()
    }

    private fun syncInlineStripState() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            inlineBarView?.syncVisibilityAndPaste()
        }
    }

    private fun syncTopBarUi() {
        syncInlineStripState()
        keyboardView?.onTypingUiChanged()
    }

    private fun hasTextMimeType(desc: ClipDescription): Boolean =
        desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
            desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML) ||
            desc.hasMimeType("text/*")

    private fun readCurrentSystemClipText(): String? {
        val cm = clipboardManager ?: return null
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return null
        if (clip.itemCount <= 0) return null
        val item = clip.getItemAt(0) ?: return null
        val direct = item.text?.toString()
        if (!direct.isNullOrEmpty()) return direct
        val desc = clip.description
        if (desc != null && hasTextMimeType(desc)) {
            return runCatching { item.coerceToText(this)?.toString() }.getOrNull()
        }
        return null
    }

    private fun scheduleQuickPasteExpiryIfNeeded() {
        mainHandler.removeCallbacks(quickPasteExpiryRunnable)
        if (!isInputViewShown) return
        val remainingMs = clipboardController.remainingQuickPasteMs()
        if (remainingMs > 0L) {
            mainHandler.postDelayed(quickPasteExpiryRunnable, remainingMs + 25L)
        }
    }

    private fun applyAutoCapsState(shouldCap: Boolean, forceRefresh: Boolean) {
        val prevShift = state.shiftState
        state.applyAutoCaps(shouldCap)
        if (forceRefresh && state.shiftState != prevShift) {
            keyboardView?.refreshLayout()
        }
    }

    private fun syncAutoCapsFromConnection(forceRefresh: Boolean) {
        val effectiveModes = AutoCapitalizer.effectiveCapsMode(state.inputType)
        val ic = currentInputConnection
        if (!state.autoCapitalizationEnabled || effectiveModes == 0 || state.page == KeyboardPage.NUMPAD || ic == null) {
            applyAutoCapsState(false, forceRefresh)
            return
        }

        val before = ic.getTextBeforeCursor(AutoCapitalizer.MAX_LOOKBACK_CHARS, 0)
        if (before != null) {
            applyAutoCapsFromPrefix(
                prefix = before,
                truncated = before.length >= AutoCapitalizer.MAX_LOOKBACK_CHARS,
                forceRefresh = forceRefresh,
            )
        } else {
            applyAutoCapsState(ic.getCursorCapsMode(effectiveModes) != 0, forceRefresh)
        }
    }

    private fun applyAutoCapsFromPrefix(
        prefix: CharSequence,
        truncated: Boolean,
        forceRefresh: Boolean,
    ) {
        val effectiveModes = AutoCapitalizer.effectiveCapsMode(state.inputType)
        val shouldCap = if (!state.autoCapitalizationEnabled ||
            effectiveModes == 0 ||
            state.page == KeyboardPage.NUMPAD
        ) {
            false
        } else {
            evaluatePrefix(prefix, truncated, effectiveModes)
        }
        applyAutoCapsState(shouldCap, forceRefresh)
    }

    private fun evaluatePrefix(
        text: CharSequence,
        truncated: Boolean,
        effectiveModes: Int,
    ): Boolean = when (AutoCapitalizer.evaluate(text, effectiveModes, isPrefixTruncated = truncated)) {
        AutoCapitalizer.Evaluation.CAPITALIZE -> true
        AutoCapitalizer.Evaluation.LOWERCASE -> false
        AutoCapitalizer.Evaluation.INDETERMINATE -> {
            currentInputConnection?.getCursorCapsMode(effectiveModes)?.let { it != 0 } ?: false
        }
    }

    private fun applyThemePreset(preset: KeyboardThemePreset) {
        val changed = state.themePreset != preset
        state.setThemePreset(preset)
        if (changed) {
            styleNavigationBar()
            keyboardView?.applyThemePreset(preset)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                inlineBarView?.onThemeChanged()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun styleNavigationBar() {
        val imeWindow = window?.window ?: return
        imeWindow.navigationBarColor = Theme.resolvePalette(state.themePreset).bgColor
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            imeWindow.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            imeWindow.insetsController?.setSystemBarsAppearance(
                0,
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            )
        } else {
            val decor = imeWindow.decorView
            decor.systemUiVisibility =
                decor.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
        }
    }

    companion object {
        private const val EXTRA_IS_SENSITIVE_KEY = "android.content.extra.IS_SENSITIVE"
        private const val MAX_REPLACE_ALL_CHARS = GeminiTextAssistant.MAX_PROOFREAD_CHARS * 4
    }
}
