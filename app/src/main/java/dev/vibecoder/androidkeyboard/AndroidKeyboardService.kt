package dev.vibecoder.androidkeyboard

import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.view.View
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo

class AndroidKeyboardService : InputMethodService(), KeyboardView.Listener {

    private val state = KeyboardState()
    private val inputController = InputController()
    private var keyboardView: KeyboardView? = null

    override fun onCreateInputView(): View {
        styleNavigationBar()
        return KeyboardView(this, state, this).also { keyboardView = it }
    }

    override fun onStartInputView(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(editorInfo, restarting)
        styleNavigationBar()
        state.onStartInput(
            inputType = editorInfo?.inputType ?: 0,
            imeOptions = editorInfo?.imeOptions ?: 0,
        )
        keyboardView?.resetTouchState()
        keyboardView?.refreshLayout()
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
            KeyAction.Enter -> inputController.performEnter(currentInputConnection, state.enterAction)
            KeyAction.Shift -> {
                state.onShiftPressed()
                keyboardView?.refreshLayout()
            }
            KeyAction.ToggleLanguage -> {
                state.onToggleLanguage()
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
                keyboardView?.refreshLayout()
            }
            KeyAction.SwitchToNumpad -> {
                state.onSwitchPage(KeyboardPage.NUMPAD)
                keyboardView?.refreshLayout()
            }
        }
    }

    override fun onCommitText(text: String) {
        inputController.commitText(currentInputConnection, text)
        val prevShift = state.shiftState
        state.onCharacterCommitted()
        if (state.shiftState != prevShift) {
            keyboardView?.refreshLayout()
        }
    }

    override fun onBackspace() {
        inputController.deleteBackward(currentInputConnection)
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
