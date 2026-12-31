package dev.vibecoder.lexiskeyboard

/**
 * Top-left toolbar action state: either the default Settings gear icon, or the contextual
 * `✨` AI proofread button when an eligible multi-word message is present.
 */
enum class AiProofreadUiState {
    HIDDEN,
    READY,
    LOADING,
    UNDO_AVAILABLE,
}

/**
 * Pure-Kotlin stateful controller coordinating:
 * - Active word composition (`setComposingText`), spatial `(x, y)` tap buffers, and field eligibility
 * - Yandex-style 3-slot live suggestions (`[ 2nd | 1st | 3rd ]`, zero raw prefix echo)
 * - Auto-correction on Space / punctuation, `«typed»` literal keep + personal dictionary learning,
 *   and 1-tap `Backspace` revert
 * - Phantom space absorption before punctuation after tapping a suggestion chip
 * - Optional double-space period (`␣␣ -> ". "`, disabled by default)
 * - Pause-triggered (`380 ms`) Gemini cloud next-word continuations and 1-tap `✨` proofreading + undo
 */
class TypingSessionController(
    private val getEngine: () -> PredictionEngine?,
    private val assistant: GeminiTextAssistant? = null,
    private val scheduleDelayed: (delayMs: Long, task: Runnable) -> Unit = { _, _ -> },
    private val cancelScheduled: (task: Runnable) -> Unit = {},
    private val onUiStateChanged: () -> Unit = {},
) {
    interface EditorAccessor {
        fun textBeforeCursor(maxChars: Int): CharSequence?
        fun textAfterCursor(maxChars: Int): CharSequence?
        fun selectedText(): CharSequence?
        fun fullFieldText(): String?
        fun setComposingText(text: String)
        fun commitText(text: String)
        fun finishComposingText()
        fun deleteSurroundingText(beforeLength: Int, afterLength: Int)
        fun replaceAllText(newText: String)
        fun setSelection(start: Int, end: Int): Boolean = false
        fun selectionRange(): Pair<Int, Int>? = null
        fun beginBatchEdit()
        fun endBatchEdit()
    }

    private data class UndoAutocorrectState(
        val originalTyped: String,
        val committedSpan: String,
        val wasAutoCorrect: Boolean = true,
    )

    private data class ProofreadUndoSnapshot(
        val originalFullText: String?,
        val replacedFullText: String?,
        val originalSelectedText: String? = null,
        val replacedSelectedText: String? = null,
        val selectionStart: Int = -1,
    )

    internal data class WordUnderCursor(
        val word: String,
        val leftLength: Int,
        val rightLength: Int,
    )

    var suggestionsEnabled: Boolean = KeyboardSettings.DEFAULT_SUGGESTIONS_ENABLED
    var autoCorrectEnabled: Boolean = KeyboardSettings.DEFAULT_AUTOCORRECT_ENABLED
    var restoreRussianYoEnabled: Boolean = KeyboardSettings.DEFAULT_RESTORE_RUSSIAN_YO
    var autoCapitalizationEnabled: Boolean = KeyboardSettings.DEFAULT_AUTO_CAPITALIZATION
    var doubleSpacePeriodEnabled: Boolean = KeyboardSettings.DEFAULT_DOUBLE_SPACE_PERIOD
    var cloudSuggestionsEnabled: Boolean = KeyboardSettings.DEFAULT_CLOUD_SUGGESTIONS_ENABLED
    var aiProofreadEnabled: Boolean = KeyboardSettings.DEFAULT_AI_PROOFREAD_ENABLED
    var userUnlocked: Boolean = true

    private var currentInputType: Int = KeyboardState.TYPE_CLASS_TEXT
    private var currentImeOptions: Int = 0
    private var currentPage: KeyboardPage = KeyboardPage.LETTERS
    private var currentLanguage: Language = Language.EN

    private val composingWord = StringBuilder(48)
    private val composingTaps = ArrayList<SpatialTouchModel.TapSample>(48)
    private var hasCachedComposingPrefix: Boolean = false
    private var cachedBeforeComposingRaw: String = ""
    private var cachedSentenceWordsBeforeComposing: List<String> = emptyList()
    private var cachedPrefixWordCountBeforeComposing: Int = 0
    private var cachedHasWordAfterCursor: Boolean = false
    private var suppressedAutocorrectWord: String? = null
    private var revertedAutocorrectActive: Boolean = false
    private var phantomSpacePending: Boolean = false
    private var undoAutocorrect: UndoAutocorrectState? = null
    private var proofreadUndo: ProofreadUndoSnapshot? = null
    private var isProofreadingInFlight: Boolean = false
    private var expectedInternalCommitTail: String? = null
    private var pendingPreComposingCommitEcho: Boolean = false
    private var pendingCloudContext: String = ""
    private var inspectedWord: WordUnderCursor? = null
    private var cursorWord: WordUnderCursor? = null

    var currentEvaluation: SuggestionEvaluation = SuggestionEvaluation.EMPTY
        private set

    var aiProofreadUiState: AiProofreadUiState = AiProofreadUiState.HIDDEN
        private set

    val canAddCurrentWordToDictionary: Boolean
        get() {
            if (!isFieldEligibleForPredictions || !isPersonalizedLearningAllowed) return false
            val engine = getEngine() ?: return false
            val word = if (composingWord.isNotEmpty()) {
                composingWord.toString()
            } else {
                cursorWord?.word ?: return false
            }
            if (!matchesLanguageScript(word, currentLanguage)) return false
            if (PersonalDictionary.validateWord(word) != null) return false
            return !hasExactPersonalDisplay(engine.personalDictionary, word, currentLanguage)
        }

    val hasActiveComposing: Boolean
        get() = composingWord.isNotEmpty()

    val activeComposingText: String
        get() = composingWord.toString()

    var apiKeyProvider: () -> String = { "" }

    private val cloudContinuationRunnable = Runnable {
        triggerCloudContinuationsNow()
    }

    val isFieldTypeEligible: Boolean
        get() = currentPage != KeyboardPage.NUMPAD &&
            isInputTypeEligibleForPredictions(currentInputType)

    val isFieldEligibleForPredictions: Boolean
        get() = suggestionsEnabled && isFieldTypeEligible

    val isPersonalizedLearningAllowed: Boolean
        get() = userUnlocked && (currentImeOptions and IME_FLAG_NO_PERSONALIZED_LEARNING) == 0

    fun onStartInput(
        inputType: Int,
        imeOptions: Int,
        language: Language,
        page: KeyboardPage,
        editor: EditorAccessor?,
    ) {
        cancelPendingCloudAndProofread()
        currentInputType = inputType
        currentImeOptions = imeOptions
        currentLanguage = language
        currentPage = page
        clearTransientState()
        refreshIdleSuggestions(editor, scheduleCloud = false)
        refreshProofreadAvailability(editor)
    }

    fun onFinishInput() {
        cancelPendingCloudAndProofread()
        clearTransientState()
        aiProofreadUiState = AiProofreadUiState.HIDDEN
    }

    fun cancelPendingAi(editor: EditorAccessor?) {
        cancelPendingCloudAndProofread()
        refreshProofreadAvailability(editor)
    }

    fun onLanguageOrPageChanged(
        language: Language,
        page: KeyboardPage,
        editor: EditorAccessor?,
        finalizeComposing: Boolean,
    ) {
        cancelContinuationsOnly()
        val prevLang = currentLanguage
        val prevPage = currentPage
        currentLanguage = language
        currentPage = page
        if (page == KeyboardPage.NUMPAD) {
            cancelProofreadOnly()
            clearProofreadUndoIfAny()
        }
        if (finalizeComposing || prevLang != language || page == KeyboardPage.NUMPAD || prevPage == KeyboardPage.NUMPAD) {
            finalizeActiveComposingIfAny(editor)
            phantomSpacePending = false
            undoAutocorrect = null
            if (page == KeyboardPage.NUMPAD || !isFieldEligibleForPredictions) {
                inspectedWord = null
                cursorWord = null
                currentEvaluation = SuggestionEvaluation.EMPTY
            } else {
                refreshIdleSuggestions(editor, scheduleCloud = false)
            }
        }
        refreshProofreadAvailability(editor)
    }

    fun onEngineReady(editor: EditorAccessor?) {
        if (!isFieldEligibleForPredictions || editor == null) return
        if (composingWord.isNotEmpty()) {
            recomputeComposingEvaluation(editor)
        } else {
            refreshIdleSuggestions(editor, scheduleCloud = false)
        }
        onUiStateChanged()
    }

    fun onPreferencesUpdated(editor: EditorAccessor?) {
        if (!isFieldTypeEligible) {
            cancelPendingCloudAndProofread()
        }
        if (!isFieldEligibleForPredictions) {
            cancelContinuationsOnly()
            finalizeActiveComposingIfAny(editor)
            inspectedWord = null
            cursorWord = null
            currentEvaluation = SuggestionEvaluation.EMPTY
        } else if (composingWord.isNotEmpty() && editor != null) {
            recomputeComposingEvaluation(editor)
        } else if (editor != null) {
            refreshIdleSuggestions(editor, scheduleCloud = false)
        }
        if (!cloudSuggestionsEnabled) {
            cancelContinuationsOnly()
        }
        if (!aiProofreadEnabled && isProofreadingInFlight) {
            cancelProofreadOnly()
        }
        refreshProofreadAvailability(editor)
        onUiStateChanged()
    }

    /**
     * Handles an input character (`CommitText`) with optional touch geometry `(touchXPx, touchYPx)`.
     * Returns the effective text snippet committed/appended for auto-capitalization boundary checks.
     */
    fun onTextKeyCommitted(
        text: String,
        editor: EditorAccessor?,
        touchXPx: Float = -1f,
        touchYPx: Float = -1f,
        viewWidthPx: Float = 0f,
        density: Float = 1f,
        viewHeightPx: Float = 0f,
        topBarHeightPx: Float = 0f,
    ): String {
        cancelPendingCloudAndProofread()
        clearProofreadUndoIfAny()
        if (editor == null || text.isEmpty()) return text

        if (!isFieldEligibleForPredictions) {
            finalizeActiveComposingIfAny(editor)
            commitNonWordText(text, editor)
            refreshProofreadAvailability(editor)
            return text
        }

        if (currentPage != KeyboardPage.LETTERS && !isMidWordConnector(text)) {
            commitNonWordText(text, editor)
            refreshProofreadAvailability(editor)
            return text
        }

        val isWordChar = isWordPiece(text, hasExistingComposing = composingWord.isNotEmpty())
        if (!isWordChar) {
            commitNonWordText(text, editor)
            refreshProofreadAvailability(editor)
            return text
        }

        // Active word typing!
        val hadPendingCommitEcho = expectedInternalCommitTail != null
        inspectedWord = null
        cursorWord = null
        phantomSpacePending = false
        undoAutocorrect = null
        expectedInternalCommitTail = null
        suppressedAutocorrectWord = null
        revertedAutocorrectActive = false

        val engine = getEngine()
        if (composingWord.isEmpty() && editor.selectedText().isNullOrEmpty()) {
            val after = editor.textAfterCursor(2)?.toString().orEmpty()
            if (startsWithWordChar(after)) {
                recordInternalCommitTail(text)
                editor.commitText(text)
                refreshIdleSuggestions(editor, scheduleCloud = false)
                refreshProofreadAvailability(editor)
                return text
            }
            val rawBefore = editor.textBeforeCursor(LOOKBACK_CONTEXT_CHARS)?.toString().orEmpty()
            val existingWord = extractTrailingWord(
                rawBefore,
                currentLanguage,
                allowTrailingConnector = true,
            )
            if (hadPendingCommitEcho) {
                pendingPreComposingCommitEcho = true
            }
            if (existingWord.isNotEmpty()) {
                val prefixBefore = rawBefore.substring(0, rawBefore.length - existingWord.length)
                cacheComposingPrefix(prefixBefore, after, editor)
                populateComposingFromExistingWord(existingWord)
                appendTextToComposing(text, engine, touchXPx, touchYPx, viewWidthPx, density, viewHeightPx, topBarHeightPx)
                editor.beginBatchEdit()
                editor.deleteSurroundingText(existingWord.length, 0)
                editor.setComposingText(composingWord.toString())
                editor.endBatchEdit()
            } else {
                cacheComposingPrefix(rawBefore, after, editor)
                appendTextToComposing(text, engine, touchXPx, touchYPx, viewWidthPx, density, viewHeightPx, topBarHeightPx)
                editor.setComposingText(composingWord.toString())
            }
        } else {
            appendTextToComposing(text, engine, touchXPx, touchYPx, viewWidthPx, density, viewHeightPx, topBarHeightPx)
            editor.setComposingText(composingWord.toString())
        }

        recomputeComposingEvaluation(editor)
        refreshProofreadAvailability(editor)
        return text
    }

    /**
     * Handles the Space key (`KeyAction.Space`), returning the effective trailing string committed
     * (e.g. `" "` or `". "`) so auto-capitalization updates accurately.
     */
    fun onSpacePressed(
        editor: EditorAccessor?,
        shouldCapitalizeNextEvaluator: (committedSuffix: String) -> Boolean,
    ): String {
        cancelPendingCloudAndProofread()
        clearProofreadUndoIfAny()
        if (editor == null) return " "

        if (!isFieldTypeEligible) {
            finalizeActiveComposingIfAny(editor)
            recordInternalCommitTail(" ")
            editor.commitText(" ")
            refreshProofreadAvailability(editor)
            return " "
        }
        if (!isFieldEligibleForPredictions) {
            finalizeActiveComposingIfAny(editor)
        }

        val engine = getEngine()
        if (composingWord.isNotEmpty()) {
            val typed = composingWord.toString()
            val recentWords = extractRecentSentenceWordsBeforeComposing(editor)
            val hadCachedPrefix = hasCachedComposingPrefix
            val prefixBeforeRaw = cachedBeforeComposingRaw
            val hadWordAfter = cachedHasWordAfterCursor
            val autoCand = currentEvaluation.autoCommitCandidate
            val finalWord = if (autoCand != null &&
                !(suppressedAutocorrectWord != null && suppressedAutocorrectWord.equals(typed, ignoreCase = true))
            ) {
                autoCand.text
            } else {
                typed
            }
            val langCode = resolveWordLangCode(
                finalWord,
                autoCand?.langCode
                    ?: if (currentLanguage == Language.RU) BinaryLexicon.LANG_RU else BinaryLexicon.LANG_EN,
            )

            val spanToCommit = "$finalWord "
            recordInternalCommitTail(spanToCommit)
            editor.beginBatchEdit()
            editor.commitText(spanToCommit)
            editor.endBatchEdit()

            if (isPersonalizedLearningAllowed && engine != null) {
                recordKnownBigramIfEligible(engine, recentWords.lastOrNull(), finalWord, langCode)
            }

            undoAutocorrect = if (finalWord != typed) {
                UndoAutocorrectState(
                    originalTyped = typed,
                    committedSpan = spanToCommit,
                )
            } else {
                null
            }

            clearComposingBuffersOnly()
            phantomSpacePending = false

            val capNext = shouldCapitalizeNextEvaluator(spanToCommit)
            val updatedWords = (recentWords + finalWord).takeLast(12)
            currentEvaluation = engine?.predictNextWord(currentLanguage, updatedWords, capNext)
                ?: SuggestionEvaluation.EMPTY
            val knownBeforeAfterCommit = if (hadCachedPrefix) prefixBeforeRaw + spanToCommit else null
            scheduleCloudContinuationsIfEligible(editor, knownBeforeAfterCommit)
            refreshProofreadAvailability(
                editor = editor,
                knownBefore = knownBeforeAfterCommit,
                knownHasWordAfter = if (hadCachedPrefix) hadWordAfter else null,
            )
            return spanToCommit
        }

        // Composing is empty: check optional Double-Space Period ("  " -> ". ")
        inspectedWord = null
        cursorWord = null
        undoAutocorrect = null
        if (doubleSpacePeriodEnabled && !phantomSpacePending) {
            val before = editor.textBeforeCursor(4)?.toString().orEmpty()
            if (before.length >= 2 &&
                before[before.length - 1] == ' ' &&
                before[before.length - 2].isLetterOrDigit()
            ) {
                recordInternalCommitTail(". ")
                editor.beginBatchEdit()
                editor.deleteSurroundingText(1, 0)
                editor.commitText(". ")
                editor.endBatchEdit()
                phantomSpacePending = false
                currentEvaluation = SuggestionEvaluation.EMPTY
                refreshProofreadAvailability(editor)
                return ". "
            }
        }

        phantomSpacePending = false
        recordInternalCommitTail(" ")
        editor.commitText(" ")
        refreshIdleSuggestions(editor, scheduleCloud = true)
        refreshProofreadAvailability(editor)
        return " "
    }

    /**
     * Commits a tapped suggestion slot (`0..2`) from [currentEvaluation], or saves an in-place
     * `«word»` literal chip on [inspectedWord] without mutating editor text.
     * Returns the committed text or null if no editor text was inserted.
     */
    fun onSuggestionSlotTapped(
        slotIndex: Int,
        editor: EditorAccessor?,
        shouldCapitalizeNextEvaluator: (committedSuffix: String) -> Boolean,
    ): String? {
        if (editor == null) return null
        val cand = currentEvaluation.slots.getOrNull(slotIndex) ?: return null
        cancelPendingCloudAndProofread()

        val engine = getEngine()
        val wasComposing = composingWord.isNotEmpty()
        val activeInspected = inspectedWord
        if (!wasComposing && activeInspected != null) {
            inspectedWord = null
            if (!editor.selectedText().isNullOrEmpty()) {
                cursorWord = null
                currentEvaluation = SuggestionEvaluation.EMPTY
                onUiStateChanged()
                return null
            }
            val rawBefore = editor.textBeforeCursor(LOOKBACK_CONTEXT_CHARS)?.toString().orEmpty()
            val rawAfter = editor.textAfterCursor(AFTER_CURSOR_WORD_CHARS)?.toString().orEmpty()
            val live = extractWordUnderCursor(rawBefore, rawAfter, currentLanguage)
            if (live == null || live.word != activeInspected.word) {
                refreshIdleSuggestions(editor, scheduleCloud = false)
                refreshProofreadAvailability(editor)
                onUiStateChanged()
                return null
            }
            val prefixBeforeWord = rawBefore.substring(0, rawBefore.length - live.leftLength)
            val recentWords = extractSentenceWords(prefixBeforeWord)
            val fallbackLang = if (currentLanguage == Language.RU) BinaryLexicon.LANG_RU else BinaryLexicon.LANG_EN
            if (cand.isLiteralKeep) {
                val wordToSave = cand.rawCommitText
                val langCode = resolveWordLangCode(
                    wordToSave,
                    if (cand.langCode == BinaryLexicon.LANG_EN) fallbackLang else cand.langCode,
                )
                return learnCursorWordInPlace(editor, engine, wordToSave, langCode, recentWords)
            }

            clearProofreadUndoIfAny()
            val wordToCommit = cand.text
            val langCode = resolveWordLangCode(
                wordToCommit,
                if (cand.langCode == BinaryLexicon.LANG_EN) fallbackLang else cand.langCode,
            )
            val afterRest = rawAfter.substring(live.rightLength)
            val isEndOfText = afterRest.isEmpty() || afterRest == " "
            val deleteAfter = live.rightLength + if (afterRest == " ") 1 else 0
            val committedSpan = if (isEndOfText) "$wordToCommit " else wordToCommit

            if (isEndOfText || live.leftLength != committedSpan.length) {
                recordInternalCommitTail(committedSpan)
            } else {
                expectedInternalCommitTail = null
            }
            editor.beginBatchEdit()
            editor.deleteSurroundingText(live.leftLength, deleteAfter)
            editor.commitText(committedSpan)
            editor.endBatchEdit()

            if (isPersonalizedLearningAllowed && engine != null) {
                val tokens = wordToCommit.trim().split(WHITESPACE_REGEX)
                var prev = recentWords.lastOrNull()
                for (token in tokens) {
                    val tokenLang = if (tokens.size == 1) langCode else resolveWordLangCode(token, fallbackLang)
                    recordKnownBigramIfEligible(engine, prev, token, tokenLang)
                    prev = token
                }
            }

            undoAutocorrect = null
            phantomSpacePending = isEndOfText

            if (isEndOfText) {
                cursorWord = null
                val capNext = shouldCapitalizeNextEvaluator(committedSpan)
                val updatedWords = (recentWords + splitIntoWords(wordToCommit)).takeLast(12)
                currentEvaluation = engine?.predictNextWord(currentLanguage, updatedWords, capNext)
                    ?: SuggestionEvaluation.EMPTY
                val knownBeforeAfter = prefixBeforeWord + committedSpan
                scheduleCloudContinuationsIfEligible(editor, knownBeforeAfter)
                refreshProofreadAvailability(
                    editor = editor,
                    knownBefore = knownBeforeAfter,
                    knownHasWordAfter = false,
                )
            } else {
                refreshIdleSuggestions(editor, scheduleCloud = false)
                refreshProofreadAvailability(editor)
            }
            return committedSpan
        }

        val wordToCommit = if (cand.isLiteralKeep) cand.rawCommitText else cand.text
        val fallbackLang = if (currentLanguage == Language.RU) BinaryLexicon.LANG_RU else BinaryLexicon.LANG_EN
        val langCode = if (cand.isLiteralKeep) {
            resolveWordLangCode(wordToCommit, cand.langCode)
        } else {
            resolveWordLangCode(wordToCommit, if (cand.langCode == BinaryLexicon.LANG_EN) fallbackLang else cand.langCode)
        }
        return commitWordWithPhantomSpace(
            editor = editor,
            engine = engine,
            wordToCommit = wordToCommit,
            langCode = langCode,
            fallbackLang = fallbackLang,
            learnIntoPersonalDict = cand.isLiteralKeep,
            wasAutoCorrectCandidate = cand.isAutoCorrect,
            shouldCapitalizeNextEvaluator = shouldCapitalizeNextEvaluator,
        )
    }

    /**
     * Adds the active composing word or word touching the collapsed cursor to [PersonalDictionary].
     * - When composing: learns the word, commits `"$word "` with [phantomSpacePending] = true,
     *   records any eligible bigram, transitions to next-word predictions, and returns `"$word "`.
     * - When inspecting a cursor word: learns the word in place without mutating editor text,
     *   records any eligible bigram, refreshes suggestions/UI, and returns `null`.
     */
    fun onAddCurrentWordToDictionary(
        editor: EditorAccessor?,
        shouldCapitalizeNextEvaluator: (committedSuffix: String) -> Boolean,
    ): String? {
        if (editor == null || !isFieldEligibleForPredictions || !isPersonalizedLearningAllowed) {
            return null
        }
        val engine = getEngine() ?: return null
        val fallbackLang = if (currentLanguage == Language.RU) BinaryLexicon.LANG_RU else BinaryLexicon.LANG_EN

        if (composingWord.isNotEmpty()) {
            val wordToSave = composingWord.toString()
            if (!matchesLanguageScript(wordToSave, currentLanguage) ||
                PersonalDictionary.validateWord(wordToSave) != null ||
                hasExactPersonalDisplay(engine.personalDictionary, wordToSave, currentLanguage)
            ) {
                return null
            }
            cancelPendingCloudAndProofread()
            return commitWordWithPhantomSpace(
                editor = editor,
                engine = engine,
                wordToCommit = wordToSave,
                langCode = resolveWordLangCode(wordToSave, fallbackLang),
                fallbackLang = fallbackLang,
                learnIntoPersonalDict = true,
                wasAutoCorrectCandidate = false,
                shouldCapitalizeNextEvaluator = shouldCapitalizeNextEvaluator,
            )
        }

        if (!editor.selectedText().isNullOrEmpty()) {
            inspectedWord = null
            cursorWord = null
            currentEvaluation = SuggestionEvaluation.EMPTY
            onUiStateChanged()
            return null
        }

        val expectedWord = cursorWord?.word
        val rawBefore = editor.textBeforeCursor(LOOKBACK_CONTEXT_CHARS)?.toString().orEmpty()
        val rawAfter = editor.textAfterCursor(AFTER_CURSOR_WORD_CHARS)?.toString().orEmpty()
        val live = extractWordUnderCursor(rawBefore, rawAfter, currentLanguage)
        if (expectedWord == null ||
            live == null ||
            live.word != expectedWord ||
            PersonalDictionary.validateWord(live.word) != null ||
            hasExactPersonalDisplay(engine.personalDictionary, live.word, currentLanguage)
        ) {
            refreshIdleSuggestions(editor, scheduleCloud = false)
            refreshProofreadAvailability(editor)
            onUiStateChanged()
            return null
        }

        cancelPendingCloudAndProofread()
        val wordToSave = live.word
        val prefixBeforeWord = rawBefore.substring(0, rawBefore.length - live.leftLength)
        val recentWords = extractSentenceWords(prefixBeforeWord)
        val langCode = resolveWordLangCode(wordToSave, fallbackLang)
        return learnCursorWordInPlace(editor, engine, wordToSave, langCode, recentWords)
    }

    private fun learnCursorWordInPlace(
        editor: EditorAccessor,
        engine: PredictionEngine?,
        wordToSave: String,
        langCode: Int,
        recentWords: List<String>,
    ): String? {
        if (isPersonalizedLearningAllowed &&
            engine != null &&
            PersonalDictionary.validateWord(wordToSave) == null
        ) {
            engine.personalDictionary.learnWord(wordToSave, langCode)
            recordKnownBigramIfEligible(engine, recentWords.lastOrNull(), wordToSave, langCode)
        }
        undoAutocorrect = null
        phantomSpacePending = false
        refreshIdleSuggestions(editor, scheduleCloud = false)
        refreshProofreadAvailability(editor)
        onUiStateChanged()
        return null
    }

    private fun commitWordWithPhantomSpace(
        editor: EditorAccessor,
        engine: PredictionEngine?,
        wordToCommit: String,
        langCode: Int,
        fallbackLang: Int,
        learnIntoPersonalDict: Boolean,
        wasAutoCorrectCandidate: Boolean,
        shouldCapitalizeNextEvaluator: (committedSuffix: String) -> Boolean,
    ): String {
        clearProofreadUndoIfAny()
        val wasComposing = composingWord.isNotEmpty()
        val originalTyped = composingWord.toString()
        val recentWords = extractRecentSentenceWordsBeforeComposing(editor)
        val committedSpan = "$wordToCommit "

        recordInternalCommitTail(committedSpan)
        editor.beginBatchEdit()
        editor.commitText(committedSpan)
        editor.endBatchEdit()

        val newContextWords = splitIntoWords(wordToCommit)
        if (isPersonalizedLearningAllowed && engine != null) {
            if (learnIntoPersonalDict && PersonalDictionary.validateWord(wordToCommit) == null) {
                engine.personalDictionary.learnWord(wordToCommit, langCode)
            }
            val tokens = wordToCommit.trim().split(WHITESPACE_REGEX)
            var prev = recentWords.lastOrNull()
            for (token in tokens) {
                val tokenLang = if (tokens.size == 1) langCode else resolveWordLangCode(token, fallbackLang)
                recordKnownBigramIfEligible(engine, prev, token, tokenLang)
                prev = token
            }
        }

        undoAutocorrect = if (wasComposing && !learnIntoPersonalDict && wordToCommit != originalTyped) {
            UndoAutocorrectState(
                originalTyped = originalTyped,
                committedSpan = committedSpan,
                wasAutoCorrect = wasAutoCorrectCandidate,
            )
        } else {
            null
        }

        val hadCachedPrefix = wasComposing && hasCachedComposingPrefix
        val prefixBeforeRaw = cachedBeforeComposingRaw
        val hadWordAfter = cachedHasWordAfterCursor

        clearComposingBuffersOnly()
        phantomSpacePending = true

        val capNext = shouldCapitalizeNextEvaluator(committedSpan)
        val updatedWords = (recentWords + newContextWords).takeLast(12)
        currentEvaluation = engine?.predictNextWord(currentLanguage, updatedWords, capNext)
            ?: SuggestionEvaluation.EMPTY
        val knownBeforeAfterCommit = if (hadCachedPrefix) prefixBeforeRaw + committedSpan else null
        scheduleCloudContinuationsIfEligible(editor, knownBeforeAfterCommit)
        refreshProofreadAvailability(
            editor = editor,
            knownBefore = knownBeforeAfterCommit,
            knownHasWordAfter = if (hadCachedPrefix) hadWordAfter else null,
        )
        return committedSpan
    }

    /**
     * Handles `Backspace` when an AI proofread undo, autocorrect undo, or active composing word is
     * present. Returns `true` if handled here, or `false` if normal grapheme deletion should run.
     */
    fun onBackspacePressed(editor: EditorAccessor?): Boolean {
        cancelPendingCloudAndProofread()
        if (editor == null) return false

        // 1. One-tap undo of `✨` AI proofread / translation
        if (performProofreadUndo(editor)) {
            refreshProofreadAvailability(editor)
            return true
        }

        // 2. One-tap undo of Space / punctuation autocorrection or suggestion replacement
        val undo = undoAutocorrect
        if (undo != null) {
            undoAutocorrect = null
            val before = editor.textBeforeCursor(undo.committedSpan.length)?.toString()
            if (before == undo.committedSpan) {
                editor.beginBatchEdit()
                editor.deleteSurroundingText(undo.committedSpan.length, 0)
                // Restore exact typed characters as active composing word with autocorrect suppressed
                if (expectedInternalCommitTail != null) {
                    pendingPreComposingCommitEcho = true
                    expectedInternalCommitTail = null
                }
                invalidateComposingPrefixCache()
                populateComposingFromExistingWord(undo.originalTyped)
                suppressedAutocorrectWord = undo.originalTyped
                revertedAutocorrectActive = undo.wasAutoCorrect
                phantomSpacePending = false
                editor.setComposingText(undo.originalTyped)
                editor.endBatchEdit()
                recomputeComposingEvaluation(editor)
                refreshProofreadAvailability(editor)
                return true
            }
        }

        // 3. Delete last character inside active composingWord
        if (composingWord.isNotEmpty()) {
            val delLen = InputController.computeDeleteLength(composingWord).coerceAtLeast(1)
            val newLen = (composingWord.length - delLen).coerceAtLeast(0)
            composingWord.setLength(newLen)
            repeat(delLen.coerceAtMost(composingTaps.size)) {
                composingTaps.removeAt(composingTaps.lastIndex)
            }
            suppressedAutocorrectWord = null
            revertedAutocorrectActive = false
            phantomSpacePending = false
            if (composingWord.isEmpty()) {
                clearComposingBuffersOnly()
                expectedInternalCommitTail = null
                editor.commitText("")
                refreshIdleSuggestions(editor, scheduleCloud = false)
            } else {
                editor.setComposingText(composingWord.toString())
                recomputeComposingEvaluation(editor)
            }
            refreshProofreadAvailability(editor)
            return true
        }

        // 4. Re-attach trailing word when deleting whitespace/punctuation right after it
        if (isFieldEligibleForPredictions && editor.selectedText().isNullOrEmpty()) {
            val rawBefore = editor.textBeforeCursor(LOOKBACK_CONTEXT_CHARS)?.toString().orEmpty()
            val delLen = InputController.computeDeleteLength(rawBefore)
            if (delLen > 0 && delLen <= rawBefore.length) {
                val remainingBefore = rawBefore.substring(0, rawBefore.length - delLen)
                val after = editor.textAfterCursor(2)?.toString().orEmpty()
                if (!startsWithWordChar(after)) {
                    val trailingWord = extractTrailingWord(
                        remainingBefore,
                        currentLanguage,
                        allowTrailingConnector = false,
                    )
                    if (trailingWord.isNotEmpty()) {
                        if (expectedInternalCommitTail != null) {
                            pendingPreComposingCommitEcho = true
                            expectedInternalCommitTail = null
                        }
                        inspectedWord = null
                        cursorWord = null
                        val prefixBefore = remainingBefore.substring(0, remainingBefore.length - trailingWord.length)
                        cacheComposingPrefix(prefixBefore, after, editor)
                        populateComposingFromExistingWord(trailingWord)
                        suppressedAutocorrectWord = trailingWord
                        revertedAutocorrectActive = false
                        phantomSpacePending = false
                        editor.beginBatchEdit()
                        editor.deleteSurroundingText(delLen + trailingWord.length, 0)
                        editor.setComposingText(trailingWord)
                        editor.endBatchEdit()
                        recomputeComposingEvaluation(editor)
                        refreshProofreadAvailability(editor)
                        return true
                    }
                }
            }
        }

        // 5. Delegate to normal InputController.deleteBackward
        phantomSpacePending = false
        return false
    }

    /**
     * Handles accelerating hold-repeat Backspace ticks, draining any active composing word cleanly
     * without re-attaching trailing committed words on every tick. Returns the remaining number of
     * graphemes still to be deleted directly from the editor (`0` if fully handled here).
     */
    fun onBackspaceRepeat(editor: EditorAccessor?, graphemeCount: Int): Int {
        cancelPendingCloudAndProofread()
        clearProofreadUndoIfAny()
        inspectedWord = null
        cursorWord = null
        undoAutocorrect = null
        phantomSpacePending = false
        val count = graphemeCount.coerceAtLeast(1)
        if (editor == null) return count

        if (composingWord.isNotEmpty()) {
            var remaining = count
            var totalUtf16ToDelete = 0
            var end = composingWord.length
            while (remaining > 0 && end > 0) {
                val len = InputController.computeDeleteLength(composingWord.subSequence(0, end))
                    .coerceAtLeast(1)
                totalUtf16ToDelete += len
                end = (end - len).coerceAtLeast(0)
                remaining--
            }
            composingWord.setLength(end)
            repeat(totalUtf16ToDelete.coerceAtMost(composingTaps.size)) {
                composingTaps.removeAt(composingTaps.lastIndex)
            }
            suppressedAutocorrectWord = null
            revertedAutocorrectActive = false
            if (composingWord.isEmpty()) {
                clearComposingBuffersOnly()
                editor.commitText("")
                recordInternalTailFromEditor(editor)
                currentEvaluation = SuggestionEvaluation.EMPTY
            } else {
                editor.setComposingText(composingWord.toString())
                recomputeComposingEvaluation(editor)
            }
            refreshProofreadAvailability(editor)
            return remaining
        }

        currentEvaluation = SuggestionEvaluation.EMPTY
        return count
    }

    fun onAfterNormalBackspace(editor: EditorAccessor?, isRepeat: Boolean = false) {
        if (isRepeat) {
            inspectedWord = null
            cursorWord = null
            currentEvaluation = SuggestionEvaluation.EMPTY
            recordInternalTailFromEditor(editor)
        } else {
            refreshIdleSuggestions(editor, scheduleCloud = false)
            recordInternalTailFromEditor(editor)
        }
        refreshProofreadAvailability(editor)
    }

    fun onEnterOrExternalInsertion(editor: EditorAccessor?, finalizeFirst: Boolean = true) {
        cancelPendingCloudAndProofread()
        clearProofreadUndoIfAny()
        if (finalizeFirst) {
            finalizeActiveComposingIfAny(editor)
        } else {
            clearComposingBuffersOnly()
        }
        inspectedWord = null
        cursorWord = null
        phantomSpacePending = false
        undoAutocorrect = null
        currentEvaluation = SuggestionEvaluation.EMPTY
        refreshProofreadAvailability(editor)
    }

    /**
     * Begins a spacebar cursor trackpad gesture: commits active composing text literally without
     * auto-correction and clears transient suggestion state while preserving `✨` proofread undo
     * (since cursor movement does not edit field text).
     */
    fun onCursorTrackpadStarted(editor: EditorAccessor?) {
        cancelContinuationsOnly()
        finalizeActiveComposingIfAny(editor)
        inspectedWord = null
        cursorWord = null
        phantomSpacePending = false
        undoAutocorrect = null
        expectedInternalCommitTail = null
        pendingPreComposingCommitEcho = false
        currentEvaluation = SuggestionEvaluation.EMPTY
    }

    fun onCursorTrackpadFinished(editor: EditorAccessor?) {
        refreshIdleSuggestions(editor, scheduleCloud = false)
        refreshProofreadAvailability(editor)
    }

    /**
     * Called from `InputMethodService.onUpdateSelection` to detect external cursor jumps by the user
     * or host app without disturbing active typing. Returns `true` if this selection callback is
     * strictly an echo of our own internal commit/composing edit.
     */
    fun onSelectionUpdated(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
        editor: EditorAccessor?,
    ): Boolean {
        if (composingWord.isNotEmpty()) {
            val hasComposingInEditor = candidatesStart >= 0 && candidatesEnd > candidatesStart
            val cursorAtComposingEnd = newSelStart == newSelEnd && newSelStart == candidatesEnd
            val lengthMatches = (candidatesEnd - candidatesStart) == composingWord.length
            if (hasComposingInEditor && cursorAtComposingEnd && lengthMatches) {
                pendingPreComposingCommitEcho = false
                return true
            }
            if (pendingPreComposingCommitEcho &&
                !hasComposingInEditor &&
                newSelStart == newSelEnd &&
                editor?.textBeforeCursor(composingWord.length)?.toString() == composingWord.toString()
            ) {
                pendingPreComposingCommitEcho = false
                return true
            }
            if (hasComposingInEditor &&
                cursorAtComposingEnd &&
                editor?.textBeforeCursor(composingWord.length)?.toString() == composingWord.toString()
            ) {
                pendingPreComposingCommitEcho = false
                return true
            }
            pendingPreComposingCommitEcho = false
            cancelContinuationsOnly()
            if (hasComposingInEditor) {
                editor?.finishComposingText()
            }
            clearComposingBuffersOnly()
            phantomSpacePending = false
            undoAutocorrect = null
            refreshIdleSuggestions(editor, scheduleCloud = false)
            refreshProofreadAvailability(editor)
            onUiStateChanged()
            return false
        }

        if (oldSelStart != newSelStart || oldSelEnd != newSelEnd) {
            val expectedTail = expectedInternalCommitTail
            if (expectedTail != null && newSelStart == newSelEnd) {
                expectedInternalCommitTail = null
                val matched = if (expectedTail.isEmpty()) {
                    newSelStart == 0
                } else {
                    editor?.textBeforeCursor(expectedTail.length)?.toString() == expectedTail
                }
                if (matched) {
                    return true
                }
            }
            expectedInternalCommitTail = null
            val snap = proofreadUndo
            if (snap != null) {
                val selMatchesBefore = snap.replacedSelectedText != null &&
                    editor != null &&
                    resolveMatchingBeforeCursorLength(editor, snap.replacedSelectedText) > 0
                if (!selMatchesBefore) {
                    val currentFull = editor?.fullFieldText()
                    if (snap.replacedFullText != null && currentFull != null) {
                        if (!matchesForUndo(currentFull, snap.replacedFullText)) {
                            proofreadUndo = null
                        }
                    } else if (snap.replacedSelectedText != null && currentFull != null) {
                        proofreadUndo = null
                    }
                }
            }
            cancelContinuationsOnly()
            phantomSpacePending = false
            undoAutocorrect = null
            if (newSelStart != newSelEnd) {
                inspectedWord = null
                cursorWord = null
                currentEvaluation = SuggestionEvaluation.EMPTY
            } else {
                refreshIdleSuggestions(editor, scheduleCloud = false)
            }
            refreshProofreadAvailability(editor)
            onUiStateChanged()
        }
        return false
    }

    /**
     * Handles a tap on the `✨` (or `↶` undo) button.
     * Returns `true` if handled as AI Proofread / Undo, or `false` if Settings should open.
     */
    fun onTopLeftAiOrSettingsTapped(editor: EditorAccessor?): Boolean {
        return when (aiProofreadUiState) {
            AiProofreadUiState.HIDDEN -> false
            AiProofreadUiState.LOADING -> {
                cancelProofreadOnly()
                refreshProofreadAvailability(editor)
                onUiStateChanged()
                true
            }
            AiProofreadUiState.UNDO_AVAILABLE -> {
                if (editor != null) {
                    performProofreadUndo(editor)
                } else {
                    proofreadUndo = null
                }
                refreshProofreadAvailability(editor)
                onUiStateChanged()
                true
            }
            AiProofreadUiState.READY -> executeAiTransform(editor, translateTarget = null)
        }
    }

    /**
     * Handles a long-press language selection from the `✨` translate picker (`Eesti`, `English`,
     * or `Русский`), targeting the active selection when present or the full field otherwise.
     */
    fun onAiTranslateRequested(editor: EditorAccessor?, target: AiTranslateTarget): Boolean {
        if (aiProofreadUiState != AiProofreadUiState.READY) return false
        return executeAiTransform(editor, translateTarget = target)
    }

    private fun executeAiTransform(
        editor: EditorAccessor?,
        translateTarget: AiTranslateTarget?,
    ): Boolean {
        val apiKey = apiKeyProvider().trim()
        val client = assistant
        if (editor == null || apiKey.isEmpty() || client == null) return false

        finalizeActiveComposingIfAny(editor)
        phantomSpacePending = false
        undoAutocorrect = null

        val selected = editor.selectedText()?.toString().orEmpty()
        val isSelectionMode = selected.isNotEmpty()
        val sourceText: String
        val beforeFullSnapshot: String?
        val selectionStartSnapshot: Int

        if (isSelectionMode) {
            if (selected.isBlank() ||
                selected.length > GeminiTextAssistant.MAX_PROOFREAD_CHARS ||
                countWords(selected) < 1
            ) {
                refreshProofreadAvailability(editor)
                onUiStateChanged()
                return true
            }
            sourceText = selected
            beforeFullSnapshot = editor.fullFieldText()
            selectionStartSnapshot = editor.selectionRange()
                ?.let { (s, e) ->
                    val minS = minOf(s, e)
                    val maxE = maxOf(s, e)
                    if (minS >= 0 && maxE - minS == selected.length) minS else -1
                }
                ?: -1
        } else {
            val fullText = editor.fullFieldText() ?: buildFallbackFieldText(editor)
            if (fullText.isBlank() ||
                fullText.length > GeminiTextAssistant.MAX_PROOFREAD_CHARS ||
                countWords(fullText) < 2
            ) {
                refreshProofreadAvailability(editor)
                onUiStateChanged()
                return true
            }
            sourceText = fullText
            beforeFullSnapshot = fullText
            selectionStartSnapshot = -1
        }

        isProofreadingInFlight = true
        inspectedWord = null
        cursorWord = null
        currentEvaluation = SuggestionEvaluation.EMPTY
        aiProofreadUiState = AiProofreadUiState.LOADING
        onUiStateChanged()

        val onSuccess: (String) -> Unit = { transformed ->
            isProofreadingInFlight = false
            if (transformed != sourceText) {
                if (isSelectionMode) {
                    val nowSelected = editor.selectedText()?.toString().orEmpty()
                    val nowFull = editor.fullFieldText()
                    val nowStart = editor.selectionRange()?.let { (s, e) -> minOf(s, e) }
                    val unchanged = nowSelected == sourceText &&
                        (selectionStartSnapshot < 0 || nowStart == null || nowStart == selectionStartSnapshot) &&
                        (beforeFullSnapshot == null || nowFull == null || nowFull == beforeFullSnapshot)
                    if (unchanged) {
                        val expectedAfterFull = if (
                            beforeFullSnapshot != null &&
                            selectionStartSnapshot >= 0 &&
                            selectionStartSnapshot + sourceText.length <= beforeFullSnapshot.length &&
                            beforeFullSnapshot.regionMatches(selectionStartSnapshot, sourceText, 0, sourceText.length)
                        ) {
                            beforeFullSnapshot.substring(0, selectionStartSnapshot) +
                                transformed +
                                beforeFullSnapshot.substring(selectionStartSnapshot + sourceText.length)
                        } else {
                            null
                        }
                        recordInternalCommitTail(transformed)
                        // Never snapshot fullFieldText() synchronously after commitText: async editors
                        // (e.g. Compose BasicTextField / WebView) still return the pre-commit text.
                        proofreadUndo = ProofreadUndoSnapshot(
                            originalFullText = beforeFullSnapshot,
                            replacedFullText = expectedAfterFull,
                            originalSelectedText = sourceText,
                            replacedSelectedText = transformed,
                            selectionStart = selectionStartSnapshot,
                        )
                        currentEvaluation = SuggestionEvaluation.EMPTY
                        aiProofreadUiState = AiProofreadUiState.UNDO_AVAILABLE
                        editor.beginBatchEdit()
                        editor.commitText(transformed)
                        editor.endBatchEdit()
                    } else {
                        refreshProofreadAvailability(editor)
                    }
                } else {
                    val currentNow = editor.fullFieldText() ?: buildFallbackFieldText(editor)
                    // Only apply if user did not keep editing the field while waiting
                    if (matchesForUndo(currentNow, sourceText)) {
                        recordInternalCommitTail(transformed)
                        proofreadUndo = ProofreadUndoSnapshot(
                            originalFullText = sourceText,
                            replacedFullText = transformed,
                        )
                        currentEvaluation = SuggestionEvaluation.EMPTY
                        aiProofreadUiState = AiProofreadUiState.UNDO_AVAILABLE
                        editor.replaceAllText(transformed)
                    } else {
                        refreshProofreadAvailability(editor)
                    }
                }
            } else {
                refreshProofreadAvailability(editor)
            }
            onUiStateChanged()
        }
        val onError: () -> Unit = {
            isProofreadingInFlight = false
            refreshProofreadAvailability(editor)
            onUiStateChanged()
        }

        if (translateTarget != null) {
            client.translateText(
                apiKey = apiKey,
                text = sourceText,
                target = translateTarget,
                onSuccess = onSuccess,
                onError = onError,
            )
        } else {
            client.proofreadText(
                apiKey = apiKey,
                fullText = sourceText,
                languageHint = currentLanguage,
                onSuccess = onSuccess,
                onError = onError,
            )
        }
        return true
    }

    private fun performProofreadUndo(editor: EditorAccessor): Boolean {
        val snap = proofreadUndo ?: return false
        proofreadUndo = null

        val origSel = snap.originalSelectedText
        val replSel = snap.replacedSelectedText
        if (origSel != null && replSel != null) {
            val matchedBeforeLen = resolveMatchingBeforeCursorLength(editor, replSel)
            if (matchedBeforeLen > 0) {
                recordInternalCommitTail(origSel)
                editor.beginBatchEdit()
                editor.deleteSurroundingText(matchedBeforeLen, 0)
                editor.commitText(origSel)
            } else {
                val origFull = snap.originalFullText ?: return false
                val currentFull = editor.fullFieldText()
                if (snap.replacedFullText != null && currentFull != null &&
                    !matchesForUndo(currentFull, snap.replacedFullText)
                ) {
                    return false
                }
                recordInternalCommitTail(origFull)
                editor.beginBatchEdit()
                editor.replaceAllText(origFull)
            }
            if (snap.selectionStart >= 0) {
                editor.setSelection(snap.selectionStart, snap.selectionStart + origSel.length)
            }
            editor.endBatchEdit()
            clearComposingBuffersOnly()
            if (snap.selectionStart < 0) {
                refreshIdleSuggestions(editor, scheduleCloud = false)
            } else {
                currentEvaluation = SuggestionEvaluation.EMPTY
            }
            return true
        }

        val origFull = snap.originalFullText ?: return false
        val currentNow = editor.fullFieldText() ?: buildFallbackFieldText(editor)
        if (snap.replacedFullText != null && !matchesForUndo(currentNow, snap.replacedFullText)) {
            return false
        }
        recordInternalCommitTail(origFull)
        editor.replaceAllText(origFull)
        clearComposingBuffersOnly()
        refreshIdleSuggestions(editor, scheduleCloud = false)
        return true
    }

    private fun resolveMatchingBeforeCursorLength(editor: EditorAccessor, expected: String): Int {
        if (expected.isEmpty()) return 0
        val exact = editor.textBeforeCursor(expected.length)?.toString()
        if (exact == expected) return expected.length
        val trimmed = expected.trimEnd(' ', '\t', '\n', '\r')
        if (trimmed.isNotEmpty() && trimmed.length < expected.length) {
            val shortBefore = editor.textBeforeCursor(trimmed.length)?.toString()
            if (shortBefore == trimmed) return trimmed.length
        }
        return 0
    }

    private fun matchesForUndo(actual: String, expected: String): Boolean =
        normalizeForUndo(actual) == normalizeForUndo(expected)

    private fun normalizeForUndo(text: String): String =
        text.replace("\r\n", "\n").replace('\r', '\n').trim()

    fun finalizeActiveComposingIfAny(editor: EditorAccessor?) {
        if (composingWord.isNotEmpty()) {
            editor?.finishComposingText()
            clearComposingBuffersOnly()
        }
    }

    private fun commitNonWordText(text: String, editor: EditorAccessor) {
        inspectedWord = null
        cursorWord = null
        val engine = getEngine()
        if (composingWord.isNotEmpty()) {
            val typed = composingWord.toString()
            val recentWords = extractRecentSentenceWordsBeforeComposing(editor)
            val autoCand = if (isAutoCommitPunctuation(text)) currentEvaluation.autoCommitCandidate else null
            val finalWord = if (autoCand != null &&
                !(suppressedAutocorrectWord != null && suppressedAutocorrectWord.equals(typed, ignoreCase = true))
            ) {
                autoCand.text
            } else {
                typed
            }
            val langCode = resolveWordLangCode(
                finalWord,
                autoCand?.langCode
                    ?: if (currentLanguage == Language.RU) BinaryLexicon.LANG_RU else BinaryLexicon.LANG_EN,
            )
            val combined = finalWord + text

            recordInternalCommitTail(combined)
            editor.beginBatchEdit()
            editor.commitText(combined)
            editor.endBatchEdit()

            if (isPersonalizedLearningAllowed && engine != null) {
                recordKnownBigramIfEligible(engine, recentWords.lastOrNull(), finalWord, langCode)
            }

            undoAutocorrect = if (finalWord != typed) {
                UndoAutocorrectState(
                    originalTyped = typed,
                    committedSpan = combined,
                )
            } else {
                null
            }
            clearComposingBuffersOnly()
            phantomSpacePending = false
            currentEvaluation = SuggestionEvaluation.EMPTY
            return
        }

        undoAutocorrect = null
        if (phantomSpacePending && isSpaceAbsorbingPunctuation(text)) {
            val prevOne = editor.textBeforeCursor(1)?.toString()
            if (prevOne == " ") {
                recordInternalCommitTail(text)
                editor.beginBatchEdit()
                editor.deleteSurroundingText(1, 0)
                editor.commitText(text)
                editor.endBatchEdit()
                phantomSpacePending = false
                refreshIdleSuggestions(editor, scheduleCloud = false)
                return
            }
        }

        phantomSpacePending = false
        recordInternalCommitTail(text)
        editor.commitText(text)
        refreshIdleSuggestions(editor, scheduleCloud = false)
    }

    private fun recomputeComposingEvaluation(editor: EditorAccessor) {
        val engine = getEngine()
        if (engine == null || composingWord.isEmpty() || !isFieldEligibleForPredictions) {
            currentEvaluation = SuggestionEvaluation.EMPTY
            return
        }
        val recentWords = extractRecentSentenceWordsBeforeComposing(editor)
        currentEvaluation = engine.evaluateComposing(
            language = currentLanguage,
            typedWord = composingWord.toString(),
            taps = composingTaps,
            recentWords = recentWords,
            autoCorrectEnabled = autoCorrectEnabled,
            restoreRussianYoEnabled = restoreRussianYoEnabled,
            suppressedAutocorrectWord = suppressedAutocorrectWord,
            learningAllowed = isPersonalizedLearningAllowed,
            afterAutocorrectUndo = revertedAutocorrectActive,
        )
    }

    private fun refreshIdleSuggestions(editor: EditorAccessor?, scheduleCloud: Boolean) {
        if (!isFieldEligibleForPredictions || editor == null || composingWord.isNotEmpty()) {
            inspectedWord = null
            cursorWord = null
            if (!isFieldEligibleForPredictions) {
                currentEvaluation = SuggestionEvaluation.EMPTY
            }
            return
        }
        if (!editor.selectedText().isNullOrEmpty()) {
            inspectedWord = null
            cursorWord = null
            currentEvaluation = SuggestionEvaluation.EMPTY
            return
        }
        val rawBefore = editor.textBeforeCursor(LOOKBACK_CONTEXT_CHARS)?.toString().orEmpty()
        val rawAfter = editor.textAfterCursor(AFTER_CURSOR_WORD_CHARS)?.toString().orEmpty()
        val beforeHasLetter = rawBefore.isNotEmpty() && rawBefore[rawBefore.length - 1].isLetter()
        val afterHasLetter = rawAfter.isNotEmpty() && rawAfter[0].isLetter()
        if (beforeHasLetter || afterHasLetter) {
            val found = extractWordUnderCursor(rawBefore, rawAfter, currentLanguage)
            cursorWord = found
            val engine = getEngine()
            if (found != null && engine != null) {
                val recentWords = extractSentenceWords(
                    rawBefore.substring(0, rawBefore.length - found.leftLength),
                )
                val eval = engine.evaluateComposing(
                    language = currentLanguage,
                    typedWord = found.word,
                    taps = buildNeutralTaps(found.word, engine),
                    recentWords = recentWords,
                    autoCorrectEnabled = false,
                    restoreRussianYoEnabled = restoreRussianYoEnabled,
                    suppressedAutocorrectWord = found.word,
                    learningAllowed = isPersonalizedLearningAllowed,
                    isWordUnderCursor = true,
                )
                inspectedWord = if (eval.isEmpty) null else found
                currentEvaluation = eval
            } else {
                inspectedWord = null
                currentEvaluation = SuggestionEvaluation.EMPTY
            }
            return
        }

        inspectedWord = null
        cursorWord = null
        if (rawBefore.isEmpty() || !rawBefore.last().isWhitespace() || rawBefore.endsWith("\n")) {
            currentEvaluation = SuggestionEvaluation.EMPTY
            return
        }
        val recentWords = extractSentenceWords(rawBefore)
        if (recentWords.isEmpty()) {
            currentEvaluation = SuggestionEvaluation.EMPTY
            return
        }
        val effectiveCaps = AutoCapitalizer.effectiveCapsMode(currentInputType)
        val capNext = autoCapitalizationEnabled &&
            effectiveCaps != 0 &&
            AutoCapitalizer.shouldCapitalize(rawBefore, effectiveCaps)
        currentEvaluation = getEngine()?.predictNextWord(currentLanguage, recentWords, capNext)
            ?: SuggestionEvaluation.EMPTY
        if (scheduleCloud) {
            scheduleCloudContinuationsIfEligible(editor)
        }
    }

    private fun scheduleCloudContinuationsIfEligible(
        editor: EditorAccessor?,
        knownBefore: String? = null,
    ) {
        cancelContinuationsOnly()
        if (editor == null ||
            assistant == null ||
            !cloudSuggestionsEnabled ||
            !isFieldEligibleForPredictions ||
            !isPersonalizedLearningAllowed ||
            composingWord.isNotEmpty()
        ) {
            return
        }
        val apiKey = apiKeyProvider().trim()
        if (apiKey.isEmpty()) return

        val before = knownBefore ?: editor.textBeforeCursor(GeminiTextAssistant.MAX_CONTINUATION_CONTEXT_CHARS)
            ?.toString()
            .orEmpty()
        if (before.isBlank() || !before.last().isWhitespace() || extractSentenceWords(before).isEmpty()) {
            return
        }
        pendingCloudContext = if (before.length > GeminiTextAssistant.MAX_CONTINUATION_CONTEXT_CHARS) {
            before.takeLast(GeminiTextAssistant.MAX_CONTINUATION_CONTEXT_CHARS)
        } else {
            before
        }
        scheduleDelayed(GeminiTextAssistant.CLOUD_PAUSE_DELAY_MS, cloudContinuationRunnable)
    }

    private fun triggerCloudContinuationsNow() {
        val client = assistant ?: return
        if (!cloudSuggestionsEnabled ||
            !isFieldEligibleForPredictions ||
            !isPersonalizedLearningAllowed ||
            composingWord.isNotEmpty()
        ) {
            return
        }
        val apiKey = apiKeyProvider().trim()
        val ctx = pendingCloudContext
        if (apiKey.isEmpty() || ctx.isBlank()) return

        val langSnapshot = currentLanguage
        val effectiveCaps = AutoCapitalizer.effectiveCapsMode(currentInputType)
        val capNext = autoCapitalizationEnabled &&
            effectiveCaps != 0 &&
            AutoCapitalizer.shouldCapitalize(ctx, effectiveCaps)

        client.requestContinuations(
            apiKey = apiKey,
            contextBeforeCursor = ctx,
            language = langSnapshot,
            onResult = { phrases ->
                if (composingWord.isEmpty() &&
                    inspectedWord == null &&
                    isFieldEligibleForPredictions &&
                    currentLanguage == langSnapshot
                ) {
                    val engine = getEngine()
                    if (engine != null) {
                        currentEvaluation = engine.mergeCloudSuggestions(
                            cloudPhrases = phrases,
                            localEval = currentEvaluation,
                            capitalizeNext = capNext,
                        )
                        onUiStateChanged()
                    }
                }
            },
        )
    }

    fun refreshProofreadAvailability(
        editor: EditorAccessor?,
        knownBefore: String? = null,
        knownHasWordAfter: Boolean? = null,
    ) {
        if (isProofreadingInFlight) {
            aiProofreadUiState = AiProofreadUiState.LOADING
            return
        }
        if (proofreadUndo != null) {
            aiProofreadUiState = AiProofreadUiState.UNDO_AVAILABLE
            return
        }
        if (!aiProofreadEnabled ||
            !isFieldTypeEligible ||
            !isPersonalizedLearningAllowed ||
            editor == null ||
            apiKeyProvider().isBlank()
        ) {
            aiProofreadUiState = AiProofreadUiState.HIDDEN
            return
        }

        // Fast zero-IPC path while actively composing a word whose prefix was already snapshotted
        if (knownBefore == null && hasCachedComposingPrefix && composingWord.isNotEmpty()) {
            val words = cachedPrefixWordCountBeforeComposing + 1 + (if (cachedHasWordAfterCursor) 1 else 0)
            aiProofreadUiState = if (words >= 2) AiProofreadUiState.READY else AiProofreadUiState.HIDDEN
            return
        }

        if (composingWord.isEmpty()) {
            val selected = editor.selectedText()?.toString().orEmpty()
            if (selected.isNotEmpty()) {
                aiProofreadUiState = if (
                    selected.length <= GeminiTextAssistant.MAX_PROOFREAD_CHARS &&
                    countWords(selected) >= 1
                ) {
                    AiProofreadUiState.READY
                } else {
                    AiProofreadUiState.HIDDEN
                }
                return
            }
        }

        val before = knownBefore ?: editor.textBeforeCursor(LOOKBACK_CONTEXT_CHARS)?.toString().orEmpty()
        var words = countWords(before)
        if (words < 2) {
            if (knownHasWordAfter != null) {
                if (knownHasWordAfter) words += 1
            } else {
                val after = editor.textAfterCursor(64)?.toString().orEmpty()
                words = countWords("$before $after")
            }
        }
        aiProofreadUiState = if (words >= 2) {
            AiProofreadUiState.READY
        } else {
            AiProofreadUiState.HIDDEN
        }
    }

    private fun extractRecentSentenceWordsBeforeComposing(editor: EditorAccessor): List<String> {
        if (hasCachedComposingPrefix) {
            return cachedSentenceWordsBeforeComposing
        }
        val rawBefore = editor.textBeforeCursor(LOOKBACK_CONTEXT_CHARS)?.toString().orEmpty()
        val comp = composingWord.toString()
        val stripped = if (comp.isNotEmpty() && rawBefore.endsWith(comp)) {
            rawBefore.substring(0, rawBefore.length - comp.length)
        } else {
            rawBefore
        }
        if (comp.isNotEmpty()) {
            cacheComposingPrefix(stripped, afterPreview2 = null, editor = editor)
            return cachedSentenceWordsBeforeComposing
        }
        return extractSentenceWords(stripped)
    }

    private fun cacheComposingPrefix(
        prefixBeforeComposing: String,
        afterPreview2: String?,
        editor: EditorAccessor,
    ) {
        hasCachedComposingPrefix = true
        cachedBeforeComposingRaw = prefixBeforeComposing
        cachedSentenceWordsBeforeComposing = extractSentenceWords(prefixBeforeComposing)
        cachedPrefixWordCountBeforeComposing = countWords(prefixBeforeComposing)
        cachedHasWordAfterCursor = if (cachedPrefixWordCountBeforeComposing >= 1) {
            false
        } else if (afterPreview2 != null && afterPreview2.isEmpty()) {
            false
        } else {
            val after = editor.textAfterCursor(64)?.toString().orEmpty()
            countWords(after) > 0
        }
    }

    private fun invalidateComposingPrefixCache() {
        hasCachedComposingPrefix = false
        cachedBeforeComposingRaw = ""
        cachedSentenceWordsBeforeComposing = emptyList()
        cachedPrefixWordCountBeforeComposing = 0
        cachedHasWordAfterCursor = false
    }

    private fun buildFallbackFieldText(editor: EditorAccessor): String {
        val before = editor.textBeforeCursor(GeminiTextAssistant.MAX_PROOFREAD_CHARS)?.toString().orEmpty()
        val after = editor.textAfterCursor(GeminiTextAssistant.MAX_PROOFREAD_CHARS)?.toString().orEmpty()
        return before + after
    }

    private fun clearProofreadUndoIfAny() {
        proofreadUndo = null
    }

    private fun appendTextToComposing(
        text: String,
        engine: PredictionEngine?,
        touchXPx: Float,
        touchYPx: Float,
        viewWidthPx: Float,
        density: Float,
        viewHeightPx: Float = 0f,
        topBarHeightPx: Float = 0f,
    ) {
        val spatial = engine?.spatialModelFor(currentLanguage)
        for (i in text.indices) {
            val piece = text.substring(i, i + 1)
            val tap = spatial?.createTap(
                typedText = piece,
                touchXPx = if (text.length == 1) touchXPx else -1f,
                touchYPx = if (text.length == 1) touchYPx else -1f,
                viewWidthPx = viewWidthPx,
                density = density,
                viewHeightPx = viewHeightPx,
                topBarHeightPx = topBarHeightPx,
            ) ?: SpatialTouchModel.TapSample(piece[0], -1f, -1f)
            composingWord.append(piece)
            composingTaps.add(tap)
        }
    }

    private fun populateComposingFromExistingWord(word: String) {
        composingWord.setLength(0)
        composingTaps.clear()
        composingWord.append(word)
        composingTaps.addAll(buildNeutralTaps(word, getEngine()))
    }

    private fun buildNeutralTaps(
        word: String,
        engine: PredictionEngine?,
    ): List<SpatialTouchModel.TapSample> {
        val spatial = engine?.spatialModelFor(currentLanguage)
        val taps = ArrayList<SpatialTouchModel.TapSample>(word.length)
        for (ch in word) {
            taps.add(
                spatial?.createTap(ch.toString())
                    ?: SpatialTouchModel.TapSample(ch, -1f, -1f),
            )
        }
        return taps
    }

    private fun recordKnownBigramIfEligible(
        engine: PredictionEngine,
        prevWord: String?,
        nextWord: String,
        langCode: Int,
    ) {
        if (prevWord.isNullOrEmpty()) return
        if (engine.isKnownOrPersonalWord(currentLanguage, prevWord) &&
            engine.isKnownOrPersonalWord(currentLanguage, nextWord)
        ) {
            engine.personalDictionary.recordBigram(prevWord, nextWord, langCode)
        }
    }

    private fun clearComposingBuffersOnly() {
        composingWord.setLength(0)
        composingTaps.clear()
        invalidateComposingPrefixCache()
        suppressedAutocorrectWord = null
        revertedAutocorrectActive = false
        inspectedWord = null
        cursorWord = null
    }

    private fun recordInternalCommitTail(tail: String) {
        expectedInternalCommitTail = if (tail.length <= 32) tail else tail.takeLast(32)
    }

    private fun recordInternalTailFromEditor(editor: EditorAccessor?) {
        val tail = editor?.textBeforeCursor(32)?.toString() ?: return
        expectedInternalCommitTail = tail
    }

    private fun clearTransientState() {
        clearComposingBuffersOnly()
        phantomSpacePending = false
        undoAutocorrect = null
        proofreadUndo = null
        isProofreadingInFlight = false
        expectedInternalCommitTail = null
        pendingPreComposingCommitEcho = false
        pendingCloudContext = ""
        currentEvaluation = SuggestionEvaluation.EMPTY
    }

    private fun cancelContinuationsOnly() {
        cancelScheduled(cloudContinuationRunnable)
        pendingCloudContext = ""
        assistant?.cancelContinuations()
    }

    private fun cancelProofreadOnly() {
        isProofreadingInFlight = false
        assistant?.cancelProofread()
    }

    private fun cancelPendingCloudAndProofread() {
        cancelContinuationsOnly()
        cancelProofreadOnly()
    }

    companion object {
        private const val LOOKBACK_CONTEXT_CHARS = 180
        private const val AFTER_CURSOR_WORD_CHARS = 64
        private const val MAX_RECOMPOSE_WORD_LENGTH = 48
        private val WHITESPACE_REGEX = Regex("\\s+")

        internal fun extractWordUnderCursor(
            before: String,
            after: String,
            language: Language,
        ): WordUnderCursor? {
            val beforeHasLetter = before.isNotEmpty() && before[before.length - 1].isLetter()
            val afterHasLetter = after.isNotEmpty() && after[0].isLetter()
            if (!beforeHasLetter && !afterHasLetter) return null

            val cursor = before.length
            val totalLen = cursor + after.length
            fun charAt(i: Int): Char = if (i < cursor) before[i] else after[i - cursor]
            fun isConnector(ch: Char): Boolean = ch == '\'' || ch == '’' || ch == '-'

            var start = cursor
            while (start > 0) {
                val ch = charAt(start - 1)
                val accept = if (ch.isLetter()) {
                    true
                } else if (isConnector(ch)) {
                    start - 1 > 0 && charAt(start - 2).isLetter() &&
                        start < totalLen && charAt(start).isLetter()
                } else {
                    false
                }
                if (!accept) break
                start--
                if (cursor - start > MAX_RECOMPOSE_WORD_LENGTH) return null
            }

            var end = cursor
            while (end < totalLen) {
                val ch = charAt(end)
                val accept = if (ch.isLetter()) {
                    true
                } else if (isConnector(ch)) {
                    end > 0 && charAt(end - 1).isLetter() &&
                        end + 1 < totalLen && charAt(end + 1).isLetter()
                } else {
                    false
                }
                if (!accept) break
                end++
                if (end - start > MAX_RECOMPOSE_WORD_LENGTH) return null
            }

            if (start > 0) {
                val outerLeft = charAt(start - 1)
                if (outerLeft.isLetterOrDigit() || outerLeft == '_') return null
            }
            if (end < totalLen) {
                val outerRight = charAt(end)
                if (outerRight.isLetterOrDigit() || outerRight == '_') return null
            }

            val wordLen = end - start
            if (wordLen !in 1..MAX_RECOMPOSE_WORD_LENGTH) return null
            val leftLen = cursor - start
            val rightLen = end - cursor
            val word = buildString(wordLen) {
                if (leftLen > 0) append(before, start, cursor)
                if (rightLen > 0) append(after, 0, rightLen)
            }
            if (!matchesLanguageScript(word, language)) return null
            return WordUnderCursor(word = word, leftLength = leftLen, rightLength = rightLen)
        }

        internal fun startsWithWordChar(after: String): Boolean {
            if (after.isEmpty()) return false
            val first = after[0]
            if (first.isLetterOrDigit() || first == '_') return true
            return (first == '\'' || first == '’' || first == '-') &&
                after.length >= 2 &&
                after[1].isLetter()
        }

        internal fun extractTrailingWord(
            text: String,
            language: Language,
            allowTrailingConnector: Boolean,
        ): String {
            if (text.isEmpty()) return ""
            val last = text[text.length - 1]
            val validEnd = last.isLetter() || (
                allowTrailingConnector &&
                    (last == '\'' || last == '’' || last == '-') &&
                    text.length >= 2 &&
                    text[text.length - 2].isLetter()
                )
            if (!validEnd) return ""

            var startIdx = text.length - 1
            while (startIdx > 0) {
                val ch = text[startIdx - 1]
                val isConnector = ch == '\'' || ch == '’' || ch == '-'
                val accept = if (ch.isLetter()) {
                    true
                } else if (isConnector) {
                    val hasPrevLetter = startIdx - 1 > 0 && text[startIdx - 2].isLetter()
                    val hasNextLetter = startIdx < text.length && text[startIdx].isLetter()
                    hasPrevLetter && hasNextLetter
                } else {
                    false
                }
                if (!accept) break
                startIdx--
                if (text.length - startIdx > MAX_RECOMPOSE_WORD_LENGTH) return ""
            }
            if (startIdx > 0 && (text[startIdx - 1].isDigit() || text[startIdx - 1] == '_')) {
                return ""
            }
            val candidate = text.substring(startIdx)
            if (!matchesLanguageScript(candidate, language)) return ""
            return candidate
        }

        private fun matchesLanguageScript(word: String, language: Language): Boolean {
            var hasLetter = false
            for (ch in word) {
                if (!ch.isLetter()) continue
                hasLetter = true
                when (language) {
                    Language.RU -> if (ch !in '\u0400'..'\u04FF') return false
                    Language.EN -> if (Character.UnicodeScript.of(ch.code) != Character.UnicodeScript.LATIN) return false
                }
            }
            return hasLetter
        }

        private fun resolveWordLangCode(word: String, fallbackLangCode: Int): Int {
            for (ch in word) {
                if (ch in '\u0400'..'\u04FF') return BinaryLexicon.LANG_RU
                if (ch.lowercaseChar() in "äöõüšž") return BinaryLexicon.LANG_ET
            }
            return fallbackLangCode
        }

        private fun hasExactPersonalDisplay(
            dict: PersonalDictionary,
            word: String,
            language: Language,
        ): Boolean = if (language == Language.RU) {
            dict.findWord(word, BinaryLexicon.LANG_RU)?.display == word
        } else {
            dict.findWord(word, BinaryLexicon.LANG_EN)?.display == word ||
                dict.findWord(word, BinaryLexicon.LANG_ET)?.display == word
        }

        // Android InputType & EditorInfo flags mirrored as pure constants for JVM unit tests
        const val TYPE_TEXT_FLAG_NO_SUGGESTIONS: Int = 0x00080000
        const val IME_FLAG_NO_PERSONALIZED_LEARNING: Int = 0x01000000

        fun isInputTypeEligibleForPredictions(inputType: Int): Boolean {
            if ((inputType and KeyboardState.TYPE_MASK_CLASS) != KeyboardState.TYPE_CLASS_TEXT) {
                return false
            }
            if ((inputType and TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0) {
                return false
            }
            return !AutoCapitalizer.isSuppressedVariation(inputType and KeyboardState.TYPE_MASK_VARIATION)
        }

        internal fun isWordPiece(text: String, hasExistingComposing: Boolean): Boolean {
            if (text.isEmpty()) return false
            return text.all { ch ->
                ch.isLetter() || (hasExistingComposing && (ch == '\'' || ch == '’' || ch == '-'))
            }
        }

        private fun isMidWordConnector(text: String): Boolean =
            text == "'" || text == "’" || text == "-"

        private fun isAutoCommitPunctuation(text: String): Boolean = when (text) {
            ".", ",", "!", "?", ":", ";", "…", ")", "]", "}", "»", "”", "\"" -> true
            else -> false
        }

        private fun isSpaceAbsorbingPunctuation(text: String): Boolean = when (text) {
            ".", ",", "!", "?", ":", ";", "…", ")", "]", "}", "»", "”" -> true
            else -> false
        }

        /**
         * Extracts up to 12 words in the active sentence/clause (resetting at `.`, `!`, `?`, `…`, `\n`).
         */
        internal fun extractSentenceWords(prefix: String): List<String> {
            if (prefix.isEmpty()) return emptyList()
            var startIdx = 0
            for (i in prefix.length - 1 downTo 0) {
                val ch = prefix[i]
                if (ch == '.' || ch == '!' || ch == '?' || ch == '…' || ch == '\n' || ch == '\r') {
                    startIdx = i + 1
                    break
                }
            }
            val slice = prefix.substring(startIdx)
            return splitIntoWords(slice).takeLast(12)
        }

        internal fun splitIntoWords(text: String): List<String> {
            val out = ArrayList<String>(12)
            val sb = StringBuilder()
            for (ch in text) {
                if (ch.isLetter() || (sb.isNotEmpty() && (ch == '\'' || ch == '’' || ch == '-'))) {
                    sb.append(ch)
                } else {
                    if (sb.isNotEmpty()) {
                        out.add(sb.toString().trimEnd('\'', '’', '-'))
                        sb.setLength(0)
                    }
                }
            }
            if (sb.isNotEmpty()) {
                out.add(sb.toString().trimEnd('\'', '’', '-'))
            }
            return out
        }

        internal fun countWords(text: String): Int {
            var count = 0
            var inWord = false
            for (ch in text) {
                if (ch.isLetterOrDigit()) {
                    if (!inWord) {
                        count++
                        inWord = true
                    }
                } else if (ch != '\'' && ch != '’' && ch != '-') {
                    inWord = false
                }
            }
            return count
        }
    }
}
