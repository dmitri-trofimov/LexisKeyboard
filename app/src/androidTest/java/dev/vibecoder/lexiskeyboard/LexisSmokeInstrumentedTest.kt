package dev.vibecoder.lexiskeyboard

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.widget.EditText
import androidx.core.content.edit
import androidx.core.graphics.createBitmap
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LexisSmokeInstrumentedTest {

    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    private val appContext: Context
        get() = instrumentation.targetContext

    @Test
    fun realEditTextComposingAutocorrectIcuDeleteAndSpaceTrackpad() {
        val enLex = requireNotNull(BinaryLexicon.loadFromAssets(appContext, "lexicon_en.bin")) {
            "Bundled lexicon_en.bin must load"
        }
        val etLex = requireNotNull(BinaryLexicon.loadFromAssets(appContext, "lexicon_et.bin")) {
            "Bundled lexicon_et.bin must load"
        }

        val engine = PredictionEngine(
            enLexicon = enLex,
            etLexicon = etLex,
            ruLexicon = null,
            personalDictionary = PersonalDictionary(),
        )
        val typing = TypingSessionController(getEngine = { engine })
        val input = InputController()

        instrumentation.runOnMainSync {
            val editText = EditText(appContext).apply {
                layoutParams = ViewGroup.LayoutParams(1000, ViewGroup.LayoutParams.WRAP_CONTENT)
                setText("")
                setSelection(0)
                measure(
                    View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.AT_MOST),
                )
                layout(0, 0, measuredWidth, measuredHeight)
            }
            val ic = editText.onCreateInputConnection(EditorInfo())
            assertNotNull("EditText must produce a real InputConnection", ic)
            val realIc = ic!!

            val editor = object : TypingSessionController.EditorAccessor {
                override fun textBeforeCursor(maxChars: Int): CharSequence? =
                    realIc.getTextBeforeCursor(maxChars, 0)

                override fun textAfterCursor(maxChars: Int): CharSequence? =
                    realIc.getTextAfterCursor(maxChars, 0)

                override fun selectedText(): CharSequence? =
                    realIc.getSelectedText(0)

                override fun fullFieldText(): String? =
                    realIc.getExtractedText(ExtractedTextRequest(), 0)?.text?.toString()

                override fun setComposingText(text: String) {
                    realIc.setComposingText(text, 1)
                }

                override fun commitText(text: String) {
                    realIc.commitText(text, 1)
                }

                override fun finishComposingText() {
                    realIc.finishComposingText()
                }

                override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
                    realIc.deleteSurroundingText(beforeLength, afterLength)
                }

                override fun replaceAllText(newText: String) {
                    realIc.beginBatchEdit()
                    realIc.finishComposingText()
                    val bLen = realIc.getTextBeforeCursor(1000, 0)?.length ?: 0
                    val aLen = realIc.getTextAfterCursor(1000, 0)?.length ?: 0
                    if (bLen > 0 || aLen > 0) realIc.deleteSurroundingText(bLen, aLen)
                    realIc.commitText(newText, 1)
                    realIc.endBatchEdit()
                }

                override fun beginBatchEdit() {
                    realIc.beginBatchEdit()
                }

                override fun endBatchEdit() {
                    realIc.endBatchEdit()
                }
            }

            // (a) Composing + Space autocorrect ("aitah" -> "aitäh ") + 1-tap Backspace revert
            typing.onStartInput(
                inputType = KeyboardState.TYPE_CLASS_TEXT,
                imeOptions = 0,
                language = Language.EN,
                page = KeyboardPage.LETTERS,
                editor = editor,
            )
            for (ch in "aitah") {
                typing.onTextKeyCommitted(ch.toString(), editor)
            }
            assertTrue(typing.hasActiveComposing)
            assertEquals("aitah", editText.text.toString())

            typing.onSpacePressed(editor) { false }
            assertEquals("aitäh ", editText.text.toString())

            assertTrue(typing.onBackspacePressed(editor))
            assertTrue(typing.hasActiveComposing)
            assertEquals("aitah", editText.text.toString())
            typing.onFinishInput()

            // (b) Real Android ICU deletion of ZWJ emoji cluster and non-emoji ZWJ sequence
            val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
            editText.setText("ok $family")
            editText.setSelection(editText.length())
            input.deleteBackward(realIc)
            assertEquals("ok ", editText.text.toString())

            editText.setText("xa\u200Db")
            editText.setSelection(editText.length())
            input.deleteBackward(realIc)
            assertEquals("x", editText.text.toString())

            // (c) Spacebar trackpad cursor movement across grapheme/emoji boundaries
            val trackpadSample = "a${family}b"
            editText.setText(trackpadSample)
            editText.setSelection(trackpadSample.length)

            val trackpadTarget = object : InputController.SpaceTrackpadTarget {
                override fun extractedTextSnapshot(): InputController.ExtractedSnapshot? {
                    val ex = realIc.getExtractedText(ExtractedTextRequest(), 0) ?: return null
                    val t = ex.text?.toString() ?: return null
                    return InputController.ExtractedSnapshot(
                        text = t,
                        selectionStart = ex.selectionStart,
                        selectionEnd = ex.selectionEnd,
                        startOffset = ex.startOffset,
                    )
                }

                override fun selectedText(): CharSequence? = realIc.getSelectedText(0)
                override fun textBeforeCursor(maxChars: Int): CharSequence? =
                    realIc.getTextBeforeCursor(maxChars, 0)

                override fun textAfterCursor(maxChars: Int): CharSequence? =
                    realIc.getTextAfterCursor(maxChars, 0)

                override fun setSelection(start: Int, end: Int): Boolean =
                    realIc.setSelection(start, end)

                override fun sendDpadHorizontal(moveRight: Boolean, select: Boolean) {
                    val code = if (moveRight) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                    val now = SystemClock.uptimeMillis()
                    val meta = if (select) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
                    realIc.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta))
                    realIc.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta))
                }
            }

            input.startSpaceTrackpad(trackpadTarget)
            assertFalse(input.stepSpaceTrackpad(trackpadTarget, +1))

            assertTrue(input.stepSpaceTrackpad(trackpadTarget, -1))
            assertEquals(trackpadSample.length - 1, editText.selectionStart)
            assertTrue(input.stepSpaceTrackpad(trackpadTarget, -1))
            assertEquals(1, editText.selectionStart)
            assertTrue(input.stepSpaceTrackpad(trackpadTarget, -1))
            assertEquals(0, editText.selectionStart)
            assertFalse(input.stepSpaceTrackpad(trackpadTarget, -1))

            assertTrue(input.stepSpaceTrackpad(trackpadTarget, +1))
            assertEquals(1, editText.selectionStart)
            assertTrue(input.stepSpaceTrackpad(trackpadTarget, +1))
            assertEquals(trackpadSample.length - 1, editText.selectionStart)
            assertTrue(input.stepSpaceTrackpad(trackpadTarget, +1))
            assertEquals(trackpadSample.length, editText.selectionStart)
            assertFalse(input.stepSpaceTrackpad(trackpadTarget, +1))
            input.finishSpaceTrackpad()
        }
    }

    @Test
    fun androidKeyStoreGeminiApiKeyRoundTripNonDestructive() {
        val prefs = appContext.getSharedPreferences("lexis_keyboard_prefs", Context.MODE_PRIVATE)
        val originalEnc = prefs.getString(KeyboardSettings.KEY_GEMINI_API_KEY_ENC, null)

        try {
            val testKey = "test-smoke-key-12345"
            KeyboardSettings.setGeminiApiKey(appContext, testKey)
            assertEquals(testKey, KeyboardSettings.getGeminiApiKey(appContext))

            val encrypted = prefs.getString(KeyboardSettings.KEY_GEMINI_API_KEY_ENC, null)
            assertNotNull("Encrypted key must be persisted in prefs", encrypted)
            assertTrue("Payload must use iv:ciphertext format", encrypted!!.contains(':'))
            assertFalse("Plaintext key must never be stored", encrypted.contains(testKey))

            // Clear in-memory cache via empty write, then re-seed ciphertext to force real KeyStore decryption
            KeyboardSettings.setGeminiApiKey(appContext, "")
            assertEquals("", KeyboardSettings.getGeminiApiKey(appContext))

            prefs.edit(commit = true) {
                putString(KeyboardSettings.KEY_GEMINI_API_KEY_ENC, encrypted)
            }
            assertEquals(testKey, KeyboardSettings.getGeminiApiKey(appContext))

            KeyboardSettings.setGeminiApiKey(appContext, "")
            assertEquals("", KeyboardSettings.getGeminiApiKey(appContext))
        } finally {
            prefs.edit(commit = true) {
                if (originalEnc == null) {
                    remove(KeyboardSettings.KEY_GEMINI_API_KEY_ENC)
                } else {
                    putString(KeyboardSettings.KEY_GEMINI_API_KEY_ENC, originalEnc)
                }
            }
            // Re-sync KeyboardSettings in-memory cache with the restored encrypted key
            KeyboardSettings.getGeminiApiKey(appContext)
        }
    }

    @Test
    fun settingsActivityLaunchHeightToggleAndRecreateSurvival() {
        val originalPreset = KeyboardSettings.getKeyboardHeightPreset(appContext)
        val toggledPreset = if (originalPreset == KeyboardHeightPreset.TALL) {
            KeyboardHeightPreset.COMPACT
        } else {
            KeyboardHeightPreset.TALL
        }

        val pm = appContext.getSystemService(PowerManager::class.java)
        val km = appContext.getSystemService(KeyguardManager::class.java)
        val screenUnlocked = pm?.isInteractive == true && km?.isKeyguardLocked == false

        try {
            ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
                if (screenUnlocked) {
                    assertEquals(Lifecycle.State.RESUMED, scenario.state)
                } else {
                    // Locked/dozing devices stop normal activities behind keyguard (CREATED).
                    assertTrue(
                        "Expected at least CREATED, got ${scenario.state}",
                        scenario.state.isAtLeast(Lifecycle.State.CREATED),
                    )
                }

                var initialActivity: SettingsActivity? = null
                scenario.onActivity { activity ->
                    initialActivity = activity
                    assertFalse(activity.isFinishing)
                    assertFalse(activity.isDestroyed)
                    KeyboardSettings.setKeyboardHeightPreset(activity, toggledPreset)
                    assertEquals(toggledPreset, KeyboardSettings.getKeyboardHeightPreset(activity))
                }

                if (screenUnlocked) {
                    scenario.recreate()
                    assertEquals(Lifecycle.State.RESUMED, scenario.state)
                    scenario.onActivity { activity ->
                        assertNotSame(initialActivity, activity)
                        assertFalse(activity.isFinishing)
                        assertFalse(activity.isDestroyed)
                        assertEquals(toggledPreset, KeyboardSettings.getKeyboardHeightPreset(activity))
                        assertTrue(activity.window.decorView.width > 0)
                    }
                } else {
                    // ActivityScenario.recreate() requires RESUMED (impossible behind keyguard);
                    // trigger Activity.recreate() directly and await cross-process relaunch deterministically.
                    val first = requireNotNull(initialActivity)
                    val monitor = ActivityLifecycleMonitorRegistry.getInstance()
                    val recreatedLatch = CountDownLatch(1)
                    var recreated: SettingsActivity? = null
                    val callback = ActivityLifecycleCallback { activity, stage ->
                        if (activity is SettingsActivity && activity !== first && stage == Stage.CREATED) {
                            recreated = activity
                            recreatedLatch.countDown()
                        }
                    }
                    monitor.addLifecycleCallback(callback)
                    try {
                        instrumentation.runOnMainSync { first.recreate() }
                        assertTrue(
                            "Timed out waiting for recreated SettingsActivity",
                            recreatedLatch.await(5, TimeUnit.SECONDS),
                        )
                    } finally {
                        monitor.removeLifecycleCallback(callback)
                    }
                    val second = requireNotNull(recreated) {
                        "Recreated SettingsActivity instance must exist after Activity.recreate()"
                    }
                    instrumentation.runOnMainSync {
                        assertFalse(second.isFinishing)
                        assertFalse(second.isDestroyed)
                        assertEquals(toggledPreset, KeyboardSettings.getKeyboardHeightPreset(second))
                    }
                }
            }
        } finally {
            KeyboardSettings.setKeyboardHeightPreset(appContext, originalPreset)
            // Synchronously flush both CE and DE prefs so instrumentation teardown cannot drop async apply()
            appContext.getSharedPreferences("lexis_keyboard_prefs", Context.MODE_PRIVATE)
                .edit(commit = true) { putString(KeyboardSettings.KEY_KEYBOARD_HEIGHT_PRESET, originalPreset.wireValue) }
            appContext.createDeviceProtectedStorageContext()
                .getSharedPreferences("lexis_keyboard_device_prefs", Context.MODE_PRIVATE)
                .edit(commit = true) { putString(KeyboardSettings.KEY_KEYBOARD_HEIGHT_PRESET, originalPreset.wireValue) }
        }
    }

    @Test
    fun keyboardViewMeasureLayoutDrawAndDetachedPopupOverlay() {
        val dm = appContext.resources.displayMetrics
        val displayWidthPx = dm.widthPixels
        val displayHeightPx = dm.heightPixels
        assertTrue(displayWidthPx > 0 && displayHeightPx > 0)

        instrumentation.runOnMainSync {
            val state = KeyboardState()
            val clipboard = ClipboardController()
            val autofill = InlineAutofillController()
            val templates = TemplateStore().apply {
                addTemplate("Padriku tee 16/3 - 3\nTallinn, 11912")
                addTemplate("38901010000", rawTitle = "Isikukood")
            }
            val keyboardView = KeyboardView(
                context = appContext,
                state = state,
                clipboardController = clipboard,
                inlineAutofillController = autofill,
                listener = NoOpKeyboardListener,
                templateStore = templates,
            )
            val popupOverlay = KeyPopupOverlay(appContext)

            var bitmap: Bitmap? = null
            try {
                keyboardView.measure(
                    View.MeasureSpec.makeMeasureSpec(displayWidthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(displayHeightPx, View.MeasureSpec.AT_MOST),
                )
                val measuredHeight = keyboardView.measuredHeight
                val metrics = Theme.resolveMetrics(appContext, state.heightPreset)
                val expectedHeight = (metrics.totalHeightDp * dm.density).roundToInt().coerceAtMost(displayHeightPx)
                assertTrue("KeyboardView must measure positive height", measuredHeight > 0)
                assertEquals("KeyboardView height must match resolved form-factor metrics", expectedHeight, measuredHeight)
                assertTrue("KeyboardView height ($measuredHeight) must fit display ($displayHeightPx)", measuredHeight <= displayHeightPx)
                if (metrics.isTablet) {
                    assertTrue(
                        "Tablet KeyboardView height ($measuredHeight) must stay < 50% of display height ($displayHeightPx)",
                        measuredHeight * 2 < displayHeightPx,
                    )
                }
                keyboardView.layout(0, 0, displayWidthPx, measuredHeight)

                val drawBitmap = createBitmap(displayWidthPx, measuredHeight)
                bitmap = drawBitmap
                val canvas = Canvas(drawBitmap)

                // 1. LETTERS with suggestion strip
                state.onSwitchPage(KeyboardPage.LETTERS)
                state.updateTypingUi(
                    evaluation = SuggestionEvaluation(
                        slots = listOf(
                            SuggestionCandidate("«aitah»", 0f, isLiteralKeep = true, rawCommitText = "aitah"),
                            SuggestionCandidate("aitäh", 1f, isAutoCorrect = true, langCode = BinaryLexicon.LANG_ET),
                            SuggestionCandidate("aida", 0.5f, langCode = BinaryLexicon.LANG_ET),
                        ),
                        centerIndex = 1,
                        autoCommitCandidate = SuggestionCandidate("aitäh", 1f, isAutoCorrect = true),
                    ),
                    hasComposing = true,
                    proofreadState = AiProofreadUiState.READY,
                )
                keyboardView.refreshLayout()
                keyboardView.draw(canvas)

                // 2. SYMBOLS_1
                state.onSwitchPage(KeyboardPage.SYMBOLS_1)
                keyboardView.refreshLayout()
                keyboardView.draw(canvas)

                // 3. NUMPAD
                state.onSwitchPage(KeyboardPage.NUMPAD)
                keyboardView.refreshLayout()
                keyboardView.draw(canvas)

                // 4. Clipboard panel
                state.onSwitchPage(KeyboardPage.LETTERS)
                clipboard.onTextSystemClip("Smoke clipboard entry", 1_000L, isChangeEvent = true)
                state.toggleClipboardPanel()
                keyboardView.refreshLayout()
                keyboardView.draw(canvas)

                // 4b. Templates panel (same fixed height, Bookmark icon highlight, 2-line preview)
                state.toggleTemplatesPanel()
                keyboardView.refreshLayout()
                keyboardView.draw(canvas)

                // 5. Active voice panel (LISTENING + amplitude 0.2f -> exercises RadialGradient glow/wave)
                state.updateVoiceUiState(
                    visible = true,
                    phase = VoicePhase.LISTENING,
                    amplitude = 0.2f,
                )
                keyboardView.refreshLayout()
                keyboardView.draw(canvas)

                // Detached KeyPopupOverlay safety
                popupOverlay.showTapPreview(keyboardView, RectBox(10f, 10f, 80f, 80f), "a")
                popupOverlay.hide()
                popupOverlay.dismiss()
            } finally {
                state.hideVoicePanel()
                keyboardView.onVoiceUiUpdated()
                keyboardView.resetTouchState()
                popupOverlay.dismiss()
                bitmap?.recycle()
            }
        }
    }

    @Test
    fun symbolsKeyDragAndTwoHandChordingOnRealKeyboardView() {
        val dm = appContext.resources.displayMetrics
        val displayWidthPx = dm.widthPixels
        val displayHeightPx = dm.heightPixels
        assertTrue(displayWidthPx > 0 && displayHeightPx > 0)

        instrumentation.runOnMainSync {
            val state = KeyboardState()
            val clipboard = ClipboardController()
            val autofill = InlineAutofillController()
            val committed = mutableListOf<String>()
            var spaceCount = 0
            var backspaceCount = 0
            var enterCount = 0
            var trackpadActive = false
            var trackpadSteps = 0
            lateinit var keyboardView: KeyboardView

            val listener = object : KeyboardView.Listener {
                override fun onKeyAction(
                    action: KeyAction,
                    touchXPx: Float,
                    touchYPx: Float,
                    viewWidthPx: Float,
                    density: Float,
                    viewHeightPx: Float,
                    topBarHeightPx: Float,
                ) {
                    when (action) {
                        is KeyAction.CommitText -> {
                            committed += action.text
                            state.onCharacterCommitted()
                        }
                        KeyAction.Space -> {
                            spaceCount++
                            state.onCharacterCommitted()
                        }
                        KeyAction.Backspace -> {
                            backspaceCount++
                            state.onTextModified()
                        }
                        KeyAction.Enter -> {
                            enterCount++
                            state.onTextModified()
                        }
                        KeyAction.Shift -> {
                            state.onShiftPressed()
                            keyboardView.refreshLayout()
                        }
                        KeyAction.ToggleLanguage -> {
                            state.onToggleLanguage()
                            keyboardView.refreshLayout()
                        }
                        KeyAction.SwitchToSymbols1 -> {
                            state.onSwitchPage(KeyboardPage.SYMBOLS_1)
                            keyboardView.refreshLayout()
                        }
                        KeyAction.SwitchToSymbols2 -> {
                            state.onSwitchPage(KeyboardPage.SYMBOLS_2)
                            keyboardView.refreshLayout()
                        }
                        KeyAction.SwitchToLetters -> {
                            state.onSwitchPage(KeyboardPage.LETTERS)
                            keyboardView.refreshLayout()
                        }
                        KeyAction.SwitchToNumpad -> {
                            state.onSwitchPage(KeyboardPage.NUMPAD)
                            keyboardView.refreshLayout()
                        }
                    }
                }

                override fun onCommitText(text: String) {
                    committed += text
                    state.onCharacterCommitted()
                }

                override fun onSuggestionTapped(index: Int) = Unit
                override fun onToggleToolbarExpanded() = Unit
                override fun onCollapseToolbar() = Unit
                override fun onAddWordToDictionary() = Unit
                override fun onTopBarLeftActionTapped() = Unit
                override fun onBackspace(graphemeCount: Int, isRepeat: Boolean): Boolean {
                    backspaceCount += graphemeCount
                    state.onTextModified()
                    return true
                }

                override fun onBackspaceSwipeStart(): Int = 3
                override fun onBackspaceSwipeUpdate(step: Int): Boolean = true
                override fun onBackspaceSwipeEnd(commit: Boolean) = Unit
                override fun onSpaceTrackpadStart(selectMode: Boolean): InputController.TrackpadBounds {
                    trackpadActive = true
                    return InputController.TrackpadBounds()
                }

                override fun onSpaceTrackpadSelectModeChanged(selectMode: Boolean): InputController.TrackpadBounds =
                    InputController.TrackpadBounds()

                override fun onSpaceTrackpadStep(direction: Int): Boolean {
                    trackpadSteps += direction
                    return true
                }

                override fun onSpaceTrackpadEnd() {
                    trackpadActive = false
                }

                override fun onShiftHoldActivated(): Boolean {
                    val changed = state.onShiftHoldActivated()
                    if (changed) keyboardView.refreshLayout()
                    return changed
                }

                override fun onShiftReleased(cancelled: Boolean, allowSelectionCaseCycle: Boolean) {
                    if (state.onShiftReleased(cancelled = cancelled)) {
                        keyboardView.refreshLayout()
                    }
                }

                override fun onAiTranslateSelected(target: AiTranslateTarget) = Unit
                override fun onSelectionCopyTapped() = Unit
                override fun onSelectionCutTapped() = Unit

                override fun onSymbolsHoldStarted(): Boolean {
                    val started = state.onSymbolsHoldStarted()
                    keyboardView.refreshLayout()
                    return started
                }

                override fun onSymbolsHoldActivated() {
                    state.onSymbolsHoldActivated()
                }

                override fun onSymbolsReleased(cancelled: Boolean) {
                    if (state.onSymbolsReleased(cancelled = cancelled)) {
                        keyboardView.refreshLayout()
                    }
                }

                override fun onStartVoiceInput() = Unit
                override fun onVoiceMicTapped() = Unit
                override fun onVoiceCloseTapped() = Unit
                override fun onVoiceEnterTapped() = Unit
                override fun onOpenSettings() = Unit
                override fun onQuickPasteTapped() = Unit
                override fun onToggleClipboardPanel() = Unit
                override fun onClipboardEntryTapped(entry: ClipboardEntry) = Unit
                override fun onClipboardEntryDeleted(entryId: Long) = Unit
                override fun onClipboardClearAll() = Unit
                override fun onToggleTemplatesPanel() = Unit
                override fun onTemplateEntryTapped(entry: TemplateEntry) = Unit
                override fun onOpenTemplatesManager() = Unit
            }

            keyboardView = KeyboardView(
                context = appContext,
                state = state,
                clipboardController = clipboard,
                inlineAutofillController = autofill,
                listener = listener,
            )
            keyboardView.measure(
                View.MeasureSpec.makeMeasureSpec(displayWidthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(displayHeightPx, View.MeasureSpec.AT_MOST),
            )
            val measuredHeight = keyboardView.measuredHeight
            keyboardView.layout(0, 0, displayWidthPx, measuredHeight)
            val drawBitmap = createBitmap(displayWidthPx, measuredHeight)
            val canvas = Canvas(drawBitmap)

            fun keyCenter(
                page: KeyboardPage,
                predicate: (KeySpec) -> Boolean,
            ): Pair<Float, Float> {
                val m = Theme.resolveMetrics(appContext, state.heightPreset)
                val keys = LayoutEngine.computeKeys(
                    rows = Layouts.buildRows(state.language, page, state.shiftState, m, displayWidthPx / dm.density),
                    totalWidthPx = displayWidthPx.toFloat(),
                    density = dm.density,
                    metrics = m,
                )
                val found = requireNotNull(keys.firstOrNull { predicate(it.spec) }) {
                    "Key not found on $page"
                }
                return found.drawRect.centerX to found.drawRect.centerY
            }

            fun dispatchMulti(
                downTime: Long,
                eventTime: Long,
                action: Int,
                pointers: List<Triple<Int, Float, Float>>,
            ) {
                val props = Array(pointers.size) { i ->
                    MotionEvent.PointerProperties().apply {
                        id = pointers[i].first
                        toolType = MotionEvent.TOOL_TYPE_FINGER
                    }
                }
                val coords = Array(pointers.size) { i ->
                    MotionEvent.PointerCoords().apply {
                        x = pointers[i].second
                        y = pointers[i].third
                        pressure = 1f
                        size = 1f
                    }
                }
                val ev = MotionEvent.obtain(
                    downTime,
                    eventTime,
                    action,
                    pointers.size,
                    props,
                    coords,
                    0,
                    0,
                    1f,
                    1f,
                    0,
                    0,
                    0,
                    0,
                )
                try {
                    keyboardView.onTouchEvent(ev)
                    keyboardView.draw(canvas)
                } finally {
                    ev.recycle()
                }
            }

            try {
                val (symKeyX, symKeyY) = keyCenter(KeyboardPage.LETTERS) { it.action == KeyAction.SwitchToSymbols1 }
                val (sym2SwitchX, sym2SwitchY) = keyCenter(KeyboardPage.SYMBOLS_1) { it.action == KeyAction.SwitchToSymbols2 }
                val (numpadKeyX, numpadKeyY) = keyCenter(KeyboardPage.SYMBOLS_1) { it.action == KeyAction.SwitchToNumpad }
                val (ampX, ampY) = keyCenter(KeyboardPage.SYMBOLS_1) { it.label == "&" }
                val (atX, atY) = keyCenter(KeyboardPage.SYMBOLS_1) { it.label == "@" }
                val (lparenX, lparenY) = keyCenter(KeyboardPage.SYMBOLS_1) { it.label == "(" }
                val (rparenX, rparenY) = keyCenter(KeyboardPage.SYMBOLS_1) { it.label == ")" }
                val (symSpaceX, symSpaceY) = keyCenter(KeyboardPage.SYMBOLS_1) { it.action == KeyAction.Space }
                val (symBsX, symBsY) = keyCenter(KeyboardPage.SYMBOLS_1) { it.action == KeyAction.Backspace }
                val (symEnterX, symEnterY) = keyCenter(KeyboardPage.SYMBOLS_1) { it.action == KeyAction.Enter }
                val (degX, degY) = keyCenter(KeyboardPage.SYMBOLS_2) { it.label == "°" }
                val (sym2Back1X, sym2Back1Y) = keyCenter(KeyboardPage.SYMBOLS_2) { it.action == KeyAction.SwitchToSymbols1 }
                val (letterAX, letterAY) = keyCenter(KeyboardPage.LETTERS) { it.label == "a" }

                var t = SystemClock.uptimeMillis()

                // 1. Normal quick tap on #1?: switches on DOWN and stays on SYMBOLS_1 on UP
                dispatchMulti(t, t, MotionEvent.ACTION_DOWN, listOf(Triple(0, symKeyX, symKeyY)))
                assertEquals(KeyboardPage.SYMBOLS_1, state.page)
                dispatchMulti(t, t + 40, MotionEvent.ACTION_UP, listOf(Triple(0, symKeyX, symKeyY)))
                assertEquals(KeyboardPage.SYMBOLS_1, state.page)
                assertTrue(committed.isEmpty())

                // Return to LETTERS for gesture tests
                state.onSwitchPage(KeyboardPage.LETTERS)
                keyboardView.refreshLayout()

                // 2. 1-finger drag across =\< onto & then @ commits @ and returns to LETTERS
                t += 200
                dispatchMulti(t, t, MotionEvent.ACTION_DOWN, listOf(Triple(0, symKeyX, symKeyY)))
                assertEquals(KeyboardPage.SYMBOLS_1, state.page)
                dispatchMulti(t, t + 20, MotionEvent.ACTION_MOVE, listOf(Triple(0, sym2SwitchX, sym2SwitchY)))
                assertEquals("Crossing =\\< during drag must not switch page", KeyboardPage.SYMBOLS_1, state.page)
                dispatchMulti(t, t + 40, MotionEvent.ACTION_MOVE, listOf(Triple(0, ampX, ampY)))
                dispatchMulti(t, t + 60, MotionEvent.ACTION_MOVE, listOf(Triple(0, atX, atY)))
                dispatchMulti(t, t + 80, MotionEvent.ACTION_UP, listOf(Triple(0, atX, atY)))
                assertEquals(listOf("@"), committed)
                assertEquals(KeyboardPage.LETTERS, state.page)

                // 3. 1-finger drag cancel: drag onto @, then back to ABC corner -> commits nothing, returns to LETTERS
                committed.clear()
                t += 200
                dispatchMulti(t, t, MotionEvent.ACTION_DOWN, listOf(Triple(0, symKeyX, symKeyY)))
                dispatchMulti(t, t + 30, MotionEvent.ACTION_MOVE, listOf(Triple(0, atX, atY)))
                dispatchMulti(t, t + 60, MotionEvent.ACTION_MOVE, listOf(Triple(0, symKeyX, symKeyY)))
                dispatchMulti(t, t + 90, MotionEvent.ACTION_UP, listOf(Triple(0, symKeyX, symKeyY)))
                assertTrue("Dragging back to #1?/ABC must cancel commit", committed.isEmpty())
                assertEquals(KeyboardPage.LETTERS, state.page)

                // 4. 1-finger drag cancel onto Space -> commits nothing, no space, returns to LETTERS
                t += 200
                dispatchMulti(t, t, MotionEvent.ACTION_DOWN, listOf(Triple(0, symKeyX, symKeyY)))
                dispatchMulti(t, t + 30, MotionEvent.ACTION_MOVE, listOf(Triple(0, atX, atY)))
                dispatchMulti(t, t + 60, MotionEvent.ACTION_MOVE, listOf(Triple(0, symSpaceX, symSpaceY)))
                dispatchMulti(t, t + 90, MotionEvent.ACTION_UP, listOf(Triple(0, symSpaceX, symSpaceY)))
                assertTrue(committed.isEmpty())
                assertEquals(0, spaceCount)
                assertEquals(KeyboardPage.LETTERS, state.page)

                // 5. Left-edge ACTION_CANCEL immediately after DOWN rolls back to LETTERS
                t += 200
                dispatchMulti(t, t, MotionEvent.ACTION_DOWN, listOf(Triple(0, symKeyX, symKeyY)))
                assertEquals(KeyboardPage.SYMBOLS_1, state.page)
                dispatchMulti(t, t + 15, MotionEvent.ACTION_CANCEL, listOf(Triple(0, symKeyX, symKeyY)))
                assertEquals(KeyboardPage.LETTERS, state.page)
                assertFalse(state.isSymbolsHeld)

                // 6. Two-hand chording: hold #1? (ptr 0), type ( + ) + Space + Backspace + Enter + =\< + ° + #1? + &
                t += 200
                dispatchMulti(t, t, MotionEvent.ACTION_DOWN, listOf(Triple(0, symKeyX, symKeyY)))
                assertEquals(KeyboardPage.SYMBOLS_1, state.page)

                fun chordTap(x: Float, y: Float) {
                    t += 30
                    dispatchMulti(
                        t,
                        t,
                        MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                        listOf(Triple(0, symKeyX, symKeyY), Triple(1, x, y)),
                    )
                    t += 25
                    dispatchMulti(
                        t,
                        t,
                        MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                        listOf(Triple(0, symKeyX, symKeyY), Triple(1, x, y)),
                    )
                }

                chordTap(lparenX, lparenY)
                chordTap(rparenX, rparenY)
                chordTap(symSpaceX, symSpaceY)
                chordTap(symBsX, symBsY)
                chordTap(symEnterX, symEnterY)
                chordTap(sym2SwitchX, sym2SwitchY)
                assertEquals(KeyboardPage.SYMBOLS_2, state.page)
                chordTap(degX, degY)
                chordTap(sym2Back1X, sym2Back1Y)
                assertEquals(KeyboardPage.SYMBOLS_1, state.page)
                chordTap(ampX, ampY)

                // Release ptr 0 -> returns cleanly to LETTERS
                t += 30
                dispatchMulti(t, t, MotionEvent.ACTION_UP, listOf(Triple(0, symKeyX, symKeyY)))
                assertEquals(listOf("(", ")", "°", "&"), committed)
                assertEquals(1, spaceCount)
                assertEquals(1, backspaceCount)
                assertEquals(1, enterCount)
                assertEquals(KeyboardPage.LETTERS, state.page)

                // 7. Overlapping lift during two-hand chording: ptr 0 releases #1? BEFORE ptr 1 releases @
                committed.clear()
                t += 200
                dispatchMulti(t, t, MotionEvent.ACTION_DOWN, listOf(Triple(0, symKeyX, symKeyY)))
                dispatchMulti(
                    t,
                    t + 25,
                    MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    listOf(Triple(0, symKeyX, symKeyY), Triple(1, atX, atY)),
                )
                // Lift ptr 0 (index 0) first -> commits @ immediately and switches back to LETTERS
                dispatchMulti(
                    t,
                    t + 50,
                    MotionEvent.ACTION_POINTER_UP or (0 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    listOf(Triple(0, symKeyX, symKeyY), Triple(1, atX, atY)),
                )
                assertEquals(listOf("@"), committed)
                assertEquals(KeyboardPage.LETTERS, state.page)
                // Slight jiggle & lift of ptr 1 must NOT commit a stray letter
                dispatchMulti(t, t + 65, MotionEvent.ACTION_MOVE, listOf(Triple(1, atX + 20f, atY)))
                dispatchMulti(t, t + 80, MotionEvent.ACTION_UP, listOf(Triple(1, atX + 20f, atY)))
                assertEquals(listOf("@"), committed)

                // 8. Overlapping lift during Space trackpad: releasing #1? mid-scrub keeps trackpad alive & drawn
                trackpadSteps = 0
                t += 200
                dispatchMulti(t, t, MotionEvent.ACTION_DOWN, listOf(Triple(0, symKeyX, symKeyY)))
                dispatchMulti(
                    t,
                    t + 25,
                    MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    listOf(Triple(0, symKeyX, symKeyY), Triple(1, symSpaceX, symSpaceY)),
                )
                val scrubX1 = symSpaceX + 40f * dm.density
                dispatchMulti(
                    t,
                    t + 50,
                    MotionEvent.ACTION_MOVE,
                    listOf(Triple(0, symKeyX, symKeyY), Triple(1, scrubX1, symSpaceY)),
                )
                assertTrue("Space trackpad must activate during chording", trackpadActive)
                // Lift ptr 0 mid-scrub -> returns to LETTERS while trackpad continues smoothly
                dispatchMulti(
                    t,
                    t + 75,
                    MotionEvent.ACTION_POINTER_UP or (0 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    listOf(Triple(0, symKeyX, symKeyY), Triple(1, scrubX1, symSpaceY)),
                )
                assertEquals(KeyboardPage.LETTERS, state.page)
                assertTrue("Trackpad must survive #1? release mid-scrub", trackpadActive)
                val scrubX2 = scrubX1 + 25f * dm.density
                dispatchMulti(t, t + 95, MotionEvent.ACTION_MOVE, listOf(Triple(1, scrubX2, symSpaceY)))
                dispatchMulti(t, t + 115, MotionEvent.ACTION_UP, listOf(Triple(1, scrubX2, symSpaceY)))
                assertFalse(trackpadActive)
                assertTrue("Expected positive trackpad steps, got $trackpadSteps", trackpadSteps > 0)

                // 9. Fast roll: ptr 0 on letter 'a', ptr 1 down on #1? -> commits 'a', arms #1?, drag to '&'
                committed.clear()
                t += 200
                dispatchMulti(t, t, MotionEvent.ACTION_DOWN, listOf(Triple(0, letterAX, letterAY)))
                dispatchMulti(
                    t,
                    t + 20,
                    MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    listOf(Triple(0, letterAX, letterAY), Triple(1, symKeyX, symKeyY)),
                )
                assertEquals(listOf("a"), committed)
                assertEquals(KeyboardPage.SYMBOLS_1, state.page)
                // Ptr 0 lifts off 'a'; ptr 1 drags onto '&' and releases
                dispatchMulti(
                    t,
                    t + 40,
                    MotionEvent.ACTION_POINTER_UP or (0 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    listOf(Triple(0, letterAX, letterAY), Triple(1, symKeyX, symKeyY)),
                )
                dispatchMulti(t, t + 65, MotionEvent.ACTION_MOVE, listOf(Triple(1, ampX, ampY)))
                dispatchMulti(t, t + 90, MotionEvent.ACTION_UP, listOf(Triple(1, ampX, ampY)))
                assertEquals(listOf("a", "&"), committed)
                assertEquals(KeyboardPage.LETTERS, state.page)

                // 10. Chording + tapping 12/34 (Numpad) lands cleanly on NUMPAD even with overlapping release
                t += 200
                dispatchMulti(t, t, MotionEvent.ACTION_DOWN, listOf(Triple(0, symKeyX, symKeyY)))
                dispatchMulti(
                    t,
                    t + 25,
                    MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    listOf(Triple(0, symKeyX, symKeyY), Triple(1, numpadKeyX, numpadKeyY)),
                )
                dispatchMulti(
                    t,
                    t + 45,
                    MotionEvent.ACTION_POINTER_UP or (0 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    listOf(Triple(0, symKeyX, symKeyY), Triple(1, numpadKeyX, numpadKeyY)),
                )
                dispatchMulti(t, t + 65, MotionEvent.ACTION_UP, listOf(Triple(1, numpadKeyX, numpadKeyY)))
                assertEquals(KeyboardPage.NUMPAD, state.page)
                assertFalse(state.isSymbolsHeld)

                // 11. 1-finger drag + fast 2nd-finger roll onto a letter: commits @, switches to LETTERS, starts 'a'
                state.onSwitchPage(KeyboardPage.LETTERS)
                keyboardView.refreshLayout()
                committed.clear()
                t += 200
                dispatchMulti(t, t, MotionEvent.ACTION_DOWN, listOf(Triple(0, symKeyX, symKeyY)))
                dispatchMulti(t, t + 25, MotionEvent.ACTION_MOVE, listOf(Triple(0, atX, atY)))
                dispatchMulti(
                    t,
                    t + 45,
                    MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    listOf(Triple(0, atX, atY), Triple(1, letterAX, letterAY)),
                )
                assertEquals(listOf("@"), committed)
                assertEquals(KeyboardPage.LETTERS, state.page)
                dispatchMulti(
                    t,
                    t + 65,
                    MotionEvent.ACTION_POINTER_UP or (0 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    listOf(Triple(0, atX, atY), Triple(1, letterAX, letterAY)),
                )
                dispatchMulti(t, t + 85, MotionEvent.ACTION_UP, listOf(Triple(1, letterAX, letterAY)))
                assertEquals(listOf("@", "a"), committed)
                assertEquals(KeyboardPage.LETTERS, state.page)

                // 12. 3-finger fast roll during chording: ptr 0 holds #1?, ptr 1 down '(', ptr 2 down ')' before ptr 1 lifts
                committed.clear()
                t += 200
                dispatchMulti(t, t, MotionEvent.ACTION_DOWN, listOf(Triple(0, symKeyX, symKeyY)))
                dispatchMulti(
                    t,
                    t + 20,
                    MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    listOf(Triple(0, symKeyX, symKeyY), Triple(1, lparenX, lparenY)),
                )
                dispatchMulti(
                    t,
                    t + 35,
                    MotionEvent.ACTION_POINTER_DOWN or (2 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    listOf(Triple(0, symKeyX, symKeyY), Triple(1, lparenX, lparenY), Triple(2, rparenX, rparenY)),
                )
                assertEquals(listOf("("), committed)
                dispatchMulti(
                    t,
                    t + 55,
                    MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    listOf(Triple(0, symKeyX, symKeyY), Triple(1, lparenX, lparenY), Triple(2, rparenX, rparenY)),
                )
                dispatchMulti(
                    t,
                    t + 70,
                    MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    listOf(Triple(0, symKeyX, symKeyY), Triple(2, rparenX, rparenY)),
                )
                assertEquals(listOf("(", ")"), committed)
                assertEquals(KeyboardPage.SYMBOLS_1, state.page)
                dispatchMulti(t, t + 90, MotionEvent.ACTION_UP, listOf(Triple(0, symKeyX, symKeyY)))
                assertEquals(KeyboardPage.LETTERS, state.page)

                // 13. Sliding from adjacent Globe onto #1? switches to SYMBOLS_1 without sticking isSymbolsHeld
                val (globeX, globeY) = keyCenter(KeyboardPage.LETTERS) { it.action == KeyAction.ToggleLanguage }
                t += 200
                dispatchMulti(t, t, MotionEvent.ACTION_DOWN, listOf(Triple(0, globeX, globeY)))
                dispatchMulti(t, t + 25, MotionEvent.ACTION_MOVE, listOf(Triple(0, symKeyX, symKeyY)))
                dispatchMulti(t, t + 50, MotionEvent.ACTION_UP, listOf(Triple(0, symKeyX, symKeyY)))
                assertEquals(KeyboardPage.SYMBOLS_1, state.page)
                assertFalse("Sliding onto #1? must not leave isSymbolsHeld stuck", state.isSymbolsHeld)

                // 14. Russian layout (11-column rows) #1? drag onto ₽ + chording
                state.onSwitchPage(KeyboardPage.LETTERS)
                state.onToggleLanguage()
                keyboardView.refreshLayout()
                assertEquals(Language.RU, state.language)
                val (ruSymX, ruSymY) = keyCenter(KeyboardPage.LETTERS) { it.action == KeyAction.SwitchToSymbols1 }
                val (rubleX, rubleY) = keyCenter(KeyboardPage.SYMBOLS_1) { it.label == "₽" }
                committed.clear()
                t += 200
                dispatchMulti(t, t, MotionEvent.ACTION_DOWN, listOf(Triple(0, ruSymX, ruSymY)))
                assertEquals(KeyboardPage.SYMBOLS_1, state.page)
                dispatchMulti(t, t + 30, MotionEvent.ACTION_MOVE, listOf(Triple(0, rubleX, rubleY)))
                dispatchMulti(t, t + 60, MotionEvent.ACTION_UP, listOf(Triple(0, rubleX, rubleY)))
                assertEquals(listOf("₽"), committed)
                assertEquals(KeyboardPage.LETTERS, state.page)
                assertEquals(Language.RU, state.language)

                // 15. Holding Shift (ptr 0) then tapping #1? (ptr 1) drops Shift hold cleanly and arms #1?
                val (ruShiftX, ruShiftY) = keyCenter(KeyboardPage.LETTERS) { it.action == KeyAction.Shift }
                t += 200
                dispatchMulti(t, t, MotionEvent.ACTION_DOWN, listOf(Triple(0, ruShiftX, ruShiftY)))
                assertTrue(state.isShiftHeld)
                dispatchMulti(
                    t,
                    t + 25,
                    MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    listOf(Triple(0, ruShiftX, ruShiftY), Triple(1, ruSymX, ruSymY)),
                )
                assertFalse(state.isShiftHeld)
                assertTrue(state.isSymbolsHeld)
                assertEquals(KeyboardPage.SYMBOLS_1, state.page)
                // Lift Shift (ptr 0) first, then drag #1? (ptr 1) onto ₽
                committed.clear()
                dispatchMulti(
                    t,
                    t + 45,
                    MotionEvent.ACTION_POINTER_UP or (0 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    listOf(Triple(0, ruShiftX, ruShiftY), Triple(1, ruSymX, ruSymY)),
                )
                dispatchMulti(t, t + 70, MotionEvent.ACTION_MOVE, listOf(Triple(1, rubleX, rubleY)))
                dispatchMulti(t, t + 95, MotionEvent.ACTION_UP, listOf(Triple(1, rubleX, rubleY)))
                assertEquals(listOf("₽"), committed)
                assertEquals(KeyboardPage.LETTERS, state.page)
                assertEquals(ShiftState.LOWER, state.shiftState)
            } finally {
                keyboardView.resetTouchState()
                drawBitmap.recycle()
            }
        }
    }

    private object NoOpKeyboardListener : KeyboardView.Listener {
        override fun onKeyAction(
            action: KeyAction,
            touchXPx: Float,
            touchYPx: Float,
            viewWidthPx: Float,
            density: Float,
            viewHeightPx: Float,
            topBarHeightPx: Float,
        ) = Unit

        override fun onCommitText(text: String) = Unit
        override fun onSuggestionTapped(index: Int) = Unit
        override fun onToggleToolbarExpanded() = Unit
        override fun onCollapseToolbar() = Unit
        override fun onAddWordToDictionary() = Unit
        override fun onTopBarLeftActionTapped() = Unit
        override fun onAiTranslateSelected(target: AiTranslateTarget) = Unit
        override fun onSelectionCopyTapped() = Unit
        override fun onSelectionCutTapped() = Unit
        override fun onBackspace(graphemeCount: Int, isRepeat: Boolean): Boolean = false
        override fun onBackspaceSwipeStart(): Int = 0
        override fun onBackspaceSwipeUpdate(step: Int): Boolean = false
        override fun onBackspaceSwipeEnd(commit: Boolean) = Unit
        override fun onSpaceTrackpadStart(selectMode: Boolean): InputController.TrackpadBounds = InputController.TrackpadBounds()
        override fun onSpaceTrackpadSelectModeChanged(selectMode: Boolean): InputController.TrackpadBounds = InputController.TrackpadBounds()
        override fun onSpaceTrackpadStep(direction: Int): Boolean = false
        override fun onSpaceTrackpadEnd() = Unit
        override fun onShiftHoldActivated(): Boolean = false
        override fun onShiftReleased(cancelled: Boolean, allowSelectionCaseCycle: Boolean) = Unit
        override fun onSymbolsHoldStarted(): Boolean = false
        override fun onSymbolsHoldActivated() = Unit
        override fun onSymbolsReleased(cancelled: Boolean) = Unit
        override fun onStartVoiceInput() = Unit
        override fun onVoiceMicTapped() = Unit
        override fun onVoiceCloseTapped() = Unit
        override fun onVoiceEnterTapped() = Unit
        override fun onOpenSettings() = Unit
        override fun onQuickPasteTapped() = Unit
        override fun onToggleClipboardPanel() = Unit
        override fun onClipboardEntryTapped(entry: ClipboardEntry) = Unit
        override fun onClipboardEntryDeleted(entryId: Long) = Unit
        override fun onClipboardClearAll() = Unit
        override fun onToggleTemplatesPanel() = Unit
        override fun onTemplateEntryTapped(entry: TemplateEntry) = Unit
        override fun onOpenTemplatesManager() = Unit
    }
}
