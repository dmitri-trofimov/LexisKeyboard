package dev.vibecoder.lexiskeyboard

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo

class LexisKeyboardService : InputMethodService(), KeyboardView.Listener {

    private val state = KeyboardState()
    private val clipboardController = ClipboardController()
    private val inputController = InputController()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val voiceInputController = VoiceInputController(
        onTextCommitted = {
            state.onCharacterCommitted()
            syncAutoCapsFromConnection(forceRefresh = true)
        },
    )
    private var clipboardManager: ClipboardManager? = null
    private var transcriber: GeminiLiveTranscriber? = null
    private var keyboardView: KeyboardView? = null
    private var pendingEnterAfterVoiceStop: Boolean = false

    private val quickPasteExpiryRunnable = Runnable {
        keyboardView?.onClipboardStateChanged()
    }

    private val primaryClipChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
        syncFromSystemClipboard(isChangeEvent = true)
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
            }
        }

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            KeyboardSettings.KEY_AUTO_CAPITALIZATION -> {
                state.setAutoCapitalizationEnabled(KeyboardSettings.isAutoCapitalizationEnabled(this))
                syncAutoCapsFromConnection(forceRefresh = true)
            }
            KeyboardSettings.KEY_VOICE_INPUT_ENABLED -> {
                val enabled = KeyboardSettings.isVoiceInputEnabled(this)
                if (!enabled && state.voiceUiState.visible) {
                    abortVoiceSession()
                }
                state.setVoiceInputEnabled(enabled)
                keyboardView?.refreshLayout()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        state.setAutoCapitalizationEnabled(KeyboardSettings.isAutoCapitalizationEnabled(this))
        state.setVoiceInputEnabled(KeyboardSettings.isVoiceInputEnabled(this))
        KeyboardSettings.registerListener(this, preferenceListener)

        clipboardManager = (getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager)?.also { cm ->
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
                        voiceInputController.flushPendingComposing(editorSink)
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
                    voiceInputController.flushPendingComposing(editorSink)
                    state.hideVoicePanel()
                    keyboardView?.resetTouchState()
                    keyboardView?.refreshLayout()
                    if (runEnter) {
                        onEnter()
                    }
                }
            },
        )

        MicPermissionActivity.onPermissionGranted = {
            if (isInputViewShown && state.isVoiceInputAvailable) {
                onStartVoiceInput()
            }
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(quickPasteExpiryRunnable)
        clipboardManager?.let { cm ->
            runCatching { cm.removePrimaryClipChangedListener(primaryClipChangedListener) }
        }
        clipboardManager = null
        MicPermissionActivity.onPermissionGranted = null
        KeyboardSettings.unregisterListener(this, preferenceListener)
        transcriber?.shutdown()
        transcriber = null
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        styleNavigationBar()
        return KeyboardView(this, state, clipboardController, this).also { keyboardView = it }
    }

    override fun onStartInputView(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(editorInfo, restarting)
        styleNavigationBar()
        if (!restarting && state.voiceUiState.visible) {
            abortVoiceSession()
        }
        state.setAutoCapitalizationEnabled(KeyboardSettings.isAutoCapitalizationEnabled(this))
        state.setVoiceInputEnabled(KeyboardSettings.isVoiceInputEnabled(this))
        state.onStartInput(
            inputType = editorInfo?.inputType ?: 0,
            imeOptions = editorInfo?.imeOptions ?: 0,
        )
        syncFromSystemClipboard(isChangeEvent = false)
        syncAutoCapsFromConnection(forceRefresh = false)
        keyboardView?.resetTouchState()
        keyboardView?.refreshLayout()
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
        voiceInputController.onExternalCursorResetIfNoComposing(candidatesStart, candidatesEnd)
        if (oldSelStart != newSelStart || oldSelEnd != newSelEnd) {
            state.onCursorMoved()
        }
        if (!voiceInputController.hasActiveComposing) {
            syncAutoCapsFromConnection(forceRefresh = true)
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        mainHandler.removeCallbacks(quickPasteExpiryRunnable)
        if (state.voiceUiState.visible) {
            abortVoiceSession()
        }
        state.hideClipboardPanel()
        keyboardView?.resetTouchState()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        keyboardView?.requestLayout()
        keyboardView?.refreshLayout()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onOpenSettings() {
        if (state.voiceUiState.visible) {
            abortVoiceSession()
        }
        state.hideClipboardPanel()
        keyboardView?.resetTouchState()
        keyboardView?.refreshLayout()
        startActivity(
            Intent(this, SettingsActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
        )
    }

    override fun onQuickPasteTapped() {
        val text = readCurrentSystemClipText()
        clipboardController.consumeQuickPaste()
        mainHandler.removeCallbacks(quickPasteExpiryRunnable)
        if (!text.isNullOrEmpty()) {
            onCommitText(text)
        }
        keyboardView?.onClipboardStateChanged()
    }

    override fun onToggleClipboardPanel() {
        if (!state.clipboardPanelVisible) {
            syncFromSystemClipboard(isChangeEvent = false)
        }
        state.toggleClipboardPanel()
        keyboardView?.resetTouchState()
        keyboardView?.refreshLayout()
    }

    override fun onClipboardEntryTapped(entry: ClipboardEntry) {
        clipboardController.onHistoryEntryPasted(entry.text)
        if (!clipboardController.isQuickPasteVisible()) {
            mainHandler.removeCallbacks(quickPasteExpiryRunnable)
        }
        state.hideClipboardPanel()
        onCommitText(entry.text)
        keyboardView?.resetTouchState()
        keyboardView?.refreshLayout()
    }

    override fun onClipboardEntryDeleted(entryId: Long) {
        if (clipboardController.removeEntry(entryId)) {
            if (!clipboardController.isQuickPasteVisible()) {
                mainHandler.removeCallbacks(quickPasteExpiryRunnable)
            }
            keyboardView?.onClipboardStateChanged()
        }
    }

    override fun onClipboardClearAll() {
        clipboardController.clearHistory()
        mainHandler.removeCallbacks(quickPasteExpiryRunnable)
        keyboardView?.onClipboardStateChanged()
    }

    override fun onStartVoiceInput() {
        if (!state.isVoiceInputAvailable) return
        state.hideClipboardPanel()

        val apiKey = KeyboardSettings.getGeminiApiKey(this)
        if (apiKey.isBlank()) {
            startActivity(
                Intent(this, SettingsActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra(SettingsActivity.EXTRA_FOCUS_API_KEY, true)
                },
            )
            return
        }

        if (!KeyboardSettings.hasMicPermission(this)) {
            startActivity(
                Intent(this, MicPermissionActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            )
            return
        }

        pendingEnterAfterVoiceStop = false
        voiceInputController.reset()
        state.updateVoiceUiState(
            visible = true,
            phase = VoicePhase.CONNECTING,
            amplitude = 0f,
            errorKind = null,
        )
        keyboardView?.onVoiceUiUpdated()
        transcriber?.start(
            apiKey = apiKey,
            mode = KeyboardSettings.getVoiceTranscriptionMode(this),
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

    private fun abortVoiceSession() {
        pendingEnterAfterVoiceStop = false
        transcriber?.stop(flush = false)
        voiceInputController.flushPendingComposing(editorSink)
        state.hideVoicePanel()
        keyboardView?.onVoiceUiUpdated()
    }

    override fun onKeyAction(action: KeyAction) {
        when (action) {
            is KeyAction.CommitText -> onCommitText(action.text)
            KeyAction.Space -> onCommitText(" ")
            KeyAction.Backspace -> onBackspace()
            KeyAction.Enter -> onEnter()
            KeyAction.Shift -> {
                state.onShiftPressed()
                keyboardView?.refreshLayout()
            }
            KeyAction.ToggleLanguage -> {
                state.onToggleLanguage()
                syncAutoCapsFromConnection(forceRefresh = false)
                keyboardView?.refreshLayout()
            }
            KeyAction.SwitchToSymbols1 -> {
                state.onSwitchPage(KeyboardPage.SYMBOLS_1)
                keyboardView?.refreshLayout()
            }
            KeyAction.SwitchToSymbols2 -> {
                state.onSwitchPage(KeyboardPage.SYMBOLS_2)
                keyboardView?.refreshLayout()
            }
            KeyAction.SwitchToLetters -> {
                state.onSwitchPage(KeyboardPage.LETTERS)
                syncAutoCapsFromConnection(forceRefresh = false)
                keyboardView?.refreshLayout()
            }
            KeyAction.SwitchToNumpad -> {
                state.onSwitchPage(KeyboardPage.NUMPAD)
                keyboardView?.refreshLayout()
            }
        }
    }

    override fun onCommitText(text: String) {
        val ic = currentInputConnection
        val effectiveModes = AutoCapitalizer.effectiveCapsMode(state.inputType)
        val shouldCheckBoundary = state.autoCapitalizationEnabled &&
            effectiveModes != 0 &&
            state.page != KeyboardPage.NUMPAD &&
            AutoCapitalizer.mayTriggerBoundaryAfterCommit(text)

        val prefixBeforeCommit = if (shouldCheckBoundary && !text.endsWith("\n")) {
            ic?.getTextBeforeCursor(AutoCapitalizer.MAX_LOOKBACK_CHARS, 0)
        } else {
            null
        }

        inputController.commitText(ic, text)
        val prevShift = state.shiftState
        state.onCharacterCommitted()

        val shouldCap = when {
            !state.autoCapitalizationEnabled || effectiveModes == 0 || state.page == KeyboardPage.NUMPAD -> false
            (effectiveModes and AutoCapitalizer.TYPE_TEXT_FLAG_CAP_CHARACTERS) != 0 -> true
            text.endsWith("\n") -> true
            shouldCheckBoundary && prefixBeforeCommit != null -> {
                val combined = StringBuilder(prefixBeforeCommit.length + text.length)
                    .append(prefixBeforeCommit)
                    .append(text)
                evaluatePrefix(
                    text = combined,
                    truncated = prefixBeforeCommit.length >= AutoCapitalizer.MAX_LOOKBACK_CHARS,
                    effectiveModes = effectiveModes,
                )
            }
            shouldCheckBoundary -> ic?.getCursorCapsMode(effectiveModes)?.let { it != 0 } ?: false
            else -> false
        }
        state.applyAutoCaps(shouldCap)
        if (state.shiftState != prevShift) {
            keyboardView?.refreshLayout()
        }
    }

    override fun onBackspace() {
        if (voiceInputController.hasActiveComposing) {
            voiceInputController.flushPendingComposing(editorSink)
        }
        val predictedPrefix = inputController.deleteBackward(currentInputConnection)
        state.onTextModified()
        if (predictedPrefix != null) {
            applyAutoCapsFromPrefix(predictedPrefix.text, predictedPrefix.truncated, forceRefresh = true)
        } else {
            syncAutoCapsFromConnection(forceRefresh = true)
        }
    }

    private fun onEnter() {
        val committedNewline = inputController.performEnter(currentInputConnection, state.enterAction)
        if (committedNewline) {
            val prevShift = state.shiftState
            state.onTextModified()
            val effectiveModes = AutoCapitalizer.effectiveCapsMode(state.inputType)
            val shouldCap = state.autoCapitalizationEnabled &&
                effectiveModes != 0 &&
                state.page != KeyboardPage.NUMPAD
            state.applyAutoCaps(shouldCap)
            if (state.shiftState != prevShift) {
                keyboardView?.refreshLayout()
            }
        }
    }

    private fun syncFromSystemClipboard(isChangeEvent: Boolean) {
        val cm = clipboardManager ?: (getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager)?.also {
            clipboardManager = it
        } ?: return

        val hasClip = runCatching { cm.hasPrimaryClip() }.getOrDefault(false)
        if (!hasClip) {
            clipboardController.onSystemClipboardCleared()
            mainHandler.removeCallbacks(quickPasteExpiryRunnable)
            keyboardView?.onClipboardStateChanged()
            return
        }

        val desc = runCatching { cm.primaryClipDescription }.getOrNull()
        if (desc == null || !hasTextMimeType(desc)) {
            clipboardController.onSystemClipboardCleared()
            mainHandler.removeCallbacks(quickPasteExpiryRunnable)
            keyboardView?.onClipboardStateChanged()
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

        scheduleQuickPasteExpiryIfNeeded()
        keyboardView?.onClipboardStateChanged()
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

    private fun syncAutoCapsFromConnection(forceRefresh: Boolean) {
        val effectiveModes = AutoCapitalizer.effectiveCapsMode(state.inputType)
        if (!state.autoCapitalizationEnabled || effectiveModes == 0 || state.page == KeyboardPage.NUMPAD) {
            val prevShift = state.shiftState
            state.applyAutoCaps(false)
            if (forceRefresh && state.shiftState != prevShift) {
                keyboardView?.refreshLayout()
            }
            return
        }

        val ic = currentInputConnection
        if (ic == null) {
            val prevShift = state.shiftState
            state.applyAutoCaps(false)
            if (forceRefresh && state.shiftState != prevShift) {
                keyboardView?.refreshLayout()
            }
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
            val prevShift = state.shiftState
            state.applyAutoCaps(ic.getCursorCapsMode(effectiveModes) != 0)
            if (forceRefresh && state.shiftState != prevShift) {
                keyboardView?.refreshLayout()
            }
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
        val prevShift = state.shiftState
        state.applyAutoCaps(shouldCap)
        if (forceRefresh && state.shiftState != prevShift) {
            keyboardView?.refreshLayout()
        }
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

    @Suppress("DEPRECATION")
    private fun styleNavigationBar() {
        val imeWindow = window?.window ?: return
        imeWindow.navigationBarColor = Theme.BG_COLOR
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
    }
}
