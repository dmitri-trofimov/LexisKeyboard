package dev.vibecoder.lexiskeyboard

import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceInputTest {

    private class FakeEditorSink(
        initialText: String = "",
        var selectedText: String = "",
    ) : VoiceInputController.EditorSink {
        private val committedBefore = StringBuilder(initialText)
        var composingText: String = ""
            private set

        val fullVisibleText: String
            get() = committedBefore.toString() + composingText

        override fun textBeforeCursor(maxChars: Int): CharSequence {
            val len = committedBefore.length
            val start = (len - maxChars).coerceAtLeast(0)
            return committedBefore.substring(start, len)
        }

        override fun hasSelection(): Boolean = selectedText.isNotEmpty()

        override fun setComposingText(text: String) {
            selectedText = ""
            composingText = text
        }

        override fun commitText(text: String) {
            selectedText = ""
            composingText = ""
            committedBefore.append(text)
        }

        override fun finishComposingText() {
            if (composingText.isNotEmpty()) {
                committedBefore.append(composingText)
                composingText = ""
            }
        }
    }

    @Test
    fun voiceInputAvailabilityRespectsToggleNumpadAndPasswordVariations() {
        val state = KeyboardState()
        state.onStartInput(
            inputType = KeyboardState.TYPE_CLASS_TEXT,
            imeOptions = 0,
        )
        assertTrue(state.isVoiceInputAvailable)

        // Symbols pages still expose the language spacebar and voice input
        state.onSwitchPage(KeyboardPage.SYMBOLS_1)
        assertTrue(state.isVoiceInputAvailable)
        state.onSwitchPage(KeyboardPage.SYMBOLS_2)
        assertTrue(state.isVoiceInputAvailable)

        // Manual switch to Numpad suppresses spacebar voice input
        state.onSwitchPage(KeyboardPage.NUMPAD)
        assertFalse(state.isVoiceInputAvailable)

        // Numeric and phone fields open Numpad and suppress voice input
        state.onStartInput(inputType = KeyboardState.TYPE_CLASS_NUMBER, imeOptions = 0)
        assertFalse(state.isVoiceInputAvailable)
        state.onStartInput(inputType = KeyboardState.TYPE_CLASS_PHONE, imeOptions = 0)
        assertFalse(state.isVoiceInputAvailable)

        // Password variations must suppress cloud voice input
        val passwordInputTypes = listOf(
            KeyboardState.TYPE_CLASS_TEXT or KeyboardState.TYPE_TEXT_VARIATION_PASSWORD,
            KeyboardState.TYPE_CLASS_TEXT or KeyboardState.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            KeyboardState.TYPE_CLASS_TEXT or KeyboardState.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            KeyboardState.TYPE_CLASS_NUMBER or KeyboardState.TYPE_NUMBER_VARIATION_PASSWORD,
        )
        for (pwType in passwordInputTypes) {
            state.onStartInput(inputType = pwType, imeOptions = 0)
            assertTrue("Expected password flag for 0x${pwType.toString(16)}", state.isPasswordField)
            assertFalse(state.isVoiceInputAvailable)
        }

        // Disabling voice input hides any open voice panel and disables availability
        state.onStartInput(inputType = KeyboardState.TYPE_CLASS_TEXT, imeOptions = 0)
        state.updateVoiceUiState(visible = true, phase = VoicePhase.LISTENING, amplitude = 0.7f)
        assertTrue(state.voiceUiState.visible)
        state.setVoiceInputEnabled(false)
        assertFalse(state.voiceUiState.visible)
        assertFalse(state.isVoiceInputAvailable)
    }

    @Test
    fun voiceInputControllerStreamsComposingAndCommitsMultiUtteranceWithSmartSpacing() {
        var commits = 0
        val controller = VoiceInputController(onTextCommitted = { commits++ })
        val editor = FakeEditorSink()

        // Utterance 1 in empty field: no leading space
        controller.onInterimTranscript(editor, "привет")
        assertEquals("привет", editor.composingText)
        assertTrue(controller.hasActiveComposing)

        controller.onInterimTranscript(editor, "Привет, как")
        assertEquals("Привет, как", editor.composingText)

        controller.onFinalTranscript(editor, "  Привет, как дела?  ")
        assertEquals("", editor.composingText)
        assertEquals("Привет, как дела?", editor.fullVisibleText)
        assertFalse(controller.hasActiveComposing)
        assertEquals(1, commits)

        // Utterance 2 right after '?' with no trailing space -> prepends single space consistently
        controller.onInterimTranscript(editor, "всё")
        assertEquals(" всё", editor.composingText)
        assertEquals("Привет, как дела? всё", editor.fullVisibleText)

        controller.onInterimTranscript(editor, "Всё отлично.")
        assertEquals(" Всё отлично.", editor.composingText)

        controller.onFinalTranscript(editor, "Всё отлично.")
        assertEquals("Привет, как дела? Всё отлично.", editor.fullVisibleText)
        assertEquals(2, commits)

        // Utterance 3 starting with closing punctuation attaches directly without extra space
        val editor2 = FakeEditorSink(initialText = "Привет")
        controller.onFinalTranscript(editor2, ", мир!")
        assertEquals("Привет, мир!", editor2.fullVisibleText)

        // Utterance after opening quote or newline does not insert a space
        val editorQuote = FakeEditorSink(initialText = "Он сказал: «")
        controller.onFinalTranscript(editorQuote, "Да»")
        assertEquals("Он сказал: «Да»", editorQuote.fullVisibleText)

        val editorNewline = FakeEditorSink(initialText = "Строка 1\n")
        controller.onFinalTranscript(editorNewline, "Строка 2")
        assertEquals("Строка 1\nСтрока 2", editorNewline.fullVisibleText)
    }

    @Test
    fun voiceInputControllerFlushesPendingInterimOnStopAndRespectsSelectionReplacement() {
        var commits = 0
        val controller = VoiceInputController(onTextCommitted = { commits++ })

        // Active selection mid-word replaces selection without injecting leading space
        val selectedEditor = FakeEditorSink(initialText = "pre", selectedText = "old")
        controller.onInterimTranscript(selectedEditor, "Post")
        assertEquals("Post", selectedEditor.composingText)

        // Session stops before final event arrives -> interim text is preserved via finishComposingText
        controller.flushPendingComposing(selectedEditor)
        assertFalse(controller.hasActiveComposing)
        assertEquals("", selectedEditor.composingText)
        assertEquals("prePost", selectedEditor.fullVisibleText)
        assertEquals(1, commits)
    }

    @Test
    fun setupAndRealtimeAudioPayloadsMatchGeminiTranscribeLiveWireSchema() {
        val ruSmartSetup = JSONObject(
            GeminiLiveTranscriber.buildSetupJson(
                mode = VoiceTranscriptionMode.SMART,
                primaryLanguage = Language.RU,
            ),
        ).getJSONObject("setup")

        assertEquals("models/gemini-transcribe-live-1", ruSmartSetup.getString("model"))
        val modalities = ruSmartSetup.getJSONObject("generationConfig").getJSONArray("responseModalities")
        assertEquals(1, modalities.length())
        assertEquals("TEXT", modalities.getString(0))

        val ruTranscription = ruSmartSetup.getJSONObject("inputAudioTranscription")
        assertEquals("SMART", ruTranscription.getString("mode"))
        assertEquals("ru-RU", ruTranscription.getJSONArray("languageCodes").getString(0))
        assertEquals("en-US", ruTranscription.getJSONArray("languageCodes").getString(1))

        val enVerbatimSetup = JSONObject(
            GeminiLiveTranscriber.buildSetupJson(
                mode = VoiceTranscriptionMode.VERBATIM,
                primaryLanguage = Language.EN,
            ),
        ).getJSONObject("setup")
        val enTranscription = enVerbatimSetup.getJSONObject("inputAudioTranscription")
        assertEquals("VERBATIM", enTranscription.getString("mode"))
        assertEquals("en-US", enTranscription.getJSONArray("languageCodes").getString(0))
        assertEquals("ru-RU", enTranscription.getJSONArray("languageCodes").getString(1))

        // Audio chunk slices exact read length and Base64-encodes raw 16kHz PCM
        val raw = byteArrayOf(0x10, 0x20, 0x30, 0x40, 0x7F, 0x7F)
        val chunkJson = JSONObject(GeminiLiveTranscriber.buildAudioChunkJson(raw, length = 4))
        val audioObj = chunkJson.getJSONObject("realtimeInput").getJSONObject("audio")
        assertEquals("audio/pcm;rate=16000", audioObj.getString("mimeType"))
        assertArrayEquals(byteArrayOf(0x10, 0x20, 0x30, 0x40), Base64.getDecoder().decode(audioObj.getString("data")))

        val streamEnd = JSONObject(GeminiLiveTranscriber.buildAudioStreamEndJson())
        assertTrue(streamEnd.getJSONObject("realtimeInput").getBoolean("audioStreamEnd"))
    }

    @Test
    fun parseServerEventsAndClassifyErrorsHandleCamelSnakeAndAuthFailures() {
        assertEquals(
            listOf(GeminiLiveTranscriber.ServerEvent.SetupComplete),
            GeminiLiveTranscriber.parseServerEvents("""{"setupComplete":{}}"""),
        )
        assertEquals(
            listOf(GeminiLiveTranscriber.ServerEvent.InterimTranscript("привет")),
            GeminiLiveTranscriber.parseServerEvents(
                """{"serverContent":{"interimInputTranscription":{"text":"привет"}}}""",
            ),
        )
        assertEquals(
            listOf(
                GeminiLiveTranscriber.ServerEvent.FinalTranscript("Привет, мир."),
                GeminiLiveTranscriber.ServerEvent.TurnComplete,
            ),
            GeminiLiveTranscriber.parseServerEvents(
                """{"server_content":{"input_transcription":{"text":"Привет, мир.","finished":true},"turn_complete":true}}""",
            ),
        )
        assertEquals(
            listOf(GeminiLiveTranscriber.ServerEvent.ErrorMessage("API key not valid", 400)),
            GeminiLiveTranscriber.parseServerEvents(
                """{"error":{"code":400,"message":"API key not valid"}}""",
            ),
        )
        assertTrue(GeminiLiveTranscriber.parseServerEvents("not-json").isEmpty())

        assertEquals(
            VoiceErrorKind.AUTH,
            GeminiLiveTranscriber.classifyError(httpCode = 403, wsCode = null, message = null),
        )
        assertEquals(
            VoiceErrorKind.AUTH,
            GeminiLiveTranscriber.classifyError(httpCode = null, wsCode = 1008, message = "API key invalid"),
        )
        assertEquals(
            VoiceErrorKind.RATE_LIMIT,
            GeminiLiveTranscriber.classifyError(httpCode = 429, wsCode = null, message = null),
        )
        assertEquals(
            VoiceErrorKind.RATE_LIMIT,
            GeminiLiveTranscriber.classifyError(httpCode = null, wsCode = 1011, message = "RESOURCE_EXHAUSTED quota"),
        )
        assertEquals(
            VoiceErrorKind.NETWORK,
            GeminiLiveTranscriber.classifyError(httpCode = 503, wsCode = 1006, message = "Socket reset"),
        )
    }

    @Test
    fun micRmsAndLocalVoiceActivityTrackerIgnoreClicksAndConfirmSustainedSpeech() {
        val silence = ByteArray(640)
        assertEquals(0f, GeminiLiveTranscriber.computeNormalizedMicRms(silence, silence.size), 0.0001f)

        // Loud 16-bit PCM signal (~6000 amplitude -> ~1.0 normalized RMS)
        val loud = ByteArray(640)
        var i = 0
        while (i + 1 < loud.size) {
            val sample = 6_000.toShort().toInt()
            loud[i] = (sample and 0xFF).toByte()
            loud[i + 1] = ((sample shr 8) and 0xFF).toByte()
            i += 2
        }
        assertEquals(1.0f, GeminiLiveTranscriber.computeNormalizedMicRms(loud, loud.size), 0.01f)

        val vad = LocalVoiceActivityTracker()
        // Warmup quiet background + single isolated click must NOT confirm speech
        vad.onFrame(0.015f)
        vad.onFrame(0.016f)
        vad.onFrame(0.45f) // isolated tap/click
        vad.onFrame(0.015f)
        vad.onFrame(0.015f)
        assertFalse(vad.speechConfirmed)

        // 4 sustained speech frames (~160 ms) confirm speech deterministically
        vad.onFrame(0.25f)
        vad.onFrame(0.28f)
        vad.onFrame(0.22f)
        vad.onFrame(0.30f)
        assertTrue(vad.speechConfirmed)
    }

    @Test
    fun delayedCommitSelectionEchoDoesNotCorruptNextUtteranceSpacing() {
        val controller = VoiceInputController()
        val editor = FakeEditorSink()

        controller.onFinalTranscript(editor, "First line\n")
        // Utterance 2 begins composing before Android delivers Utterance 1's (-1, -1) selection echo
        controller.onInterimTranscript(editor, "Second")
        assertEquals("Second", editor.composingText)

        controller.onExternalCursorResetIfNoComposing(candidatesStart = -1, candidatesEnd = -1)
        controller.onInterimTranscript(editor, "Second line")
        assertEquals("Second line", editor.composingText)
        assertEquals("First line\nSecond line", editor.fullVisibleText)
    }
}
