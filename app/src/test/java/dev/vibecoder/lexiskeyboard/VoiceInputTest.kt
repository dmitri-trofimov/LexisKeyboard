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
        var deleteCalls: Int = 0
            private set
        var batchDepth: Int = 0
            private set

        val fullVisibleText: String
            get() = committedBefore.toString() + composingText

        override fun textBeforeCursor(maxChars: Int): CharSequence {
            // Mirror real Android BaseInputConnection: cursor sits at end of active composing text.
            val visible = fullVisibleText
            val start = (visible.length - maxChars).coerceAtLeast(0)
            return visible.substring(start, visible.length)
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

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
            deleteCalls++
            val deleteLen = beforeLength.coerceAtMost(committedBefore.length)
            if (deleteLen > 0) {
                committedBefore.delete(committedBefore.length - deleteLen, committedBefore.length)
            }
        }

        override fun beginBatchEdit() {
            batchDepth++
        }

        override fun endBatchEdit() {
            batchDepth--
        }

        fun simulateUserBackspace(chars: Int) {
            val deleteLen = chars.coerceAtMost(committedBefore.length)
            if (deleteLen > 0) {
                committedBefore.delete(committedBefore.length - deleteLen, committedBefore.length)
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
            listOf(GeminiLiveTranscriber.ServerEvent.InterimTranscript("Привет, м")),
            GeminiLiveTranscriber.parseServerEvents(
                """{"serverContent":{"inputTranscription":{"text":"Привет, м","finished":false}}}""",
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

    @Test
    fun smartCumulativeTranscriptsAfterPauseDoNotDuplicateAndSupportRetroactiveEdits() {
        var commits = 0
        val controller = VoiceInputController(onTextCommitted = { commits++ })
        val editor = FakeEditorSink(initialText = "Заметка:")

        controller.startSession(VoiceTranscriptionMode.SMART)

        // Turn 1 before pause
        controller.onInterimTranscript(editor, "привет это тест")
        assertEquals("Заметка: привет это тест", editor.fullVisibleText)
        controller.onFinalTranscript(editor, "Привет, это тест.")
        assertEquals("Заметка: Привет, это тест.", editor.fullVisibleText)
        assertEquals(0, editor.deleteCalls)

        // Pause, then Turn 2 continues: interim is per-turn, final is cumulative across the session
        controller.onInterimTranscript(editor, "а теперь продолжение")
        assertEquals("Заметка: Привет, это тест. а теперь продолжение", editor.fullVisibleText)
        controller.onFinalTranscript(editor, "Привет, это тест. А теперь продолжение.")
        assertEquals("Заметка: Привет, это тест. А теперь продолжение.", editor.fullVisibleText)
        assertEquals(0, editor.deleteCalls)
        assertEquals(0, editor.batchDepth)

        // Pause, then Turn 3 sends cumulative interim AND retroactively edits Turn 2 punctuation
        controller.onInterimTranscript(editor, "Привет, это тест. А теперь продолжение. и финал")
        assertEquals("Заметка: Привет, это тест. А теперь продолжение. и финал", editor.fullVisibleText)
        controller.onFinalTranscript(editor, "Привет, это тест. А теперь продолжение, и финал!")
        assertEquals("Заметка: Привет, это тест. А теперь продолжение, и финал!", editor.fullVisibleText)
        assertEquals(1, editor.deleteCalls)

        // Trailing duplicate final emitted on audioStreamEnd must be a no-op
        val commitsBeforeDup = commits
        controller.onFinalTranscript(editor, "Привет, это тест. А теперь продолжение, и финал!")
        assertEquals("Заметка: Привет, это тест. А теперь продолжение, и финал!", editor.fullVisibleText)
        assertEquals(commitsBeforeDup, commits)

        controller.endSession(editor)
        assertFalse(controller.hasActiveComposing)
    }

    @Test
    fun smartCumulativeVoiceEditPreservesEmojiSurrogatesAndHandlesUserBackspace() {
        val controller = VoiceInputController()
        val editor = FakeEditorSink()

        controller.startSession(VoiceTranscriptionMode.SMART)
        controller.onFinalTranscript(editor, "Отлично 😀")
        assertEquals("Отлично 😀", editor.fullVisibleText)

        // Voice edit replaces emoji sharing the same UTF-16 high surrogate without corrupting it
        controller.onFinalTranscript(editor, "Отлично 😁")
        assertEquals("Отлично 😁", editor.fullVisibleText)

        // User taps Backspace during the voice session, then continues speaking
        editor.simulateUserBackspace(chars = 2)
        controller.onEditorEdited()
        assertEquals("Отлично ", editor.fullVisibleText)

        controller.onFinalTranscript(editor, "Отлично 😁 Спасибо.")
        assertEquals("Отлично Спасибо.", editor.fullVisibleText)
    }

    @Test
    fun verbatimModeStillAppendsIndependentSegmentsAcrossPauses() {
        val controller = VoiceInputController()
        val editor = FakeEditorSink()

        controller.startSession(VoiceTranscriptionMode.VERBATIM)
        controller.onFinalTranscript(editor, "Да")
        controller.onFinalTranscript(editor, "Да")
        assertEquals("Да Да", editor.fullVisibleText)
    }

    @Test
    fun smartCumulativeHandlesNewlineBoundariesNullSinkTurn1BackspaceSelectionAndDetachedRetroactiveEdits() {
        // 1. Trailing newline in Turn 1 must not break cumulative prefix stripping
        val nlController = VoiceInputController()
        val nlEditor = FakeEditorSink()
        nlController.startSession(VoiceTranscriptionMode.SMART)
        nlController.onFinalTranscript(nlEditor, "First line\n")
        nlController.onInterimTranscript(nlEditor, "First line\nSecond")
        assertEquals("First line\nSecond", nlEditor.fullVisibleText)
        nlController.onFinalTranscript(nlEditor, "First line\nSecond line")
        assertEquals("First line\nSecond line", nlEditor.fullVisibleText)

        // 2. Transient null sink must not disable SMART cumulative mode mid-session
        nlController.onFinalTranscript(null, "ignored")
        nlController.onFinalTranscript(nlEditor, "First line\nSecond line. Third.")
        assertEquals("First line\nSecond line. Third.", nlEditor.fullVisibleText)

        // 3. Turn 1 Backspace clears stale sessionContext so spacing matches current editor state
        val bsController = VoiceInputController()
        val bsEditor = FakeEditorSink(initialText = "Hi")
        bsController.startSession(VoiceTranscriptionMode.SMART)
        bsController.onInterimTranscript(bsEditor, "test")
        bsController.flushPendingComposing(bsEditor)
        bsEditor.simulateUserBackspace(chars = bsEditor.fullVisibleText.length)
        bsController.onEditorEdited()
        bsController.onFinalTranscript(bsEditor, "Fresh.")
        assertEquals("Fresh.", bsEditor.fullVisibleText)

        // 4. Post-Backspace retroactive punctuation edit in Turn 1 must not duplicate Turn 1
        val retroController = VoiceInputController()
        val retroEditor = FakeEditorSink()
        retroController.startSession(VoiceTranscriptionMode.SMART)
        retroController.onFinalTranscript(retroEditor, "Привет, это тест.")
        retroEditor.simulateUserBackspace(chars = 1)
        retroController.onEditorEdited()
        retroController.onFinalTranscript(retroEditor, "Привет! Это тест. Дальше.")
        assertEquals("Привет, это тест Дальше.", retroEditor.fullVisibleText)

        // 5. Active user selection during pause blocks destructive deleteSurroundingText
        val selController = VoiceInputController()
        val selEditor = FakeEditorSink()
        selController.startSession(VoiceTranscriptionMode.SMART)
        selController.onFinalTranscript(selEditor, "Hello.")
        selEditor.selectedText = "keep"
        selController.onFinalTranscript(selEditor, "Hello! Next.")
        assertEquals(0, selEditor.deleteCalls)
        assertEquals("Hello.Next.", selEditor.fullVisibleText)
    }

    @Test
    fun voicePulseVisualizerSpawnsTravelingRipplesDuringContinuousSpeechAndModulatesSyllables() {
        val viz = VoicePulseVisualizer()

        // 1. Quiet background noise must not trigger ripples or raise core energy
        repeat(40) {
            viz.step(dtMs = 16f, rawAmplitude = 0.010f, canSpawnRipples = true, isTablet = false)
        }
        assertEquals(0, viz.activeRippleCount)
        assertEquals(0f, viz.coreLevel, 0.001f)

        // 2. Continuous flat loud speech must keep spawning distinct outward-traveling ripples
        // instead of stalling into a static ring
        repeat(40) { // 640 ms at 60 fps
            viz.step(dtMs = 16f, rawAmplitude = 0.45f, canSpawnRipples = true, isTablet = false)
        }
        assertTrue(
            "Expected >= 2 concurrent ripples during continuous speech, got ${viz.activeRippleCount}",
            viz.activeRippleCount >= 2,
        )
        val activeProgresses = (0 until viz.rippleCapacity)
            .filter { viz.isRippleActive(it) }
            .map { viz.rippleProgress(it) }
        assertTrue(
            "Expected distinct ripple radii in flight, got $activeProgresses",
            activeProgresses.max() - activeProgresses.min() > 0.25f,
        )

        // 3. Adaptive peak tracking keeps loud fluent speech dynamically modulated across syllable dips
        // (old fixed 0.24 ceiling pegged both 0.55 and 0.25 flat at 1.0)
        repeat(20) {
            viz.step(dtMs = 16f, rawAmplitude = 0.55f, canSpawnRipples = true, isTablet = false)
        }
        val peakCore = viz.coreLevel
        repeat(7) { // ~112 ms inter-syllable dip
            viz.step(dtMs = 16f, rawAmplitude = 0.16f, canSpawnRipples = true, isTablet = false)
        }
        val dipCore = viz.coreLevel
        assertTrue(
            "Expected syllable dip to visibly modulate coreLevel (peak=$peakCore, dip=$dipCore)",
            peakCore - dipCore > 0.20f,
        )
    }

    @Test
    fun voicePulseVisualizerDrainsCleanlyOnFinishingAndResetsCompletelyOnCancel() {
        val viz = VoicePulseVisualizer()

        // Launch ripples during active speech
        repeat(25) {
            viz.step(dtMs = 16f, rawAmplitude = 0.40f, canSpawnRipples = true, isTablet = false)
        }
        assertTrue(viz.activeRippleCount >= 1)
        assertTrue(viz.coreLevel > 0.4f)

        // FINISHING stops spawning new ripples while allowing active waves to travel out and expire
        repeat(60) { // 960 ms > max ripple duration
            viz.step(dtMs = 16f, rawAmplitude = 0f, canSpawnRipples = false, isTablet = false)
        }
        assertEquals(0, viz.activeRippleCount)
        assertTrue("Expected coreLevel to decay near zero, got ${viz.coreLevel}", viz.coreLevel < 0.02f)
        assertTrue("Expected auraLevel to decay near zero, got ${viz.auraLevel}", viz.auraLevel < 0.05f)

        // Reset immediately clears active ripples and envelopes (e.g. on detach/error/hide)
        repeat(25) {
            viz.step(dtMs = 16f, rawAmplitude = 0.40f, canSpawnRipples = true, isTablet = false)
        }
        assertTrue(viz.activeRippleCount >= 1)
        viz.reset()
        assertEquals(0, viz.activeRippleCount)
        assertEquals(0f, viz.coreLevel, 0.0001f)
        assertEquals(0f, viz.auraLevel, 0.0001f)

        // After reset, tablet mode immediately uses the lower tablet baseline floor
        repeat(6) {
            viz.step(dtMs = 16f, rawAmplitude = 0.12f, canSpawnRipples = true, isTablet = true)
        }
        assertTrue(
            "Expected tablet speech amplitude 0.12 to animate promptly after reset, got ${viz.coreLevel}",
            viz.coreLevel > 0.55f,
        )

        // Syllable accent launches a 2nd ripple within the 190..279 ms window (faster than 280 ms steady cadence)
        viz.reset()
        viz.step(dtMs = 16f, rawAmplitude = 0.40f, canSpawnRipples = true, isTablet = false)
        assertEquals(1, viz.activeRippleCount)
        assertEquals(0f, viz.rippleAlphaFraction(0), 0.0001f)
        assertEquals(0f, viz.rippleEasedProgress(0), 0.0001f)
        assertEquals(0f, viz.rippleAlphaFraction(1), 0.0001f)

        // Dip for 176 ms (11 * 16 ms), then sharp accent at 192 ms -> triggers accentTrigger before 280 ms
        repeat(11) {
            viz.step(dtMs = 16f, rawAmplitude = 0.02f, canSpawnRipples = true, isTablet = false)
        }
        assertEquals(1, viz.activeRippleCount)
        assertTrue(viz.rippleAlphaFraction(0) in 0f..1f)
        assertTrue(viz.rippleEasedProgress(0) in 0f..1f)
        viz.step(dtMs = 16f, rawAmplitude = 0.60f, canSpawnRipples = true, isTablet = false)
        viz.step(dtMs = 16f, rawAmplitude = 0.60f, canSpawnRipples = true, isTablet = false)
        assertEquals(2, viz.activeRippleCount)

        // Oversized dtMs frame spike clamps to 64 ms so active ripples are not skipped in one jump
        val beforeSpike = viz.rippleProgress(1)
        viz.step(dtMs = 500f, rawAmplitude = 0f, canSpawnRipples = false, isTablet = false)
        assertTrue(viz.isRippleActive(1))
        assertTrue(viz.rippleProgress(1) - beforeSpike < 0.15f)
    }
}
