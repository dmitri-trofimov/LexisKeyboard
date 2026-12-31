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
        var selected: String? = null
        var composing: String = ""
            private set
        var supportsExtractedText: Boolean = true
        var lastSetSelectionRange: Pair<Int, Int>? = null

        val visibleText: String
            get() = beforeBuf.toString() + composing + (selected ?: "") + afterText

        fun setCursor(before: String, after: String) {
            composing = ""
            selected = null
            beforeBuf.setLength(0)
            beforeBuf.append(before)
            afterText = after
        }

        fun setSelectedSlice(before: String, selection: String, after: String) {
            composing = ""
            beforeBuf.setLength(0)
            beforeBuf.append(before)
            selected = selection
            afterText = after
        }

        override fun textBeforeCursor(maxChars: Int): CharSequence {
            val combined = beforeBuf.toString() + composing
            val start = (combined.length - maxChars).coerceAtLeast(0)
            return combined.substring(start)
        }

        override fun textAfterCursor(maxChars: Int): CharSequence =
            afterText.take(maxChars)

        override fun selectedText(): CharSequence? = selected

        override fun fullFieldText(): String? = if (supportsExtractedText) visibleText else null

        override fun selectionRange(): Pair<Int, Int>? {
            val sel = selected
            val start = beforeBuf.length + composing.length
            return if (sel != null) start to (start + sel.length) else start to start
        }

        override fun setSelection(start: Int, end: Int): Boolean {
            val full = visibleText
            val s = minOf(start, end).coerceIn(0, full.length)
            val e = maxOf(start, end).coerceIn(0, full.length)
            composing = ""
            beforeBuf.setLength(0)
            beforeBuf.append(full, 0, s)
            selected = if (e > s) full.substring(s, e) else null
            afterText = full.substring(e)
            lastSetSelectionRange = s to e
            return true
        }

        override fun setComposingText(text: String) {
            selected = null
            composing = text
        }

        override fun commitText(text: String) {
            composing = ""
            selected = null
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
    fun autocorrectCommitsOnSpaceAndPunctuationUndoesInOneBackspaceWithoutLearning() {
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

        // Pressing Space again commits literal "aitah " for this word without adding it to PersonalDictionary
        controller.onSpacePressed(editor) { false }
        assertEquals("aitah ", editor.visibleText)
        assertFalse(dict.isWhitelisted("aitah", BinaryLexicon.LANG_EN))
        assertEquals(0, dict.totalLearnedWords())

        // Punctuation autocorrect ("тебк." -> "тебе.") also reverts cleanly to composing "тебк" without learning
        val ruEditor = FakeEditor()
        controller.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT,
            imeOptions = 0,
            language = Language.RU,
            page = KeyboardPage.LETTERS,
            editor = ruEditor,
        )
        for (ch in "тебк") {
            controller.onTextKeyCommitted(ch.toString(), ruEditor)
        }
        assertEquals("тебе", controller.currentEvaluation.autoCommitCandidate?.text)

        controller.onTextKeyCommitted(".", ruEditor)
        assertEquals("тебе.", ruEditor.visibleText)

        assertTrue(controller.onBackspacePressed(ruEditor))
        assertEquals("тебк", ruEditor.composing)
        assertEquals("тебк", ruEditor.visibleText)
        assertNull(controller.currentEvaluation.autoCommitCandidate)
        assertFalse("Punctuation undo must never silently learn 'тебк'", dict.isWhitelisted("тебк", BinaryLexicon.LANG_RU))

        // Confirming with "." commits literal "тебк." once without polluting PersonalDictionary
        controller.onTextKeyCommitted(".", ruEditor)
        assertEquals("тебк.", ruEditor.visibleText)
        assertFalse(dict.isWhitelisted("тебк", BinaryLexicon.LANG_RU))
        assertEquals(0, dict.totalLearnedWords())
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
    fun oovWordsNeverAutoLearnAndBigramsOnlyRecordKnownOrPersonalWords() {
        val dict = PersonalDictionary()
        val engine = newEngine(dict)
        val editor = FakeEditor()
        val controller = TypingSessionController(getEngine = { engine })

        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, editor)

        // Known 1-letter and multi-letter words record personal bigrams cleanly without bloating learned words
        for (ch in "я") controller.onTextKeyCommitted(ch.toString(), editor)
        controller.onSpacePressed(editor) { false }
        for (ch in "гидронасос") controller.onTextKeyCommitted(ch.toString(), editor)
        controller.onSpacePressed(editor) { false }
        assertEquals(0, dict.totalLearnedWords())
        assertEquals(listOf("гидронасос" to 1), dict.nextWordsAfter("я", BinaryLexicon.LANG_RU))

        // Repeatedly typing novel OOV words (or typos with Space/Backspace/Space) NEVER learns them or records bigrams
        val novelWord = "квазитроник"
        assertFalse(engine.isKnownDictionaryWord(Language.RU, novelWord))
        repeat(3) {
            for (ch in "привет") controller.onTextKeyCommitted(ch.toString(), editor)
            controller.onSpacePressed(editor) { false }
            for (ch in novelWord) controller.onTextKeyCommitted(ch.toString(), editor)
            controller.onSpacePressed(editor) { false }
        }
        assertTrue(controller.onBackspacePressed(editor))
        controller.onSpacePressed(editor) { false }
        assertFalse(dict.isWhitelisted(novelWord, BinaryLexicon.LANG_RU))
        assertEquals(0, dict.totalLearnedWords())
        assertTrue(dict.nextWordsAfter("привет", BinaryLexicon.LANG_RU).isEmpty())

        // With auto-correction off, typo "тебк" still never enters PersonalDictionary or personal bigrams
        controller.autoCorrectEnabled = false
        for (ch in "привет") controller.onTextKeyCommitted(ch.toString(), editor)
        controller.onSpacePressed(editor) { false }
        for (ch in "тебк") controller.onTextKeyCommitted(ch.toString(), editor)
        controller.onSpacePressed(editor) { false }
        assertFalse(dict.isWhitelisted("тебк", BinaryLexicon.LANG_RU))
        assertTrue(dict.nextWordsAfter("привет", BinaryLexicon.LANG_RU).isEmpty())
        controller.autoCorrectEnabled = true

        // Explicit tap on «…» chip DOES whitelist the word and enables bigrams with it
        val ruExplicit = FakeEditor("привет ")
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, ruExplicit)
        for (ch in "тебк") controller.onTextKeyCommitted(ch.toString(), ruExplicit)
        assertEquals("«тебк»", controller.currentEvaluation.slots[0].text)
        controller.onSuggestionSlotTapped(0, ruExplicit) { false }
        assertTrue(dict.isWhitelisted("тебк", BinaryLexicon.LANG_RU))
        assertEquals(listOf("тебк" to 1), dict.nextWordsAfter("привет", BinaryLexicon.LANG_RU))

        // EN + ET layout: valid 1-letter EN ('I', 'a') and Estonian words record bigrams,
        // while single-letter Latin corpus abbreviations ('b', 'x') do NOT
        val enEditor = FakeEditor()
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, enEditor)
        for (word in listOf("I", "love", "b", "x", "tere", "hommikust")) {
            for (ch in word) controller.onTextKeyCommitted(ch.toString(), enEditor)
            controller.onSpacePressed(enEditor) { false }
        }
        assertEquals(listOf("love" to 1), dict.nextWordsAfter("i", BinaryLexicon.LANG_EN))
        assertTrue(dict.nextWordsAfter("love", BinaryLexicon.LANG_EN).isEmpty())
        assertTrue(dict.nextWordsAfter("b", BinaryLexicon.LANG_EN).isEmpty())
        assertTrue(dict.nextWordsAfter("x", BinaryLexicon.LANG_EN).isEmpty())
        assertEquals(listOf("hommikust" to 1), dict.nextWordsAfter("tere", BinaryLexicon.LANG_EN))

        // Bilingual EN -> ET personal bigram ("in Ülemiste") surfaces in EN next-word predictions
        val bilingualEditor = FakeEditor()
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, bilingualEditor)
        for (ch in "in") controller.onTextKeyCommitted(ch.toString(), bilingualEditor)
        controller.onSpacePressed(bilingualEditor) { false }
        for (ch in "ulemiste") controller.onTextKeyCommitted(ch.toString(), bilingualEditor)
        controller.onSpacePressed(bilingualEditor) { false }
        assertEquals("in Ülemiste ", bilingualEditor.visibleText)
        val afterIn = engine.predictNextWord(Language.EN, listOf("in"), capitalizeNext = false)
        assertTrue(
            "Expected bilingual personal bigram 'Ülemiste' after 'in ', got ${afterIn.slots.map { it.text }}",
            afterIn.slots.any { it.text == "Ülemiste" },
        )

        // Multi-word cloud suggestions with digits/punctuation do not stitch non-adjacent words into bogus bigrams
        val cloudFakeHttp = OkHttpClient.Builder()
            .dispatcher(Dispatcher(DirectExecutorService()))
            .addInterceptor { chain ->
                val payload = """{"candidates":[{"content":{"parts":[{"text":"[\"at 5 pm\"]"}]}}]}"""
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val cloudScheduler = DeterministicScheduler()
        val cloudCtrl = TypingSessionController(
            getEngine = { engine },
            assistant = GeminiTextAssistant(postToMain = { it() }, httpClient = cloudFakeHttp),
            scheduleDelayed = cloudScheduler::schedule,
            cancelScheduled = cloudScheduler::cancel,
        ).apply { apiKeyProvider = { "test-key" } }
        val cloudEditor = FakeEditor()
        cloudCtrl.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, cloudEditor)
        for (ch in "meet") cloudCtrl.onTextKeyCommitted(ch.toString(), cloudEditor)
        cloudCtrl.onSpacePressed(cloudEditor) { false }
        cloudScheduler.runAllDue()
        val phraseIdx = cloudCtrl.currentEvaluation.slots.indexOfFirst { it.text == "at 5 pm" }
        assertTrue("Expected cloud phrase 'at 5 pm' in slots", phraseIdx >= 0)
        cloudCtrl.onSuggestionSlotTapped(phraseIdx, cloudEditor) { false }
        assertEquals(listOf("at" to 1), dict.nextWordsAfter("meet", BinaryLexicon.LANG_EN))
        assertTrue(
            "Digit '5' must break adjacency so 'at -> pm' is never recorded",
            dict.nextWordsAfter("at", BinaryLexicon.LANG_EN).isEmpty(),
        )

        // Incognito mode suppresses both explicit «…» learning and bigram recording
        val incogEditor = FakeEditor("привет ")
        controller.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT,
            imeOptions = TypingSessionController.IME_FLAG_NO_PERSONALIZED_LEARNING,
            language = Language.RU,
            page = KeyboardPage.LETTERS,
            editor = incogEditor,
        )
        for (ch in "еще") controller.onTextKeyCommitted(ch.toString(), incogEditor)
        assertEquals("«еще»", controller.currentEvaluation.slots[0].text)
        controller.onSuggestionSlotTapped(0, incogEditor) { false }
        assertFalse(dict.isWhitelisted("еще", BinaryLexicon.LANG_RU))
        assertFalse(dict.nextWordsAfter("привет", BinaryLexicon.LANG_RU).any { it.first == "еще" })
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
        for (ch in "aitah") {
            controller.onTextKeyCommitted(ch.toString(), editor)
        }
        assertEquals("«aitah»", controller.currentEvaluation.slots[0].text)
        controller.onSuggestionSlotTapped(0, editor) { false }
        assertEquals(0, personal.totalLearnedWords())
        assertTrue(scheduled.isEmpty())

        // Once unlocked, explicit «…» learning resumes cleanly
        controller.userUnlocked = true
        assertTrue(controller.isPersonalizedLearningAllowed)
        for (ch in "aitah") {
            controller.onTextKeyCommitted(ch.toString(), editor)
        }
        controller.onSuggestionSlotTapped(0, editor) { false }
        assertTrue(personal.isWhitelisted("aitah", BinaryLexicon.LANG_EN))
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

        // One-tap Backspace reverts to literal "padriku", keeps «padriku» available, and Space commits lowercase once without overwriting "Padriku"
        assertTrue(controller.onBackspacePressed(editor))
        assertEquals("Live on padriku", editor.visibleText)
        assertNull(controller.currentEvaluation.autoCommitCandidate)
        assertTrue(controller.currentEvaluation.slots.any { it.isLiteralKeep && it.text == "«padriku»" })

        controller.onSpacePressed(editor) { false }
        assertEquals("Live on padriku ", editor.visibleText)
        assertEquals("Padriku", dict.findWord("padriku", BinaryLexicon.LANG_EN)?.display)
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

    @Test
    fun wordUnderCursorShowsSuggestionsAtLeftMiddleAndRightBoundariesWithoutComposing() {
        val engine = newEngine()
        val controller = TypingSessionController(getEngine = { engine })
        val editor = FakeEditor()
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, editor)

        // Exact reported scenario: type "тебе" + Space -> "тебе |", then tap back by 1 char to "тебе| " and into "те|бе "
        for (ch in "тебе") controller.onTextKeyCommitted(ch.toString(), editor)
        val liveTebeSlots = controller.currentEvaluation.slots.map { it.text }
        assertTrue("Expected live suggestions for 'тебе': $liveTebeSlots", liveTebeSlots.isNotEmpty())
        assertFalse("Zero raw-prefix echo: 'тебе' itself must not be echoed", liveTebeSlots.contains("тебе"))

        controller.onSpacePressed(editor) { false }
        assertEquals("тебе ", editor.visibleText)
        // Consume Space's own selection echo (4 -> 5)
        assertTrue(
            controller.onSelectionUpdated(4, 4, 5, 5, -1, -1, editor),
        )

        // 1-char move left from "тебе |" (5) to right edge "тебе| " (4) must refresh suggestions
        editor.setCursor("тебе", " ")
        assertFalse(controller.onSelectionUpdated(5, 5, 4, 4, -1, -1, editor))
        assertEquals("", editor.composing)
        assertFalse(controller.hasActiveComposing)
        assertNull(controller.currentEvaluation.autoCommitCandidate)
        assertEquals(liveTebeSlots, controller.currentEvaluation.slots.map { it.text })

        // Middle of word "те|бе " and left edge "|тебе " show the exact same word suggestions passively
        editor.setCursor("те", "бе ")
        controller.onSelectionUpdated(4, 4, 2, 2, -1, -1, editor)
        assertEquals("", editor.composing)
        assertEquals(liveTebeSlots, controller.currentEvaluation.slots.map { it.text })

        editor.setCursor("", "тебе ")
        controller.onSelectionUpdated(2, 2, 0, 0, -1, -1, editor)
        assertEquals("", editor.composing)
        assertEquals(liveTebeSlots, controller.currentEvaluation.slots.map { it.text })

        // Known word 'тебе' under cursor never shows «тебе»
        assertFalse(controller.currentEvaluation.slots.any { it.isLiteralKeep })

        // Unknown/typo & 'ё' words under cursor keep primary repair in center WITHOUT Sapphire auto-commit
        // while offering in-place «word» learning in slot 0
        val typoEditor = FakeEditor().apply { setCursor("привет те", "бк") }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, typoEditor)
        assertEquals("", typoEditor.composing)
        assertNull(controller.currentEvaluation.autoCommitCandidate)
        assertEquals("«тебк»", controller.currentEvaluation.slots[0].text)
        assertTrue(controller.currentEvaluation.slots[0].isLiteralKeep)
        assertEquals(
            "тебе",
            controller.currentEvaluation.slots[controller.currentEvaluation.centerIndex].text,
        )

        // Spacebar trackpad release onto left boundary "привет |еще" populates 'ещё' without auto-commit pill
        controller.onCursorTrackpadStarted(typoEditor)
        assertTrue(controller.currentEvaluation.isEmpty)
        typoEditor.setCursor("привет ", "еще")
        controller.onCursorTrackpadFinished(typoEditor)
        assertNull(controller.currentEvaluation.autoCommitCandidate)
        assertEquals(
            "ещё",
            controller.currentEvaluation.slots[controller.currentEvaluation.centerIndex].text,
        )
    }

    @Test
    fun tappingSuggestionOnWordUnderCursorReplacesWholeWordAtEndAndMidSentence() {
        val dict = PersonalDictionary()
        val engine = newEngine(dict)
        val controller = TypingSessionController(getEngine = { engine })

        // 1. End of text WITH existing trailing space: "те|бк " -> tap "тебе" -> "тебе |" (no double space + phantom space)
        val endSpaceEditor = FakeEditor().apply { setCursor("те", "бк ") }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, endSpaceEditor)
        val tebeIdx = controller.currentEvaluation.slots.indexOfFirst { it.text == "тебе" }
        assertTrue("Expected 'тебе' for 'тебк': ${controller.currentEvaluation.slots}", tebeIdx >= 0)

        val committed1 = controller.onSuggestionSlotTapped(tebeIdx, endSpaceEditor) { false }
        assertEquals("тебе ", committed1)
        assertEquals("тебе ", endSpaceEditor.visibleText)
        assertEquals("", endSpaceEditor.afterText)
        // Phantom space absorbs closing punctuation cleanly
        controller.onTextKeyCommitted("!", endSpaceEditor)
        assertEquals("тебе!", endSpaceEditor.visibleText)
        assertEquals(0, dict.totalLearnedWords())

        // 2. End of text WITHOUT trailing space at left boundary: "привет |тебк" -> "привет тебе |"
        val endNoSpaceEditor = FakeEditor().apply { setCursor("привет ", "тебк") }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, endNoSpaceEditor)
        val idx2 = controller.currentEvaluation.slots.indexOfFirst { it.text == "тебе" }
        assertTrue(idx2 >= 0)
        assertEquals("тебе ", controller.onSuggestionSlotTapped(idx2, endNoSpaceEditor) { false })
        assertEquals("привет тебе ", endNoSpaceEditor.visibleText)
        assertEquals("", endNoSpaceEditor.afterText)

        // 3. Mid-sentence followed by another word: "привет те|бк друг" -> "привет тебе| друг" (no extra space)
        val midEditor = FakeEditor().apply { setCursor("привет те", "бк друг") }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, midEditor)
        val idx3 = controller.currentEvaluation.slots.indexOfFirst { it.text == "тебе" }
        assertTrue(idx3 >= 0)
        assertEquals("тебе", controller.onSuggestionSlotTapped(idx3, midEditor) { false })
        assertEquals("привет тебе друг", midEditor.visibleText)
        assertEquals(" друг", midEditor.afterText)

        // 4. Mid-sentence before comma & inside single quotes: preserves comma and quotes
        val quoteEditor = FakeEditor().apply { setCursor("привет '", "тебк', друг") }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, quoteEditor)
        val idx4 = controller.currentEvaluation.slots.indexOfFirst { it.text == "тебе" }
        assertTrue(idx4 >= 0)
        assertEquals("тебе", controller.onSuggestionSlotTapped(idx4, quoteEditor) { false })
        assertEquals("привет 'тебе', друг", quoteEditor.visibleText)
        assertEquals("', друг", quoteEditor.afterText)

        // 5. Mid-word typing & single Backspace keep passive suggestions updated live without composing
        val editEditor = FakeEditor().apply { setCursor("привет т", "бк ") }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, editEditor)
        controller.onTextKeyCommitted("е", editEditor)
        assertEquals("", editEditor.composing)
        assertEquals("привет тебк ", editEditor.visibleText)
        assertEquals("бк ", editEditor.afterText)
        assertTrue(
            "Expected 'тебе' after mid-word insertion -> 'тебк': ${controller.currentEvaluation.slots}",
            controller.currentEvaluation.slots.any { it.text == "тебе" },
        )

        // Mid-word single Backspace ("привет тее|бк " -> "привет те|бк ") updates suggestions
        editEditor.setCursor("привет тее", "бк ")
        assertFalse(controller.onBackspacePressed(editEditor))
        editEditor.deleteSurroundingText(1, 0)
        controller.onAfterNormalBackspace(editEditor, isRepeat = false)
        assertTrue(controller.currentEvaluation.slots.any { it.text == "тебе" })

        // 6. Stale inspected word guard: if host app changed text underneath, tapping does not corrupt it
        val staleEditor = FakeEditor().apply { setCursor("привет те", "бк") }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, staleEditor)
        val idx6 = controller.currentEvaluation.slots.indexOfFirst { it.text == "тебе" }
        assertTrue(idx6 >= 0)
        staleEditor.setCursor("совершенно ", "другой")
        assertNull(controller.onSuggestionSlotTapped(idx6, staleEditor) { false })
        assertEquals("совершенно другой", staleEditor.visibleText)
    }

    @Test
    fun wordUnderCursorHandlesConnectorsSelectionsTokenHygieneAndSuppressesCloud() {
        // 1. Contractions & hyphens resolve to full word at every offset 0..len
        val dont = "don't"
        for (pos in 0..dont.length) {
            val found = TypingSessionController.extractWordUnderCursor(
                before = "I " + dont.substring(0, pos),
                after = dont.substring(pos) + " know",
                language = Language.EN,
            )
            assertNotNull("Expected 'don't' at offset $pos", found)
            assertEquals("don't", found?.word)
            assertEquals(pos, found?.leftLength)
            assertEquals(dont.length - pos, found?.rightLength)
        }
        val ktoto = "кто-то"
        for (pos in 0..ktoto.length) {
            val found = TypingSessionController.extractWordUnderCursor(
                before = ktoto.substring(0, pos),
                after = ktoto.substring(pos),
                language = Language.RU,
            )
            assertEquals("кто-то", found?.word)
        }

        // Surrounding quotes stay outside the word; cursor outside quotes is NOT on a word
        assertNull(TypingSessionController.extractWordUnderCursor("", "'тебе'", Language.RU))
        assertEquals("тебе", TypingSessionController.extractWordUnderCursor("'", "тебе'", Language.RU)?.word)
        assertEquals("тебе", TypingSessionController.extractWordUnderCursor("'тебе", "'", Language.RU)?.word)
        assertNull(TypingSessionController.extractWordUnderCursor("'тебе'", "", Language.RU))

        // Token hygiene rejects digits, underscores, cross-script tokens, and >48-char tokens
        assertNull(TypingSessionController.extractWordUnderCursor("123", "тебе", Language.RU))
        assertNull(TypingSessionController.extractWordUnderCursor("mp", "3", Language.EN))
        assertNull(TypingSessionController.extractWordUnderCursor("foo_", "bar", Language.EN))
        assertNull(TypingSessionController.extractWordUnderCursor("hello", "привет", Language.RU))
        assertNull(TypingSessionController.extractWordUnderCursor("hello", "", Language.RU))
        assertNull(TypingSessionController.extractWordUnderCursor("привет", "", Language.EN))
        assertNull(TypingSessionController.extractWordUnderCursor("a".repeat(25), "b".repeat(24), Language.EN))

        // 2. Active selection clears suggestions and blocks passive replacement
        val engine = newEngine()
        val deferredCloud = mutableListOf<() -> Unit>()
        val fakeHttp = OkHttpClient.Builder()
            .dispatcher(Dispatcher(DirectExecutorService()))
            .addInterceptor { chain ->
                val payload = """{"candidates":[{"content":{"parts":[{"text":"[\"облако\"]"}]}}]}"""
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val assistant = GeminiTextAssistant(
            postToMain = { block -> deferredCloud.add(block) },
            httpClient = fakeHttp,
        )
        val scheduler = DeterministicScheduler()
        val controller = TypingSessionController(
            getEngine = { engine },
            assistant = assistant,
            scheduleDelayed = scheduler::schedule,
            cancelScheduled = scheduler::cancel,
        ).apply { apiKeyProvider = { "test-key" } }

        val editor = FakeEditor().apply { setCursor("привет те", "бк") }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, editor)
        assertFalse(controller.currentEvaluation.isEmpty)

        // Selecting a range clears passive suggestions
        editor.selected = "те"
        controller.onSelectionUpdated(9, 9, 7, 9, -1, -1, editor)
        assertTrue(controller.currentEvaluation.isEmpty)
        editor.selected = null

        // 3. Splitting glued words with Space ("привет|тебк" -> "привет |тебк") shows word suggestions, NOT cloud next-word
        editor.setCursor("привет", "тебк")
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, editor)
        controller.onSpacePressed(editor) { false }
        assertEquals("привет тебк", editor.visibleText)
        assertEquals("тебк", editor.afterText)
        assertEquals(0, scheduler.pending.size)
        assertEquals(
            "тебе",
            controller.currentEvaluation.slots[controller.currentEvaluation.centerIndex].text,
        )

        // Late cloud response arriving after cursor moved onto a word must not overwrite word suggestions
        editor.setCursor("привет ", "")
        controller.onSpacePressed(editor) { false }
        scheduler.runAllDue()
        editor.setCursor("привет те", "бк")
        controller.onSelectionUpdated(8, 8, 9, 9, -1, -1, editor)
        val beforeLateCloud = controller.currentEvaluation.slots.map { it.text }
        deferredCloud.forEach { it() }
        deferredCloud.clear()
        assertEquals(beforeLateCloud, controller.currentEvaluation.slots.map { it.text })

        // 4. Hold-repeat Backspace echo does not flash word suggestions, while subsequent cursor jump refreshes normally
        val repEditor = FakeEditor().apply { setCursor("привет тебк", "") }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, repEditor)
        controller.onBackspaceRepeat(repEditor, 1)
        repEditor.deleteSurroundingText(1, 0)
        controller.onAfterNormalBackspace(repEditor, isRepeat = true)
        assertTrue(controller.currentEvaluation.isEmpty)
        assertTrue(controller.onSelectionUpdated(11, 11, 10, 10, -1, -1, repEditor))
        assertTrue(controller.currentEvaluation.isEmpty)

        // Subsequent external cursor jump into "прив|ет" immediately populates word suggestions
        repEditor.setCursor("прив", "ет теб")
        assertFalse(controller.onSelectionUpdated(10, 10, 4, 4, -1, -1, repEditor))
        assertFalse(controller.currentEvaluation.isEmpty)

        // Hold-repeat Backspace draining composing word to empty suppresses selection echo flash
        val drainEditor = FakeEditor("привет ")
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, drainEditor)
        controller.onTextKeyCommitted("т", drainEditor)
        assertEquals(0, controller.onBackspaceRepeat(drainEditor, 1))
        assertTrue(controller.currentEvaluation.isEmpty)
        assertTrue(controller.onSelectionUpdated(8, 8, 7, 7, -1, -1, drainEditor))
        assertTrue(controller.currentEvaluation.isEmpty)

        // Mid-word connector insertion ("don|t" + "'" -> "don'|t") preserves passive word suggestions
        val connEditor = FakeEditor().apply { setCursor("I don", "t ") }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, connEditor)
        controller.onTextKeyCommitted("'", connEditor)
        assertEquals("I don't ", connEditor.visibleText)
        assertFalse(controller.currentEvaluation.isEmpty)

        // Leaving Numpad restores word-under-cursor suggestions; same-length mid-sentence replacement does not swallow next jump
        val navEditor = FakeEditor().apply { setCursor("привет тебе и тебк", " друг") }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, navEditor)
        controller.onLanguageOrPageChanged(Language.RU, KeyboardPage.NUMPAD, navEditor, finalizeComposing = true)
        assertTrue(controller.currentEvaluation.isEmpty)
        controller.onLanguageOrPageChanged(Language.RU, KeyboardPage.LETTERS, navEditor, finalizeComposing = false)
        val tebeNavIdx = controller.currentEvaluation.slots.indexOfFirst { it.text == "тебе" }
        assertTrue(tebeNavIdx >= 0)
        assertEquals("тебе", controller.onSuggestionSlotTapped(tebeNavIdx, navEditor) { false })
        navEditor.setCursor("привет тебе", " и тебе друг")
        assertFalse(controller.onSelectionUpdated(18, 18, 11, 11, -1, -1, navEditor))
    }

    @Test
    fun quickAddChipAfterUndoInPlaceCursorLearningAndCapsuleAddTool() {
        val dict = PersonalDictionary()
        val engine = newEngine(dict)
        var uiCallbacks = 0
        val controller = TypingSessionController(
            getEngine = { engine },
            onUiStateChanged = { uiCallbacks++ },
        )

        // 1. Backspace after Space autocorrection keeps «word» in slot 0 while suppressing forced Space replacement
        val undoEditor = FakeEditor()
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, undoEditor)
        for (ch in "aitah") controller.onTextKeyCommitted(ch.toString(), undoEditor)
        assertEquals("«aitah»", controller.currentEvaluation.slots[0].text)
        controller.onSpacePressed(undoEditor) { false }
        assertEquals("aitäh ", undoEditor.visibleText)

        assertTrue(controller.onBackspacePressed(undoEditor))
        assertEquals("aitah", undoEditor.composing)
        assertNull(controller.currentEvaluation.autoCommitCandidate)
        assertEquals("«aitah»", controller.currentEvaluation.slots[0].text)
        assertTrue(controller.currentEvaluation.slots[0].isLiteralKeep)

        // Tapping «aitah» after undo saves it and commits "aitah " with phantom space
        assertEquals("aitah ", controller.onSuggestionSlotTapped(0, undoEditor) { false })
        assertEquals("aitah ", undoEditor.visibleText)
        assertTrue(dict.isWhitelisted("aitah", BinaryLexicon.LANG_EN))
        controller.onTextKeyCommitted("!", undoEditor)
        assertEquals("aitah!", undoEditor.visibleText)

        // Backspace after Space on a KNOWN word ("привет ") re-attaches without spamming «привет»
        val knownReattachEditor = FakeEditor()
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, knownReattachEditor)
        for (ch in "привет") controller.onTextKeyCommitted(ch.toString(), knownReattachEditor)
        controller.onSpacePressed(knownReattachEditor) { false }
        assertTrue(controller.onBackspacePressed(knownReattachEditor))
        assertEquals("привет", knownReattachEditor.composing)
        assertFalse(controller.currentEvaluation.slots.any { it.isLiteralKeep })

        // 2. Word-under-cursor on 0-candidate OOV ("квазитроник") & prefix homograph ("чело") learns IN PLACE
        val cursorOovEditor = FakeEditor().apply { setCursor("новый квази", "троник работает") }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, cursorOovEditor)
        assertEquals(1, controller.currentEvaluation.slots.size)
        assertEquals("«квазитроник»", controller.currentEvaluation.slots[0].text)
        assertTrue(controller.canAddCurrentWordToDictionary)

        val callbacksBeforeTap = uiCallbacks
        val committedInPlace = controller.onSuggestionSlotTapped(0, cursorOovEditor) { false }
        assertNull("In-place learning on cursor word must not insert text or spaces", committedInPlace)
        assertEquals("новый квазитроник работает", cursorOovEditor.visibleText)
        assertEquals("троник работает", cursorOovEditor.afterText)
        assertTrue(dict.isWhitelisted("квазитроник", BinaryLexicon.LANG_RU))
        assertEquals(listOf("квазитроник" to 1), dict.nextWordsAfter("новый", BinaryLexicon.LANG_RU))
        assertTrue(controller.currentEvaluation.isEmpty)
        assertFalse("ADD_TO_DICTIONARY must disappear immediately once exact form is saved", controller.canAddCurrentWordToDictionary)
        assertTrue(uiCallbacks > callbacksBeforeTap)

        // Unknown prefix token under cursor ("клави" while "клавиатура" exists) learns in-place without replacing
        val cursorPrefixEditor = FakeEditor().apply { setCursor("это кла", "ви") }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, cursorPrefixEditor)
        assertEquals("«клави»", controller.currentEvaluation.slots[0].text)
        assertNull(controller.onSuggestionSlotTapped(0, cursorPrefixEditor) { false })
        assertEquals("это клави", cursorPrefixEditor.visibleText)
        assertTrue(dict.isWhitelisted("клави", BinaryLexicon.LANG_RU))
        assertFalse(controller.currentEvaluation.slots.any { it.isLiteralKeep })
        assertFalse(controller.canAddCurrentWordToDictionary)

        // 3. Capsule ADD_TO_DICTIONARY availability & tap behavior (composing custom-cased known word "Sky" + cursor word)
        val skyEditor = FakeEditor("Hello ")
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, skyEditor)
        assertFalse(controller.canAddCurrentWordToDictionary)
        controller.onTextKeyCommitted("S", skyEditor)
        assertFalse("1-char word must not enable ADD_TO_DICTIONARY", controller.canAddCurrentWordToDictionary)
        controller.onTextKeyCommitted("k", skyEditor)
        controller.onTextKeyCommitted("y", skyEditor)
        assertTrue("Known lowercase word typed with custom casing 'Sky' must enable ADD_TO_DICTIONARY", controller.canAddCurrentWordToDictionary)

        val skyCommitted = controller.onAddCurrentWordToDictionary(skyEditor) { false }
        assertEquals("Sky ", skyCommitted)
        assertEquals("Hello Sky ", skyEditor.visibleText)
        assertEquals("Sky", dict.findWord("Sky", BinaryLexicon.LANG_EN)?.display)
        assertEquals(listOf("Sky" to 1), dict.nextWordsAfter("hello", BinaryLexicon.LANG_EN))
        assertFalse(controller.canAddCurrentWordToDictionary)
        // Phantom space absorbs punctuation after capsule add while composing
        controller.onTextKeyCommitted(".", skyEditor)
        assertEquals("Hello Sky.", skyEditor.visibleText)

        // Re-typing exact saved "Sky" keeps canAddCurrentWordToDictionary false, while lowercase "sky" allows casing update
        controller.onSpacePressed(skyEditor) { false }
        for (ch in "Sky") controller.onTextKeyCommitted(ch.toString(), skyEditor)
        assertFalse(controller.canAddCurrentWordToDictionary)
        controller.onSpacePressed(skyEditor) { false }
        for (ch in "sky") controller.onTextKeyCommitted(ch.toString(), skyEditor)
        assertTrue(controller.canAddCurrentWordToDictionary)

        // Cursor word with 0 suggestions (e.g. a known word not yet in PersonalDictionary) still enables capsule add & learns in place
        val cursorKnownEditor = FakeEditor().apply { setCursor("my ", "friend") }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, cursorKnownEditor)
        assertTrue(controller.canAddCurrentWordToDictionary)
        assertNull(controller.onAddCurrentWordToDictionary(cursorKnownEditor) { false })
        assertEquals("my friend", cursorKnownEditor.visibleText)
        assertEquals("friend", dict.findWord("friend", BinaryLexicon.LANG_EN)?.display)
        assertEquals(listOf("friend" to 1), dict.nextWordsAfter("my", BinaryLexicon.LANG_EN))
        assertFalse(controller.canAddCurrentWordToDictionary)

        // 4. Capsule ADD_TO_DICTIONARY is strictly suppressed in Incognito, locked Direct Boot, Password, and Numpad
        val guardEditor = FakeEditor().apply { setCursor("", "Padriku") }
        controller.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT,
            imeOptions = TypingSessionController.IME_FLAG_NO_PERSONALIZED_LEARNING,
            language = Language.EN,
            page = KeyboardPage.LETTERS,
            editor = guardEditor,
        )
        assertFalse(controller.canAddCurrentWordToDictionary)

        controller.userUnlocked = false
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, guardEditor)
        assertFalse(controller.canAddCurrentWordToDictionary)
        controller.userUnlocked = true

        controller.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT or AutoCapitalizer.TYPE_TEXT_VARIATION_PASSWORD,
            imeOptions = 0,
            language = Language.EN,
            page = KeyboardPage.LETTERS,
            editor = guardEditor,
        )
        assertFalse(controller.canAddCurrentWordToDictionary)

        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.NUMPAD, guardEditor)
        assertFalse(controller.canAddCurrentWordToDictionary)

        // 5. Ineligible auto-correct tokens ('i' -> 'I', trailing connector 'еще-' -> 'ещё') render «…»
        // and never save invalid entries into PersonalDictionary
        val singleIEditor = FakeEditor("Today ")
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, singleIEditor)
        controller.onTextKeyCommitted("i", singleIEditor)
        assertEquals("I", controller.currentEvaluation.autoCommitCandidate?.text)
        assertEquals("«i»", controller.currentEvaluation.slots[0].text)
        assertEquals("i ", controller.onSuggestionSlotTapped(0, singleIEditor) { false })
        assertEquals("Today i ", singleIEditor.visibleText)
        assertFalse(dict.isWhitelisted("i", BinaryLexicon.LANG_EN))

        val trailingHyphenEditor = FakeEditor()
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, trailingHyphenEditor)
        for (ch in "еще-") controller.onTextKeyCommitted(ch.toString(), trailingHyphenEditor)
        assertEquals("ещё", controller.currentEvaluation.autoCommitCandidate?.text)
        assertEquals("«еще-»", controller.currentEvaluation.slots[0].text)
        assertEquals("еще- ", controller.onSuggestionSlotTapped(0, trailingHyphenEditor) { false })
        assertFalse(dict.isWhitelisted("еще-", BinaryLexicon.LANG_RU))

        // 6. Backspace undo of bilingual homograph auto-correction ("Ma olen tool" -> "tööl " -> Backspace)
        // keeps «tool» available even though "tool" is a known English word
        val etHomographEditor = FakeEditor("Ma olen ")
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, etHomographEditor)
        for (ch in "tool") controller.onTextKeyCommitted(ch.toString(), etHomographEditor)
        assertEquals("tööl", controller.currentEvaluation.autoCommitCandidate?.text)
        controller.onSpacePressed(etHomographEditor) { false }
        assertEquals("Ma olen tööl ", etHomographEditor.visibleText)
        assertTrue(controller.onBackspacePressed(etHomographEditor))
        assertEquals("«tool»", controller.currentEvaluation.slots[0].text)

        // Duplicate onAddCurrentWordToDictionary call on an already-saved exact cursor word is a safe no-op
        val savedCountBefore = dict.findWord("friend", BinaryLexicon.LANG_EN)?.count ?: 0
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, cursorKnownEditor)
        assertFalse(controller.canAddCurrentWordToDictionary)
        assertNull(controller.onAddCurrentWordToDictionary(cursorKnownEditor) { false })
        assertEquals(savedCountBefore, dict.findWord("friend", BinaryLexicon.LANG_EN)?.count)
    }

    @Test
    fun selectionScopedProofreadTranslateUndoAndAsyncDriftGuards() {
        val engine = newEngine()
        val deferredMain = ArrayList<() -> Unit>()
        var nextReplyText = ""
        var lastRequestBody = ""
        val fakeHttp = OkHttpClient.Builder()
            .dispatcher(Dispatcher(DirectExecutorService()))
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                lastRequestBody = buf.readUtf8()
                val escaped = nextReplyText
                    .replace("\\", "\\\\")
                    .replace("\"", "\\\"")
                    .replace("\n", "\\n")
                val body = """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"$escaped"}]}}]}"""
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val assistant = GeminiTextAssistant(
            postToMain = { block -> deferredMain.add(block) },
            httpClient = fakeHttp,
        )
        val controller = TypingSessionController(
            getEngine = { engine },
            assistant = assistant,
        ).apply { apiKeyProvider = { "test-key" } }

        // 1. Single unselected word keeps ✨ HIDDEN, while selecting even 1 word enables ✨ READY
        val editor = FakeEditor().apply { setCursor("доверенность", "") }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, editor)
        assertEquals(AiProofreadUiState.HIDDEN, controller.aiProofreadUiState)

        editor.setSelectedSlice("", "доверенность", "")
        controller.onSelectionUpdated(12, 12, 0, 12, -1, -1, editor)
        assertEquals(AiProofreadUiState.READY, controller.aiProofreadUiState)

        // 2. Long-press ✨ -> Eesti translates ONLY the selected span and preserves leading/trailing spaces
        editor.setSelectedSlice("Привет!", " позвони мне завтра ", "Хорошо?")
        controller.onSelectionUpdated(0, 12, 7, 27, -1, -1, editor)
        assertEquals(AiProofreadUiState.READY, controller.aiProofreadUiState)

        nextReplyText = "helista mulle homme"
        assertTrue(controller.onAiTranslateRequested(editor, AiTranslateTarget.ET))
        assertEquals(AiProofreadUiState.LOADING, controller.aiProofreadUiState)
        assertTrue(lastRequestBody.contains("Estonian"))
        assertTrue(lastRequestBody.contains("позвони мне завтра"))
        assertFalse("Unselected surrounding text must not be sent", lastRequestBody.contains("Хорошо"))

        deferredMain.forEach { it() }
        deferredMain.clear()
        assertEquals("Привет! helista mulle homme Хорошо?", editor.visibleText)
        assertNull("Caret collapses after replacement", editor.selected)
        assertEquals(AiProofreadUiState.UNDO_AVAILABLE, controller.aiProofreadUiState)

        // 3. One-tap Backspace undo restores exact original text AND re-selects the original span
        assertTrue(controller.onBackspacePressed(editor))
        assertEquals("Привет! позвони мне завтра Хорошо?", editor.visibleText)
        assertEquals(" позвони мне завтра ", editor.selected)
        assertEquals(7 to 27, editor.lastSetSelectionRange)
        assertEquals(AiProofreadUiState.READY, controller.aiProofreadUiState)

        // 4. Selection-scoped tap ✨ Proofread + ↶ Undo button also restores text and selection
        nextReplyText = "Позвони мне завтра."
        assertTrue(controller.onTopLeftAiOrSettingsTapped(editor))
        deferredMain.forEach { it() }
        deferredMain.clear()
        assertEquals("Привет! Позвони мне завтра. Хорошо?", editor.visibleText)
        assertEquals(AiProofreadUiState.UNDO_AVAILABLE, controller.aiProofreadUiState)

        assertTrue(controller.onTopLeftAiOrSettingsTapped(editor))
        assertEquals("Привет! позвони мне завтра Хорошо?", editor.visibleText)
        assertEquals(" позвони мне завтра ", editor.selected)
        assertEquals(7 to 27, editor.lastSetSelectionRange)

        // 5. Fallback when fullFieldText() is null (custom view) still replaces & undoes cleanly
        editor.supportsExtractedText = false
        nextReplyText = "call me tomorrow"
        assertTrue(controller.onAiTranslateRequested(editor, AiTranslateTarget.EN))
        deferredMain.forEach { it() }
        deferredMain.clear()
        assertEquals("Привет! call me tomorrow Хорошо?", editor.visibleText)
        assertEquals(AiProofreadUiState.UNDO_AVAILABLE, controller.aiProofreadUiState)
        assertTrue(controller.onBackspacePressed(editor))
        assertEquals("Привет! позвони мне завтра Хорошо?", editor.visibleText)
        assertEquals(" позвони мне завтра ", editor.selected)
        editor.supportsExtractedText = true

        // 6. Drift guard: changing selection (even to an identical duplicate word at another offset) discards stale reply
        nextReplyText = "helista mulle"
        assertTrue(controller.onAiTranslateRequested(editor, AiTranslateTarget.ET))
        editor.setSelectedSlice("Другой ", "текст", "")
        deferredMain.forEach { it() }
        deferredMain.clear()
        assertEquals("Другой текст", editor.visibleText)
        assertEquals(AiProofreadUiState.READY, controller.aiProofreadUiState)

        editor.setSelectedSlice("", "hello", " world hello")
        controller.onSelectionUpdated(7, 12, 0, 5, -1, -1, editor)
        nextReplyText = "tere"
        assertTrue(controller.onAiTranslateRequested(editor, AiTranslateTarget.ET))
        editor.setSelectedSlice("hello world ", "hello", "")
        deferredMain.forEach { it() }
        deferredMain.clear()
        assertEquals("hello world hello", editor.visibleText)
        assertEquals(AiProofreadUiState.READY, controller.aiProofreadUiState)

        // 7. Full-field translation without selection (>= 2 words) translates entire field & undoes via ↶
        editor.setCursor("Привет как дела", "")
        controller.onSelectionUpdated(7, 12, 15, 15, -1, -1, editor)
        assertEquals(AiProofreadUiState.READY, controller.aiProofreadUiState)
        nextReplyText = "Tere, kuidas läheb"
        assertTrue(controller.onAiTranslateRequested(editor, AiTranslateTarget.ET))
        deferredMain.forEach { it() }
        deferredMain.clear()
        assertEquals("Tere, kuidas läheb", editor.visibleText)
        assertEquals(AiProofreadUiState.UNDO_AVAILABLE, controller.aiProofreadUiState)
        assertTrue(controller.onTopLeftAiOrSettingsTapped(editor))
        assertEquals("Привет как дела", editor.visibleText)

        // 8. Incognito & Password suppress translation
        controller.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT,
            imeOptions = TypingSessionController.IME_FLAG_NO_PERSONALIZED_LEARNING,
            language = Language.RU,
            page = KeyboardPage.LETTERS,
            editor = editor,
        )
        assertEquals(AiProofreadUiState.HIDDEN, controller.aiProofreadUiState)
        assertFalse(controller.onAiTranslateRequested(editor, AiTranslateTarget.EN))

        // 9. Response parser preserves leading & trailing horizontal whitespace and newline parity
        val json = """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"  translated line\n"}]}}]}"""
        assertEquals(
            " translated line ",
            GeminiTextAssistant.parseProofreadResponse(json, " original line "),
        )
        assertEquals(
            "\ntranslated line",
            GeminiTextAssistant.parseProofreadResponse(json, "\noriginal line"),
        )
        assertEquals(
            "translated line\n ",
            GeminiTextAssistant.parseProofreadResponse(json, "original line\n "),
        )
        assertEquals(
            " \ntranslated line",
            GeminiTextAssistant.parseProofreadResponse(json, " \noriginal line"),
        )

        // 10. Regression: selection translate Undo works even when selectionRange is unknown
        //     (expectedAfterFull == null) and async fullFieldText lags behind commitText
        val asyncEditor = object : TypingSessionController.EditorAccessor {
            var before = "Привет, "
            var sel: String? = "как дела"
            var after = "!"
            var staleFullOverride: String? = "Привет, как дела!"

            override fun textBeforeCursor(maxChars: Int): CharSequence = before.takeLast(maxChars)
            override fun textAfterCursor(maxChars: Int): CharSequence = after.take(maxChars)
            override fun selectedText(): CharSequence? = sel
            override fun fullFieldText(): String? = staleFullOverride ?: (before + (sel ?: "") + after)
            override fun selectionRange(): Pair<Int, Int>? = null
            override fun setComposingText(text: String) { sel = null; before += text }
            override fun commitText(text: String) { sel = null; before += text }
            override fun finishComposingText() = Unit
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
                before = before.dropLast(beforeLength.coerceAtMost(before.length))
                after = after.drop(afterLength.coerceAtMost(after.length))
            }
            override fun replaceAllText(newText: String) { before = newText; sel = null; after = "" }
            override fun beginBatchEdit() = Unit
            override fun endBatchEdit() = Unit
        }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, asyncEditor)
        assertEquals(AiProofreadUiState.READY, controller.aiProofreadUiState)
        nextReplyText = "kuidas läheb"
        assertTrue(controller.onAiTranslateRequested(asyncEditor, AiTranslateTarget.ET))
        deferredMain.forEach { it() }
        deferredMain.clear()
        // Host finishes async recomposition after commitText
        asyncEditor.staleFullOverride = null
        assertEquals("Привет, kuidas läheb!", asyncEditor.fullFieldText())
        assertEquals(AiProofreadUiState.UNDO_AVAILABLE, controller.aiProofreadUiState)

        assertTrue(controller.onTopLeftAiOrSettingsTapped(asyncEditor))
        assertEquals("Привет, как дела!", asyncEditor.fullFieldText())

        // 11. Regression: full-field translate Undo tolerates host CRLF / trailing-space normalization
        val normEditor = FakeEditor().apply { setCursor("Привет мир ", "") }
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.RU, KeyboardPage.LETTERS, normEditor)
        nextReplyText = "Tere maailm"
        assertTrue(controller.onAiTranslateRequested(normEditor, AiTranslateTarget.ET))
        deferredMain.forEach { it() }
        deferredMain.clear()
        // Simulate host app stripping trailing space after commit
        normEditor.setCursor("Tere maailm", "")
        assertTrue(controller.onTopLeftAiOrSettingsTapped(normEditor))
        assertEquals("Привет мир ", normEditor.visibleText)
    }

    @Test
    fun aiProofreadWorksWhenWordSuggestionsDisabledWhileCloudContinuationsStaySuppressed() {
        val engine = newEngine()
        val scheduler = DeterministicScheduler()
        val deferredMain = ArrayList<() -> Unit>()
        var nextReplyText = "Hello world!"
        val fakeHttp = OkHttpClient.Builder()
            .dispatcher(Dispatcher(DirectExecutorService()))
            .addInterceptor { chain ->
                val req = chain.request()
                val body = """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"$nextReplyText"}]}}]}"""
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val assistant = GeminiTextAssistant(
            postToMain = { block -> deferredMain.add(block) },
            httpClient = fakeHttp,
        )
        val controller = TypingSessionController(
            getEngine = { engine },
            assistant = assistant,
            scheduleDelayed = { delayMs, task -> scheduler.schedule(delayMs, task) },
            cancelScheduled = { task -> scheduler.cancel(task) },
        ).apply {
            apiKeyProvider = { "test-key" }
            suggestionsEnabled = false
            cloudSuggestionsEnabled = true
            aiProofreadEnabled = true
        }

        val editor = FakeEditor()
        controller.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT,
            imeOptions = 0,
            language = Language.EN,
            page = KeyboardPage.LETTERS,
            editor = editor,
        )
        assertTrue(controller.isFieldTypeEligible)
        assertFalse(controller.isFieldEligibleForPredictions)

        // Type two words with Word suggestions OFF: suggestions & cloud continuations stay suppressed,
        // while ✨ reaches READY on the 2-word message
        for (ch in "helo") {
            controller.onTextKeyCommitted(ch.toString(), editor)
        }
        controller.onSpacePressed(editor) { false }
        assertTrue("Cloud continuations must stay suppressed when suggestions are disabled", scheduler.pending.isEmpty())
        assertTrue(controller.currentEvaluation.slots.isEmpty())
        assertEquals(AiProofreadUiState.HIDDEN, controller.aiProofreadUiState)

        for (ch in "wrld") {
            controller.onTextKeyCommitted(ch.toString(), editor)
        }
        assertEquals(AiProofreadUiState.READY, controller.aiProofreadUiState)

        // Execute proofread and verify 1-tap Backspace undo works cleanly
        assertTrue(controller.onTopLeftAiOrSettingsTapped(editor))
        assertEquals(AiProofreadUiState.LOADING, controller.aiProofreadUiState)
        // Toggling preferences while suggestions remain OFF must not cancel in-flight proofread
        controller.onPreferencesUpdated(editor)
        assertEquals(AiProofreadUiState.LOADING, controller.aiProofreadUiState)

        deferredMain.forEach { it() }
        deferredMain.clear()
        assertEquals("Hello world!", editor.visibleText)
        assertEquals(AiProofreadUiState.UNDO_AVAILABLE, controller.aiProofreadUiState)

        assertTrue(controller.onBackspacePressed(editor))
        assertEquals("helo wrld", editor.visibleText)
        assertEquals(AiProofreadUiState.READY, controller.aiProofreadUiState)

        // Active 1-word selection also enables ✨ READY when Word suggestions are OFF
        editor.setSelectedSlice("", "helo", "")
        controller.onSelectionUpdated(0, 9, 0, 4, -1, -1, editor)
        assertEquals(AiProofreadUiState.READY, controller.aiProofreadUiState)

        // Switching to Numpad cancels in-flight ✨ LOADING / UNDO_AVAILABLE cleanly
        assertTrue(controller.onTopLeftAiOrSettingsTapped(editor))
        assertEquals(AiProofreadUiState.LOADING, controller.aiProofreadUiState)
        controller.onLanguageOrPageChanged(Language.EN, KeyboardPage.NUMPAD, editor, finalizeComposing = true)
        assertEquals(AiProofreadUiState.HIDDEN, controller.aiProofreadUiState)

        // Double-space period still works when Word suggestions are OFF
        controller.doubleSpacePeriodEnabled = true
        val dspEditor = FakeEditor()
        controller.onStartInput(KeyboardState.TYPE_CLASS_TEXT, 0, Language.EN, KeyboardPage.LETTERS, dspEditor)
        for (ch in "Hello") {
            controller.onTextKeyCommitted(ch.toString(), dspEditor)
        }
        controller.onSpacePressed(dspEditor) { false }
        assertEquals(". ", controller.onSpacePressed(dspEditor) { false })
        assertEquals("Hello. ", dspEditor.visibleText)

        // Password fields and Numpad still suppress ✨ even when aiProofreadEnabled = true
        controller.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT or AutoCapitalizer.TYPE_TEXT_VARIATION_PASSWORD,
            imeOptions = 0,
            language = Language.EN,
            page = KeyboardPage.LETTERS,
            editor = editor,
        )
        assertFalse(controller.isFieldTypeEligible)
        assertEquals(AiProofreadUiState.HIDDEN, controller.aiProofreadUiState)

        controller.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT,
            imeOptions = 0,
            language = Language.EN,
            page = KeyboardPage.NUMPAD,
            editor = editor,
        )
        assertFalse(controller.isFieldTypeEligible)
        assertEquals(AiProofreadUiState.HIDDEN, controller.aiProofreadUiState)
    }
}
