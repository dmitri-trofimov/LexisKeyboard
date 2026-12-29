package dev.vibecoder.lexiskeyboard

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.PowerManager
import android.view.KeyEvent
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

                override fun sendDpadHorizontal(moveRight: Boolean) {
                    val code = if (moveRight) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                    realIc.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                    realIc.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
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
        override fun onTopBarLeftActionTapped() = Unit
        override fun onBackspace(graphemeCount: Int, isRepeat: Boolean) = Unit
        override fun onBackspaceSwipeStart(): Int = 0
        override fun onBackspaceSwipeUpdate(step: Int): Boolean = false
        override fun onBackspaceSwipeEnd(commit: Boolean) = Unit
        override fun onSpaceTrackpadStart(): InputController.TrackpadBounds = InputController.TrackpadBounds()
        override fun onSpaceTrackpadStep(direction: Int): Boolean = false
        override fun onSpaceTrackpadEnd() = Unit
        override fun onShiftHoldActivated(): Boolean = false
        override fun onShiftReleased(cancelled: Boolean) = Unit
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
