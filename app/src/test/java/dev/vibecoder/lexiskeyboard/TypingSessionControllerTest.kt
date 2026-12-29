package dev.vibecoder.lexiskeyboard

import java.io.File
import java.io.FileInputStream
import java.nio.channels.FileChannel
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

class TypingSessionControllerTest {

    companion object {
        private lateinit var sharedRuLex: BinaryLexicon
        private lateinit var sharedEnLex: BinaryLexicon
        private lateinit var sharedEtLex: BinaryLexicon
        private lateinit var sharedRuLm: QuantizedMiniLm
        private lateinit var sharedEnLm: QuantizedMiniLm
        private lateinit var sharedEtLm: QuantizedMiniLm

        private fun resolveAssetFile(name: String): File {
            val candidates = listOf(
                File("src/main/assets/$name"),
                File("app/src/main/assets/$name"),
            )
            return candidates.first { it.exists() }
        }

        private fun mapFile(file: File) = FileInputStream(file).channel.use { ch ->
            ch.map(FileChannel.MapMode.READ_ONLY, 0L, ch.size())
        }

        @JvmStatic
        @BeforeClass
        fun loadAssetsOnce() {
            sharedRuLex = BinaryLexicon(mapFile(resolveAssetFile("lexicon_ru.bin")))
            sharedEnLex = BinaryLexicon(mapFile(resolveAssetFile("lexicon_en.bin")))
            sharedEtLex = BinaryLexicon(mapFile(resolveAssetFile("lexicon_et.bin")))
            sharedRuLm = QuantizedMiniLm(mapFile(resolveAssetFile("minilm_ru.bin")))
            sharedEnLm = QuantizedMiniLm(mapFile(resolveAssetFile("minilm_en.bin")))
            sharedEtLm = QuantizedMiniLm(mapFile(resolveAssetFile("minilm_et.bin")))
        }
    }

    private class FakeEditor(initialText: String = "") : TypingSessionController.EditorAccessor {
        private val beforeBuf = StringBuilder(initialText)
        var afterText: String = ""
        var composing: String = ""
            private set

        val visibleText: String
            get() = beforeBuf.toString() + composing + afterText

        override fun textBeforeCursor(maxChars: Int): CharSequence {
            val combined = beforeBuf.toString() + composing
            val start = (combined.length - maxChars).coerceAtLeast(0)
            return combined.substring(start)
        }

        override fun textAfterCursor(maxChars: Int): CharSequence =
            afterText.take(maxChars)

        override fun selectedText(): CharSequence? = null

        override fun fullFieldText(): String = visibleText

        override fun setComposingText(text: String) {
            composing = text
        }

        override fun commitText(text: String) {
            composing = ""
            beforeBuf.append(text)
        }

        override fun finishComposingText() {
            if (composing.isNotEmpty()) {
                beforeBuf.append(composing)
                composing = ""
            }
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
            finishComposingText()
            val delBefore = beforeLength.coerceIn(0, beforeBuf.length)
            if (delBefore > 0) {
                beforeBuf.delete(beforeBuf.length - delBefore, beforeBuf.length)
            }
            val delAfter = afterLength.coerceIn(0, afterText.length)
            if (delAfter > 0) {
                afterText = afterText.substring(delAfter)
            }
        }

        override fun replaceAllText(newText: String) {
            composing = ""
            afterText = ""
            beforeBuf.setLength(0)
            beforeBuf.append(newText)
        }

        override fun beginBatchEdit() = Unit

        override fun endBatchEdit() = Unit
    }

    private class DeterministicScheduler {
        val pending = LinkedHashMap<Runnable, Long>()

        fun schedule(delayMs: Long, task: Runnable) {
            pending[task] = delayMs
        }

        fun cancel(task: Runnable) {
            pending.remove(task)
        }

        fun runAllDue() {
            val snapshot = pending.keys.toList()
            pending.clear()
            for (r in snapshot) r.run()
        }
    }

    private fun newEngine(dict: PersonalDictionary = PersonalDictionary()): PredictionEngine =
        PredictionEngine(
            enLexicon = sharedEnLex,
            etLexicon = sharedEtLex,
            ruLexicon = sharedRuLex,
            enMiniLm = sharedEnLm,
            etMiniLm = sharedEtLm,
            ruMiniLm = sharedRuLm,
            personalDictionary = dict,
        )

    @Test
    fun autocorrectCommitsOnSpaceUndoesInOneBackspaceAndLearnsOnConfirm() {
        val dict = PersonalDictionary()
        val engine = newEngine(dict)
        val editor = FakeEditor()
        val controller = TypingSessionController(getEngine = { engine })

        controller.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT,
            imeOptions = 0,
            language = Language.EN,
            page = KeyboardPage.LETTERS,
            editor = editor,
        )

        // Type lazy Estonian "aitah"
        for (ch in "aitah") {
            controller.onTextKeyCommitted(ch.toString(), editor)
        }
        assertEquals("aitah", editor.composing)
        assertEquals("aitäh", controller.currentEvaluation.autoCommitCandidate?.text)

        // Space auto-commits "aitäh "
        controller.onSpacePressed(editor) { false }
        assertEquals("aitäh ", editor.visibleText)
        assertEquals("", editor.composing)

        // Single Backspace immediately reverts "aitäh " back to active composing "aitah"!
        val handled = controller.onBackspacePressed(editor)
        assertTrue(handled)
        assertEquals("aitah", editor.composing)
        assertEquals("aitah", editor.visibleText)
        assertNull("Autocorrect must stay suppressed right after undo", controller.currentEvaluation.autoCommitCandidate)

        // Pressing Space again commits literal "aitah " and whitelists it in PersonalDictionary
        controller.onSpacePressed(editor) { false }
        assertEquals("aitah ", editor.visibleText)
        assertTrue(dict.isWhitelisted("aitah", BinaryLexicon.LANG_EN))
    }

    @Test
    fun literalGuillemetChipCommitsVerbatimAndPhantomSpaceAbsorbsPunctuation() {
        val dict = PersonalDictionary()
        val engine = newEngine(dict)
        val editor = FakeEditor("Жили были дед да ")
        val controller = TypingSessionController(getEngine = { engine })

        controller.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT,
            imeOptions = 0,
            language = Language.RU,
            page = KeyboardPage.LETTERS,
            editor = editor,
        )

        // Trigger next-word predictions after Space
        val nextEval = engine.predictNextWord(Language.RU, listOf("жили", "были", "дед", "да"), false)
        val babaIdx = nextEval.slots.indexOfFirst { it.text == "баба" }
        assertTrue("Expected 'баба' in next-word slots", babaIdx >= 0)

        // Simulate tapping space to refresh controller evaluation, or typing + suggestion tap
        val editor2 = FakeEditor("Жили были дед ")
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, editor2)
        controller.onTextKeyCommitted("д", editor2)
        controller.onTextKeyCommitted("а", editor2)
        controller.onSpacePressed(editor2) { false }

        val liveBabaIdx = controller.currentEvaluation.slots.indexOfFirst { it.text == "баба" }
        assertTrue("Expected 'баба' in live controller slots: ${controller.currentEvaluation.slots}", liveBabaIdx >= 0)

        // Tap "баба" chip -> commits "баба " with phantom space
        controller.onSuggestionSlotTapped(liveBabaIdx, editor2) { false }
        assertEquals("Жили были дед да баба ", editor2.visibleText)

        // Immediately tapping "!" absorbs the phantom space -> "Жили были дед да баба!"
        controller.onTextKeyCommitted("!", editor2)
        assertEquals("Жили были дед да баба!", editor2.visibleText)

        // Now test tapping the left «typed» literal escape chip
        val editor3 = FakeEditor()
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, editor3)
        for (ch in "еще") controller.onTextKeyCommitted(ch.toString(), editor3)
        assertEquals("«еще»", controller.currentEvaluation.slots[0].text)
        controller.onSuggestionSlotTapped(0, editor3) { false }
        assertEquals("еще ", editor3.visibleText)
        assertTrue(dict.isWhitelisted("еще", BinaryLexicon.LANG_RU))
    }

    @Test
    fun doubleSpacePeriodAndFieldPrivacyRulesBehaveDeterministically() {
        val dict = PersonalDictionary()
        val engine = newEngine(dict)
        val editor = FakeEditor("Привет")
        val controller = TypingSessionController(getEngine = { engine })

        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, editor)
        assertFalse("Double-space period must be OFF by default", controller.doubleSpacePeriodEnabled)

        // Default OFF: two spaces insert two spaces
        controller.onSpacePressed(editor) { false }
        controller.onSpacePressed(editor) { false }
        assertEquals("Привет  ", editor.visibleText)

        // Enabled: two spaces after a word replace with ". "
        val editorDs = FakeEditor("Привет")
        controller.doubleSpacePeriodEnabled = true
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, editorDs)
        controller.onSpacePressed(editorDs) { false }
        val suffix = controller.onSpacePressed(editorDs) { true }
        assertEquals(". ", suffix)
        assertEquals("Привет. ", editorDs.visibleText)

        // Password, Email, URI, NO_SUGGESTIONS, and NUMPAD suppress composing & suggestions
        val suppressedTypes = listOf(
            KeyboardState.TYPE_CLASS_TEXT or AutoCapitalizer.TYPE_TEXT_VARIATION_PASSWORD,
            KeyboardState.TYPE_CLASS_TEXT or AutoCapitalizer.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            KeyboardState.TYPE_CLASS_TEXT or AutoCapitalizer.TYPE_TEXT_VARIATION_URI,
            KeyboardState.TYPE_CLASS_TEXT or TypingSessionController.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
        )
        for (inType in suppressedTypes) {
            val pwEditor = FakeEditor()
            controller.onStartInput(inType, 0, Language.EN, KeyboardPage.LETTERS, pwEditor)
            assertFalse(controller.isFieldEligibleForPredictions)
            controller.onTextKeyCommitted("a", pwEditor)
            assertEquals("", pwEditor.composing)
            assertEquals("a", pwEditor.visibleText)
            assertTrue(controller.currentEvaluation.isEmpty)
        }

        // Incognito flag suppresses PersonalDictionary learning
        val incogEditor = FakeEditor()
        controller.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT,
            imeOptions = TypingSessionController.IME_FLAG_NO_PERSONALIZED_LEARNING,
            language = Language.EN,
            page = KeyboardPage.LETTERS,
            editor = incogEditor,
        )
        assertFalse(controller.isPersonalizedLearningAllowed)
        for (ch in "oismae") controller.onTextKeyCommitted(ch.toString(), incogEditor)
        assertEquals("«oismae»", controller.currentEvaluation.slots[0].text)
        controller.onSuggestionSlotTapped(0, incogEditor) { false }
        assertEquals("oismae ", incogEditor.visibleText)
        assertFalse("Incognito session must NOT persist words to PersonalDictionary", dict.isWhitelisted("oismae", BinaryLexicon.LANG_EN))
    }

    private class DirectExecutorService : AbstractExecutorService() {
        private var shutDown = false
        override fun shutdown() {
            shutDown = true
        }
        override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
        override fun isShutdown(): Boolean = shutDown
        override fun isTerminated(): Boolean = shutDown
        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
        override fun execute(command: Runnable) {
            command.run()
        }
    }

    @Test
    fun pauseTriggeredCloudContinuationsAndAiProofreadWithOneTapUndo() {
        var nextHttpPayload = """{"candidates":[{"content":{"parts":[{"text":"[\"баба\", \"старуха\", \"внучка\"]"}]}}]}"""
        var httpCalls = 0
        val requestUrls = mutableListOf<String>()
        val fakeHttp = OkHttpClient.Builder()
            .dispatcher(Dispatcher(DirectExecutorService()))
            .addInterceptor { chain ->
                httpCalls++
                requestUrls.add(chain.request().url.toString())
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(nextHttpPayload.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val assistant = GeminiTextAssistant(
            postToMain = { it() },
            httpClient = fakeHttp,
        )
        val scheduler = DeterministicScheduler()
        val engine = newEngine()
        val controller = TypingSessionController(
            getEngine = { engine },
            assistant = assistant,
            scheduleDelayed = scheduler::schedule,
            cancelScheduled = scheduler::cancel,
        ).apply {
            apiKeyProvider = { "test-gemini-key" }
        }

        val editor = FakeEditor("Жили были дед ")
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, editor)
        assertEquals("Multi-word message with API key enables ✨ READY state", AiProofreadUiState.READY, controller.aiProofreadUiState)

        // 1. Typing before 380 ms pause cancels scheduled cloud continuation so strip never jumps mid-tap
        controller.onTextKeyCommitted("д", editor)
        controller.onTextKeyCommitted("а", editor)
        controller.onSpacePressed(editor) { false }
        assertEquals(1, scheduler.pending.size)
        controller.onTextKeyCommitted("и", editor)
        assertEquals("Typing a letter must cancel pending 380ms cloud timer immediately", 0, scheduler.pending.size)
        assertEquals(0, httpCalls)

        // 2. Idle pause after Space fires cloud continuation and merges into 3-slot strip
        controller.onBackspacePressed(editor) // clear 'и'
        controller.onSpacePressed(editor) { false }
        scheduler.runAllDue()
        assertTrue(httpCalls >= 1)
        assertTrue(
            "Expected continuation request to target ${GeminiTextAssistant.CONTINUATION_MODEL}: $requestUrls",
            requestUrls.last().contains("/models/${GeminiTextAssistant.CONTINUATION_MODEL}:generateContent"),
        )
        assertTrue(
            "Expected cloud continuation 'старуха' merged into slots: ${controller.currentEvaluation.slots}",
            controller.currentEvaluation.slots.any { it.text == "старуха" },
        )

        // 3. Tapping ✨ AI Proofread fixes message in 1 tap and exposes 1-tap Undo (ignoring thought parts)
        val messyEditor = FakeEditor("привет калвиатура еще не оаботает")
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, messyEditor)
        assertEquals(AiProofreadUiState.READY, controller.aiProofreadUiState)

        nextHttpPayload = """{"candidates":[{"content":{"parts":[{"thought":true,"text":"internal reasoning"},{"text":"Привет, клавиатура ещё не работает."}]}}]}"""
        assertTrue(controller.onTopLeftAiOrSettingsTapped(messyEditor))
        assertTrue(
            "Expected proofread request to target ${GeminiTextAssistant.PROOFREAD_MODEL}: $requestUrls",
            requestUrls.last().contains("/models/${GeminiTextAssistant.PROOFREAD_MODEL}:generateContent"),
        )
        assertEquals("Привет, клавиатура ещё не работает.", messyEditor.visibleText)
        assertEquals(AiProofreadUiState.UNDO_AVAILABLE, controller.aiProofreadUiState)
        assertTrue(
            GeminiTextAssistant.buildContinuationRequestJson("hello world", Language.EN)
                .contains("\"thinkingLevel\":\"minimal\""),
        )
        assertTrue(
            GeminiTextAssistant.buildProofreadRequestJson("hello world", Language.EN)
                .contains("\"thinkingLevel\":\"minimal\""),
        )

        // 1-tap Backspace restores exact original pre-proofread text!
        assertTrue(controller.onBackspacePressed(messyEditor))
        assertEquals("привет калвиатура еще не оаботает", messyEditor.visibleText)
        assertEquals(AiProofreadUiState.READY, controller.aiProofreadUiState)
    }

    @Test
    fun selectionUpdateEchoAfterLongSuggestionPreservesPhantomSpaceAndUndo() {
        val engine = newEngine()
        val editor = FakeEditor()
        val controller = TypingSessionController(getEngine = { engine })

        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, editor)
        for (ch in "Keyb") {
            controller.onTextKeyCommitted(ch.toString(), editor)
        }
        val kbIdx = controller.currentEvaluation.centerIndex
        assertEquals("Keyboard", controller.currentEvaluation.slots[kbIdx].text)

        // Commit "Keyboard " (+5 chars beyond "Keyb")
        controller.onSuggestionSlotTapped(kbIdx, editor) { false }
        assertEquals("Keyboard ", editor.visibleText)

        // Simulate Android's asynchronous onUpdateSelection(4 -> 9) echo for our own commit
        controller.onSelectionUpdated(
            oldSelStart = 4,
            oldSelEnd = 4,
            newSelStart = 9,
            newSelEnd = 9,
            candidatesStart = -1,
            candidatesEnd = -1,
            editor = editor,
        )

        // Phantom space MUST still be absorbed before '.'
        controller.onTextKeyCommitted(".", editor)
        assertEquals("Keyboard.", editor.visibleText)

        // Now verify an actual external cursor jump clears phantom space & undo state
        val editor2 = FakeEditor()
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, editor2)
        for (ch in "Keyb") {
            controller.onTextKeyCommitted(ch.toString(), editor2)
        }
        controller.onSuggestionSlotTapped(controller.currentEvaluation.centerIndex, editor2) { false }
        assertEquals("Keyboard ", editor2.visibleText)

        // External jump to middle of field where textBeforeCursor no longer matches "Keyboard "
        editor2.replaceAllText("Yo ")
        controller.onSelectionUpdated(
            oldSelStart = 9,
            oldSelEnd = 9,
            newSelStart = 3,
            newSelEnd = 3,
            candidatesStart = -1,
            candidatesEnd = -1,
            editor = editor2,
        )
        // Because phantom space was cleared by the external jump, '.' keeps the space before it
        controller.onTextKeyCommitted(".", editor2)
        assertEquals("Yo .", editor2.visibleText)
    }

    @Test
    fun backspacePastSpaceReattachesWordForContinuationWithoutLearningUntouchedWord() {
        val dict = PersonalDictionary()
        val engine = newEngine(dict)
        val editor = FakeEditor()
        val controller = TypingSessionController(getEngine = { engine })

        controller.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT,
            imeOptions = 0,
            language = Language.RU,
            page = KeyboardPage.LETTERS,
            editor = editor,
        )

        // Exact reported scenario: "чело" -> Space -> Backspace -> "в" -> "человек"
        for (ch in "чело") {
            controller.onTextKeyCommitted(ch.toString(), editor)
        }
        assertEquals("чело", editor.composing)
        controller.onSpacePressed(editor) { false }
        assertEquals("чело ", editor.visibleText)
        assertEquals("", editor.composing)

        val handled = controller.onBackspacePressed(editor)
        assertTrue(handled)
        assertEquals("чело", editor.composing)
        assertEquals("чело", editor.visibleText)
        assertTrue(
            "Expected 'человек' in suggestions after backspacing space: ${controller.currentEvaluation.slots}",
            controller.currentEvaluation.slots.any { it.text.equals("человек", ignoreCase = true) },
        )

        controller.onTextKeyCommitted("в", editor)
        assertEquals("челов", editor.composing)
        assertEquals("челов", editor.visibleText)
        val chelovekIdx = controller.currentEvaluation.slots.indexOfFirst {
            it.text.equals("человек", ignoreCase = true)
        }
        assertTrue(
            "Expected 'человек' in suggestions for 'челов': ${controller.currentEvaluation.slots}",
            chelovekIdx >= 0,
        )
        controller.onSuggestionSlotTapped(chelovekIdx, editor) { false }
        assertEquals("человек ", editor.visibleText)

        // Backspacing space and immediately pressing Space again must NOT pollute PersonalDictionary
        val editor2 = FakeEditor()
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, editor2)
        for (ch in "чело") {
            controller.onTextKeyCommitted(ch.toString(), editor2)
        }
        controller.onSpacePressed(editor2) { false }
        assertTrue(controller.onBackspacePressed(editor2))
        assertEquals("чело", editor2.composing)
        controller.onSpacePressed(editor2) { false }
        assertEquals("чело ", editor2.visibleText)
        assertFalse(
            "Untouched re-composed word must not be whitelisted on Space",
            dict.isWhitelisted("чело", BinaryLexicon.LANG_RU),
        )
    }

    @Test
    fun typingAtEndOfCommittedWordAndBackspacingPunctuationReattachTrailingWord() {
        val engine = newEngine()
        val controller = TypingSessionController(getEngine = { engine })

        // Continue typing at end of already-committed word without pressing Backspace
        val editor = FakeEditor("чело")
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, editor)
        controller.onTextKeyCommitted("в", editor)
        assertEquals("челов", editor.composing)
        assertEquals("челов", editor.visibleText)
        assertTrue(
            "Expected 'человек' in suggestions for 'челов': ${controller.currentEvaluation.slots}",
            controller.currentEvaluation.slots.any { it.text.equals("человек", ignoreCase = true) },
        )

        // Backspacing punctuation right after a word re-composes it, next Backspace deletes last char
        val editor2 = FakeEditor("Привет чело.")
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, editor2)
        assertTrue(controller.onBackspacePressed(editor2))
        assertEquals("чело", editor2.composing)
        assertEquals("Привет чело", editor2.visibleText)
        assertTrue(controller.onBackspacePressed(editor2))
        assertEquals("чел", editor2.composing)
        assertEquals("Привет чел", editor2.visibleText)
    }

    @Test
    fun midWordCursorAndScriptBoundaryGuardsPreventUnsafeRecomposition() {
        val engine = newEngine()
        val controller = TypingSessionController(getEngine = { engine })

        // Mid-word cursor: typing commits without composing; Backspace returns false
        val midEditor = FakeEditor("чело").apply { afterText = "век" }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, midEditor)
        controller.onTextKeyCommitted("х", midEditor)
        assertEquals("", midEditor.composing)
        assertEquals("челохвек", midEditor.visibleText)
        assertFalse(controller.onBackspacePressed(midEditor))

        // Latin word on RU layout is not re-composed
        val latinOnRu = FakeEditor("hello ")
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, latinOnRu)
        assertFalse(controller.onBackspacePressed(latinOnRu))
        assertEquals("", latinOnRu.composing)

        // Digits, underscores, and trailing quotes prevent re-composition
        val nonWords = listOf("123abc ", "foo_bar ", "'hello' ")
        for (sample in nonWords) {
            val ed = FakeEditor(sample)
            controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, ed)
            assertFalse("Expected no re-compose for '$sample'", controller.onBackspacePressed(ed))
            assertEquals("", ed.composing)
        }

        // Apostrophe inside English word IS re-composed on Backspace
        val enContraction = FakeEditor("don't ")
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, enContraction)
        assertTrue(controller.onBackspacePressed(enContraction))
        assertEquals("don't", enContraction.composing)
        assertEquals("don't", enContraction.visibleText)

        // Trailing apostrophe before typing next letter IS re-composed on EN layout
        val enTrailingApos = FakeEditor("don'")
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, enTrailingApos)
        controller.onTextKeyCommitted("t", enTrailingApos)
        assertEquals("don't", enTrailingApos.composing)
        assertEquals("don't", enTrailingApos.visibleText)
    }

    @Test
    fun asyncSelectionEchoesAfterRecomposePreserveComposingWhileExternalJumpClearsIt() {
        val engine = newEngine()
        val editor = FakeEditor()
        val controller = TypingSessionController(getEngine = { engine })

        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, editor)
        for (ch in "чело") {
            controller.onTextKeyCommitted(ch.toString(), editor)
        }
        controller.onSpacePressed(editor) { false }
        assertTrue(controller.onBackspacePressed(editor))
        assertEquals("чело", editor.composing)

        // Delayed (-1, -1) echo from Space's commitText("чело ") must not wipe composing
        controller.onSelectionUpdated(
            oldSelStart = 4,
            oldSelEnd = 5,
            newSelStart = 4,
            newSelEnd = 4,
            candidatesStart = -1,
            candidatesEnd = -1,
            editor = editor,
        )
        assertEquals("чело", controller.activeComposingText)

        // Type 'в' -> composing becomes "челов", stale composing echo (0, 4) arrives -> must preserve "челов"
        controller.onTextKeyCommitted("в", editor)
        assertEquals("челов", editor.composing)
        controller.onSelectionUpdated(
            oldSelStart = 4,
            oldSelEnd = 4,
            newSelStart = 4,
            newSelEnd = 4,
            candidatesStart = 0,
            candidatesEnd = 4,
            editor = editor,
        )
        assertEquals("челов", controller.activeComposingText)

        // Actual external cursor jump must clear composing
        controller.onSelectionUpdated(
            oldSelStart = 5,
            oldSelEnd = 5,
            newSelStart = 1,
            newSelEnd = 1,
            candidatesStart = -1,
            candidatesEnd = -1,
            editor = editor,
        )
        assertFalse(controller.hasActiveComposing)
    }

    @Test
    fun quietSecondUseAutoLearningPromotesRepeatedOovWordsAndSkipsOneOffsOrIncognito() {
        val dict = PersonalDictionary()
        val engine = newEngine(dict)
        val editor = FakeEditor()
        val controller = TypingSessionController(getEngine = { engine })

        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, editor)

        // Known dictionary words ('гидронасос', 'шпилить') must NOT bloat PersonalDictionary
        for (ch in "гидронасос") controller.onTextKeyCommitted(ch.toString(), editor)
        controller.onSpacePressed(editor) { false }
        for (ch in "гидронасос") controller.onTextKeyCommitted(ch.toString(), editor)
        controller.onSpacePressed(editor) { false }
        assertEquals(0, dict.totalLearnedWords())

        // Novel OOV word ('квазитроник'): 1st commit stages only; 2nd commit promotes to PersonalDictionary!
        val novelWord = "квазитроник"
        assertFalse(engine.isKnownDictionaryWord(Language.RU, novelWord))

        for (ch in novelWord) controller.onTextKeyCommitted(ch.toString(), editor)
        controller.onSpacePressed(editor) { false }
        assertTrue(dict.isStagedCandidate(novelWord, BinaryLexicon.LANG_RU))
        assertFalse(dict.isWhitelisted(novelWord, BinaryLexicon.LANG_RU))
        assertEquals(0, dict.totalLearnedWords())

        for (ch in novelWord) controller.onTextKeyCommitted(ch.toString(), editor)
        controller.onSpacePressed(editor) { false }
        assertTrue(dict.isWhitelisted(novelWord, BinaryLexicon.LANG_RU))
        assertEquals(1, dict.totalLearnedWords())

        // Now typing prefix 'квазитр' immediately offers 'квазитроник' in the suggestion strip
        for (ch in "квазитр") controller.onTextKeyCommitted(ch.toString(), editor)
        assertTrue(
            "Expected learned '$novelWord' in suggestions, got ${controller.currentEvaluation.slots.map { it.text }}",
            controller.currentEvaluation.slots.any { it.text == novelWord },
        )
        controller.onSpacePressed(editor) { false }

        // Incognito mode (IME_FLAG_NO_PERSONALIZED_LEARNING) never stages or learns novel words
        val incogEditor = FakeEditor()
        controller.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT,
            imeOptions = TypingSessionController.IME_FLAG_NO_PERSONALIZED_LEARNING,
            language = Language.RU,
            page = KeyboardPage.LETTERS,
            editor = incogEditor,
        )
        repeat(3) {
            for (ch in "нейропульсар") controller.onTextKeyCommitted(ch.toString(), incogEditor)
            controller.onSpacePressed(incogEditor) { false }
        }
        assertFalse(dict.isStagedCandidate("нейропульсар", BinaryLexicon.LANG_RU))
        assertFalse(dict.isWhitelisted("нейропульсар", BinaryLexicon.LANG_RU))
    }

    @Test
    fun fastTypingAvoidsRedundantEditorReadsWhileComposing() {
        val engine = newEngine()
        var beforeReads = 0
        var afterReads = 0
        val delegate = FakeEditor("Привет ")
        val countingEditor = object : TypingSessionController.EditorAccessor by delegate {
            override fun textBeforeCursor(maxChars: Int): CharSequence {
                beforeReads++
                return delegate.textBeforeCursor(maxChars)
            }

            override fun textAfterCursor(maxChars: Int): CharSequence {
                afterReads++
                return delegate.textAfterCursor(maxChars)
            }
        }
        val controller = TypingSessionController(getEngine = { engine }).apply {
            apiKeyProvider = { "cached-key" }
        }
        controller.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT,
            imeOptions = 0,
            language = Language.RU,
            page = KeyboardPage.LETTERS,
            editor = countingEditor,
        )

        // First letter snapshots the prefix before composing once
        controller.onTextKeyCommitted("к", countingEditor)
        val readsAfterFirstLetterBefore = beforeReads
        val readsAfterFirstLetterAfter = afterReads

        // Letters 2..N of the same composing word must perform ZERO extra textBeforeCursor/textAfterCursor IPCs
        for (ch in "лавиатура") {
            controller.onTextKeyCommitted(ch.toString(), countingEditor)
        }
        assertEquals(
            "Expected zero additional textBeforeCursor IPC reads for letters 2..N of a composing word",
            readsAfterFirstLetterBefore,
            beforeReads,
        )
        assertEquals(
            "Expected zero additional textAfterCursor IPC reads for letters 2..N of a composing word",
            readsAfterFirstLetterAfter,
            afterReads,
        )
        assertEquals(AiProofreadUiState.READY, controller.aiProofreadUiState)

        // Space committing the composing word also reuses the cached prefix without extra IPC reads
        controller.onSpacePressed(countingEditor) { false }
        assertEquals(readsAfterFirstLetterBefore, beforeReads)
        assertEquals(readsAfterFirstLetterAfter, afterReads)
        assertEquals("Привет клавиатура ", delegate.visibleText)
    }

    @Test
    fun directBootLockedStateSuppressesPersonalLearningAndCloudUntilUnlock() {
        val personal = PersonalDictionary(backingPrefs = null)
        val engine = newEngine(personal)
        val scheduled = mutableListOf<Runnable>()
        val controller = TypingSessionController(
            getEngine = { engine },
            assistant = null,
            scheduleDelayed = { _, r -> scheduled.add(r) },
            cancelScheduled = { r -> scheduled.remove(r) },
        ).apply {
            userUnlocked = false
            apiKeyProvider = { "dummy-key" }
        }
        val editor = FakeEditor()
        controller.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT,
            imeOptions = 0,
            language = Language.EN,
            page = KeyboardPage.LETTERS,
            editor = editor,
        )

        assertFalse(controller.isPersonalizedLearningAllowed)
        for (ch in "Zyxelnet") {
            controller.onTextKeyCommitted(ch.toString(), editor)
        }
        controller.onSpacePressed(editor) { false }
        for (ch in "Zyxelnet") {
            controller.onTextKeyCommitted(ch.toString(), editor)
        }
        controller.onSpacePressed(editor) { false }
        assertEquals(0, personal.totalLearnedWords())
        assertTrue(scheduled.isEmpty())

        // Once unlocked, learning resumes cleanly
        controller.userUnlocked = true
        assertTrue(controller.isPersonalizedLearningAllowed)
    }

    @Test
    fun personalDictionaryAttachesBackingPrefsOnUnlockAndDiscardsPreUnlockTransients() {
        val backingMap = mutableMapOf<String, Any?>(
            "learned_words_v1" to """[{"w":"Kalamaja","l":2,"c":5}]""",
            "personal_bigrams_v1" to """[{"l":2,"p":"minu","n":"Kalamaja","c":3}]""",
        )
        val fakePrefs = object : android.content.SharedPreferences {
            override fun getAll(): MutableMap<String, *> = backingMap
            override fun getString(key: String?, defValue: String?): String? =
                (backingMap[key] as? String) ?: defValue
            override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
            override fun getInt(key: String?, defValue: Int): Int = (backingMap[key] as? Int) ?: defValue
            override fun getLong(key: String?, defValue: Long): Long = (backingMap[key] as? Long) ?: defValue
            override fun getFloat(key: String?, defValue: Float): Float = (backingMap[key] as? Float) ?: defValue
            override fun getBoolean(key: String?, defValue: Boolean): Boolean =
                (backingMap[key] as? Boolean) ?: defValue
            override fun contains(key: String?): Boolean = backingMap.containsKey(key)
            override fun edit(): android.content.SharedPreferences.Editor =
                object : android.content.SharedPreferences.Editor {
                    private val pending = mutableMapOf<String, Any?>()
                    private val removals = mutableSetOf<String>()
                    private var clearAll = false
                    override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
                    override fun putStringSet(key: String?, values: MutableSet<String>?) = this
                    override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
                    override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
                    override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
                    override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
                    override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
                    override fun clear() = apply { clearAll = true }
                    override fun commit(): Boolean {
                        apply()
                        return true
                    }
                    override fun apply() {
                        if (clearAll) backingMap.clear()
                        removals.forEach { backingMap.remove(it) }
                        backingMap.putAll(pending)
                    }
                }
            override fun registerOnSharedPreferenceChangeListener(
                listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?,
            ) = Unit
            override fun unregisterOnSharedPreferenceChangeListener(
                listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?,
            ) = Unit
        }

        val dict = PersonalDictionary(backingPrefs = null)
        // Transient data added while detached must not survive unlock attachment
        dict.learnWord("SecretLockWord", BinaryLexicon.LANG_EN)
        assertTrue(dict.isWhitelisted("SecretLockWord", BinaryLexicon.LANG_EN))

        assertTrue(dict.attachBackingPrefs(fakePrefs))
        assertFalse(dict.attachBackingPrefs(fakePrefs)) // idempotent
        assertFalse(dict.isWhitelisted("SecretLockWord", BinaryLexicon.LANG_EN))
        assertTrue(dict.isWhitelisted("Kalamaja", BinaryLexicon.LANG_ET))
        assertEquals(listOf("Kalamaja" to 3), dict.nextWordsAfter("minu", BinaryLexicon.LANG_ET))
    }

    @Test
    fun savedCapitalizedPersonalWordAutoRaisesOnSpaceAndRevertsToLowercaseOnUndo() {
        val dict = PersonalDictionary()
        dict.addOrUpdateWord("Padriku")
        val engine = newEngine(dict)
        val editor = FakeEditor("Live on ")
        val controller = TypingSessionController(getEngine = { engine })
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, editor)

        for (ch in "padriku") controller.onTextKeyCommitted(ch.toString(), editor)
        assertEquals("Padriku", controller.currentEvaluation.autoCommitCandidate?.text)
        assertTrue(controller.currentEvaluation.slots.any { it.isLiteralKeep && it.text == "«padriku»" })

        // Space auto-capitalizes to saved "Padriku"
        controller.onSpacePressed(editor) { false }
        assertEquals("Live on Padriku ", editor.visibleText)

        // One-tap Backspace reverts to literal "padriku" and Space confirms lowercase in PersonalDictionary
        assertTrue(controller.onBackspacePressed(editor))
        assertEquals("Live on padriku", editor.visibleText)
        assertNull(controller.currentEvaluation.autoCommitCandidate)

        controller.onSpacePressed(editor) { false }
        assertEquals("Live on padriku ", editor.visibleText)
        assertEquals("padriku", dict.findWord("padriku", BinaryLexicon.LANG_EN)?.display)
    }

    @Test
    fun backspaceRepeatDrainsComposingWordAndNeverReattachesCommittedWords() {
        val engine = newEngine()
        val editor = FakeEditor("Hello ")
        val controller = TypingSessionController(getEngine = { engine })
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, editor)

        for (ch in "wor") {
            controller.onTextKeyCommitted(ch.toString(), editor)
        }
        assertEquals("wor", editor.composing)

        // Repeat tick deleting 2 graphemes leaves "w" composing with 0 remainder
        assertEquals(0, controller.onBackspaceRepeat(editor, 2))
        assertEquals("w", editor.composing)
        assertEquals("Hello w", editor.visibleText)

        // Next repeat tick deleting 2 graphemes clears "w" and returns 1 remainder for direct editor deletion
        assertEquals(1, controller.onBackspaceRepeat(editor, 2))
        assertEquals("", editor.composing)
        assertEquals("Hello ", editor.visibleText)

        // Further repeat ticks with empty composing return full count without re-attaching "Hello"
        assertEquals(2, controller.onBackspaceRepeat(editor, 2))
        assertFalse(controller.hasActiveComposing)
        assertTrue(controller.currentEvaluation.isEmpty)
    }

    @Test
    fun cursorTrackpadFinalizesComposingLiterallyClearsPhantomSpaceAndPreservesAiUndo() {
        val fakeHttp = OkHttpClient.Builder()
            .dispatcher(Dispatcher(DirectExecutorService()))
            .addInterceptor { chain ->
                val payload = """{"candidates":[{"content":{"parts":[{"text":"Hello, world!"}]}}]}"""
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val assistant = GeminiTextAssistant(postToMain = { it() }, httpClient = fakeHttp)
        val scheduler = DeterministicScheduler()
        val engine = newEngine()
        val controller = TypingSessionController(
            getEngine = { engine },
            assistant = assistant,
            scheduleDelayed = scheduler::schedule,
            cancelScheduled = scheduler::cancel,
        ).apply {
            apiKeyProvider = { "test-gemini-key" }
        }

        // 1. Mid-word composing with pending autocorrect ("aitah" -> "aitäh") commits literally on trackpad start
        val editor1 = FakeEditor()
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, editor1)
        for (ch in "aitah") controller.onTextKeyCommitted(ch.toString(), editor1)
        assertEquals("aitah", editor1.composing)
        assertEquals("aitäh", controller.currentEvaluation.autoCommitCandidate?.text)

        controller.onCursorTrackpadStarted(editor1)
        assertEquals("", editor1.composing)
        assertEquals("aitah", editor1.visibleText)
        assertTrue(controller.currentEvaluation.isEmpty)
        controller.onCursorTrackpadFinished(editor1)

        // 2. Active phantom space & scheduled cloud continuation are cleared by trackpad start
        val editor2 = FakeEditor("Hello ")
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, editor2)
        for (ch in "Keyb") controller.onTextKeyCommitted(ch.toString(), editor2)
        controller.onSuggestionSlotTapped(controller.currentEvaluation.centerIndex, editor2) { false }
        assertEquals("Hello Keyboard ", editor2.visibleText)
        assertEquals(1, scheduler.pending.size)

        controller.onCursorTrackpadStarted(editor2)
        assertEquals(0, scheduler.pending.size)
        controller.onCursorTrackpadFinished(editor2)
        // Because phantom space was cleared, typing "." keeps the preceding space
        controller.onTextKeyCommitted(".", editor2)
        assertEquals("Hello Keyboard .", editor2.visibleText)

        // 3. Moving the cursor after ✨ proofread preserves 1-tap Undo (↶)
        val editor3 = FakeEditor("helo wrld")
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, editor3)
        assertTrue(controller.onTopLeftAiOrSettingsTapped(editor3))
        assertEquals("Hello, world!", editor3.visibleText)
        assertEquals(AiProofreadUiState.UNDO_AVAILABLE, controller.aiProofreadUiState)

        controller.onCursorTrackpadStarted(editor3)
        controller.onCursorTrackpadFinished(editor3)
        assertEquals(AiProofreadUiState.UNDO_AVAILABLE, controller.aiProofreadUiState)
        assertTrue(controller.onBackspacePressed(editor3))
        assertEquals("helo wrld", editor3.visibleText)
    }

    @Test
    fun proofreadCancellationUndoGuardMaxTokensAndSymbolsAutocorrect() {
        // 1. parseProofreadResponse rejects truncated MAX_TOKENS output
        val truncatedJson = """{"candidates":[{"finishReason":"MAX_TOKENS","content":{"parts":[{"text":"Hello"}]}}]}"""
        assertNull(GeminiTextAssistant.parseProofreadResponse(truncatedJson, "Hello world"))
        val okJson = """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"Hello, world!"}]}}]}"""
        assertEquals("Hello, world!", GeminiTextAssistant.parseProofreadResponse(okJson, "Hello world"))

        // 2. Typing or cancelPendingAi cancels an in-flight proofread so it cannot stay stuck in LOADING
        val deferredCallbacks = mutableListOf<() -> Unit>()
        val fakeHttp = OkHttpClient.Builder()
            .dispatcher(Dispatcher(DirectExecutorService()))
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(okJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val deferredAssistant = GeminiTextAssistant(
            postToMain = { block -> deferredCallbacks.add(block) },
            httpClient = fakeHttp,
        )
        val controller = TypingSessionController(
            getEngine = { newEngine() },
            assistant = deferredAssistant,
        ).apply { apiKeyProvider = { "test-gemini-key" } }

        val editor = FakeEditor("helo wrld")
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, editor)
        assertTrue(controller.onTopLeftAiOrSettingsTapped(editor))
        assertEquals(AiProofreadUiState.LOADING, controller.aiProofreadUiState)

        // Cancelling via cancelPendingAi (e.g. onOpenSettings) resets LOADING and ignores stale response
        controller.cancelPendingAi(editor)
        assertEquals(AiProofreadUiState.READY, controller.aiProofreadUiState)
        deferredCallbacks.forEach { it() }
        deferredCallbacks.clear()
        assertEquals("helo wrld", editor.visibleText)

        // Typing a character while LOADING also cancels proofread cleanly
        assertTrue(controller.onTopLeftAiOrSettingsTapped(editor))
        assertEquals(AiProofreadUiState.LOADING, controller.aiProofreadUiState)
        controller.onTextKeyCommitted("!", editor)
        assertEquals(AiProofreadUiState.READY, controller.aiProofreadUiState)
        deferredCallbacks.forEach { it() }
        assertEquals("helo wrld!", editor.visibleText)

        // 3. Tapping Undo (↶) does not resurrect sent/cleared text
        val syncAssistant = GeminiTextAssistant(postToMain = { it() }, httpClient = fakeHttp)
        val undoController = TypingSessionController(
            getEngine = { newEngine() },
            assistant = syncAssistant,
        ).apply { apiKeyProvider = { "test-gemini-key" } }
        val chatEditor = FakeEditor("helo wrld")
        undoController.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, chatEditor)
        assertTrue(undoController.onTopLeftAiOrSettingsTapped(chatEditor))
        assertEquals(AiProofreadUiState.UNDO_AVAILABLE, undoController.aiProofreadUiState)
        chatEditor.replaceAllText("") // Host app cleared input after Send
        undoController.onTopLeftAiOrSettingsTapped(chatEditor)
        assertEquals("", chatEditor.visibleText)

        // 4. External cursor jump finishes dangling composing span; Symbols-page '!' auto-corrects composing typo
        val symEditor = FakeEditor()
        undoController.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, symEditor)
        for (ch in "aitah") undoController.onTextKeyCommitted(ch.toString(), symEditor)
        undoController.onLanguageOrPageChanged(Language.EN, KeyboardPage.SYMBOLS_1, symEditor, finalizeComposing = false)
        undoController.onTextKeyCommitted("!", symEditor)
        assertEquals("aitäh!", symEditor.visibleText)

        undoController.onLanguageOrPageChanged(Language.EN, KeyboardPage.LETTERS, symEditor, finalizeComposing = false)
        for (ch in "hel") undoController.onTextKeyCommitted(ch.toString(), symEditor)
        assertEquals("hel", symEditor.composing)
        undoController.onSelectionUpdated(
            oldSelStart = 9,
            oldSelEnd = 9,
            newSelStart = 0,
            newSelEnd = 0,
            candidatesStart = 6,
            candidatesEnd = 9,
            editor = symEditor,
        )
        assertEquals("", symEditor.composing)
    }
}
