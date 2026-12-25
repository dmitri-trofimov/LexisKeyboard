package dev.vibecoder.androidkeyboard

class KeyboardState(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    var language: Language = Language.EN
        private set

    var shiftState: ShiftState = ShiftState.LOWER
        private set

    var page: KeyboardPage = KeyboardPage.LETTERS
        private set

    var enterAction: EnterAction = EnterAction.NEWLINE
        private set

    private var lastShiftTapMs: Long = Long.MIN_VALUE

    fun currentRows(): List<RowSpec> = Layouts.buildRows(language, page, shiftState)

    fun onStartInput(inputType: Int, imeOptions: Int) {
        val inputClass = inputType and TYPE_MASK_CLASS
        page = if (inputClass == TYPE_CLASS_NUMBER || inputClass == TYPE_CLASS_PHONE) {
            KeyboardPage.NUMPAD
        } else {
            KeyboardPage.LETTERS
        }
        if (shiftState == ShiftState.SHIFTED) {
            shiftState = ShiftState.LOWER
        }
        enterAction = resolveEnterAction(inputType, imeOptions)
    }

    fun onShiftPressed() {
        val now = clockMs()
        shiftState = when (shiftState) {
            ShiftState.LOWER -> {
                lastShiftTapMs = now
                ShiftState.SHIFTED
            }
            ShiftState.SHIFTED -> {
                val delta = now - lastShiftTapMs
                if (lastShiftTapMs != Long.MIN_VALUE && delta in 0L..Theme.DOUBLE_TAP_SHIFT_MS) {
                    ShiftState.CAPS_LOCK
                } else {
                    ShiftState.LOWER
                }
            }
            ShiftState.CAPS_LOCK -> ShiftState.LOWER
        }
    }

    fun onCharacterCommitted() {
        if (shiftState == ShiftState.SHIFTED) {
            shiftState = ShiftState.LOWER
        }
    }

    fun onToggleLanguage() {
        language = if (language == Language.EN) Language.RU else Language.EN
        page = KeyboardPage.LETTERS
        if (shiftState == ShiftState.SHIFTED) {
            shiftState = ShiftState.LOWER
        }
    }

    fun onSwitchPage(target: KeyboardPage) {
        page = target
    }

    companion object {
        // Android InputType & EditorInfo bitmasks mirrored as pure constants for JVM unit tests
        const val TYPE_MASK_CLASS: Int = 0x0000000f
        const val TYPE_CLASS_TEXT: Int = 0x00000001
        const val TYPE_CLASS_NUMBER: Int = 0x00000002
        const val TYPE_CLASS_PHONE: Int = 0x00000003
        const val TYPE_TEXT_FLAG_MULTI_LINE: Int = 0x00020000

        const val IME_MASK_ACTION: Int = 0x000000ff
        const val IME_FLAG_NO_ENTER_ACTION: Int = 0x40000000
        const val IME_ACTION_GO: Int = 0x00000002
        const val IME_ACTION_SEARCH: Int = 0x00000003
        const val IME_ACTION_SEND: Int = 0x00000004
        const val IME_ACTION_NEXT: Int = 0x00000005
        const val IME_ACTION_DONE: Int = 0x00000006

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
