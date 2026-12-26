package dev.vibecoder.lexiskeyboard

import android.content.SharedPreferences
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.view.View
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo

class LexisKeyboardService : InputMethodService(), KeyboardView.Listener {

    private val state = KeyboardState()
    private val inputController = InputController()
    private var keyboardView: KeyboardView? = null

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KeyboardSettings.KEY_AUTO_CAPITALIZATION) {
            state.setAutoCapitalizationEnabled(KeyboardSettings.isAutoCapitalizationEnabled(this))
            syncAutoCapsFromConnection(forceRefresh = true)
        }
    }

    override fun onCreate() {
        super.onCreate()
        state.setAutoCapitalizationEnabled(KeyboardSettings.isAutoCapitalizationEnabled(this))
        KeyboardSettings.registerListener(this, preferenceListener)
    }

    override fun onDestroy() {
        KeyboardSettings.unregisterListener(this, preferenceListener)
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        styleNavigationBar()
        return KeyboardView(this, state, this).also { keyboardView = it }
    }

    override fun onStartInputView(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(editorInfo, restarting)
        styleNavigationBar()
        state.setAutoCapitalizationEnabled(KeyboardSettings.isAutoCapitalizationEnabled(this))
        state.onStartInput(
            inputType = editorInfo?.inputType ?: 0,
            imeOptions = editorInfo?.imeOptions ?: 0,
        )
        syncAutoCapsFromConnection(forceRefresh = false)
        keyboardView?.resetTouchState()
        keyboardView?.refreshLayout()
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
        if (oldSelStart != newSelStart || oldSelEnd != newSelEnd) {
            state.onCursorMoved()
        }
        syncAutoCapsFromConnection(forceRefresh = true)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        keyboardView?.resetTouchState()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        keyboardView?.requestLayout()
        keyboardView?.refreshLayout()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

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
}
