package dev.vibecoder.lexiskeyboard

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class SuggestionCandidate(
    val text: String,
    val score: Float,
    /** When true, rendered in the accented Sapphire center pill and auto-committed on Space. */
    val isAutoCorrect: Boolean = false,
    /** When true, this is the Yandex-style `«typed»` escape chip that keeps & learns literal input. */
    val isLiteralKeep: Boolean = false,
    /** Raw unquoted literal text when [isLiteralKeep] is true. */
    val rawCommitText: String = text,
    val langCode: Int = BinaryLexicon.LANG_EN,
)

data class SuggestionEvaluation(
    /** Up to 3 visible slots ordered `[Left, Center, Right]` (or `[Center]` when 1, `[Left, Center]` when 2). */
    val slots: List<SuggestionCandidate>,
    /** Index in [slots] that sits in the primary center position (`0` when 1 slot, `1` when 2–3 slots). */
    val centerIndex: Int,
    /** Candidate automatically committed if the user presses Space / sentence punctuation, or null. */
    val autoCommitCandidate: SuggestionCandidate?,
) {
    val isEmpty: Boolean get() = slots.isEmpty()

    companion object {
        val EMPTY = SuggestionEvaluation(emptyList(), -1, null)
    }
}

/**
 * Hybrid offline prediction & spatial autocorrection engine combining:
 * 1. Exact & folded prefix Trie completions (`EN`, `ET`, `RU`)
 * 2. Full-word spatial Damerau-Levenshtein fuzzy search without first-letter lock-in
 * 3. Mid/tail character 3-gram candidate rescue for early-character compound typos
 * 4. Dynamic `EN + ET` sentence language detection for lazy ASCII Estonian diacritic restoration
 * 5. On-device quantized `INT8` GRU Mini-LM contextual scoring + word bigrams/trigrams + personal memory
 */
class PredictionEngine(
    val enLexicon: BinaryLexicon?,
    val etLexicon: BinaryLexicon?,
    val ruLexicon: BinaryLexicon?,
    val enMiniLm: QuantizedMiniLm? = null,
    val etMiniLm: QuantizedMiniLm? = null,
    val ruMiniLm: QuantizedMiniLm? = null,
    val personalDictionary: PersonalDictionary = PersonalDictionary(),
) {
    private val enSpatial = SpatialTouchModel(Language.EN)
    private val ruSpatial = SpatialTouchModel(Language.RU)

    private val enLmState = enMiniLm?.newSessionState()
    private val etLmState = etMiniLm?.newSessionState()
    private val ruLmState = ruMiniLm?.newSessionState()

    // Reusable depth-indexed DP buffers for zero-allocation fuzzy Trie traversal
    private val walkRows = Array(MAX_FUZZY_DEPTH + 1) { FloatArray(MAX_FUZZY_WORD_LEN + 1) }
    private val walkOps = Array(MAX_FUZZY_DEPTH + 1) { IntArray(MAX_FUZZY_WORD_LEN + 1) }
    private val walkCompBuf = IntArray(10)

    // Memoize Estonian sentence-context score across letters 1..N of the same composing word
    private var lastEtCtxWords: List<String>? = null
    private var lastEtCtxScore: Float = 0f

    enum class CasingStyle {
        LOWER,
        INITIAL_CAP,
        ALL_CAPS,
    }

    private data class ScoredWord(
        val display: String,
        val score: Float,
        val editCost: Float,
        val editOps: Int,
        val isPrefixCompletion: Boolean,
        val isExactFoldMatch: Boolean,
        val isUnambiguousFold: Boolean,
        val langCode: Int,
        val isPersonal: Boolean = false,
    )

    private class Stage1Candidate(
        val wid: Int,
        val display: String,
        var quickScore: Float,
        val unigram: Float,
        val bigramOrTrigramFloor: Float,
        var editCost: Float,
        var editOps: Int,
        var tailPenalty: Float,
        var zeroEditBonus: Float,
        var surfaceBonus: Float,
        var isPrefixCompletion: Boolean,
        var isExactFoldMatch: Boolean,
    )

    fun spatialModelFor(language: Language): SpatialTouchModel =
        if (language == Language.RU) ruSpatial else enSpatial

    /**
     * Synchronizes language model & N-gram context from the recent words before the cursor.
     */
    fun syncContext(
        language: Language,
        recentWords: List<String>,
        computeNextWordTop: Boolean,
        includeEstonianLm: Boolean = true,
    ) {
        val tail = if (recentWords.size <= 12) recentWords else recentWords.subList(recentWords.size - 12, recentWords.size)
        if (language == Language.RU) {
            val lex = ruLexicon
            val lm = ruMiniLm
            val st = ruLmState
            if (lex != null && lm != null && st != null) {
                lm.setContextSurfaceWords(st, tail, lex, computeTopPredictions = computeNextWordTop)
            }
        } else {
            val enLex = enLexicon
            val enLm = enMiniLm
            val enSt = enLmState
            if (enLex != null && enLm != null && enSt != null) {
                enLm.setContextSurfaceWords(enSt, tail, enLex, computeTopPredictions = computeNextWordTop)
            }
            if (includeEstonianLm) {
                val etLex = etLexicon
                val etLm = etMiniLm
                val etSt = etLmState
                if (etLex != null && etLm != null && etSt != null) {
                    etLm.setContextSurfaceWords(etSt, tail, etLex, computeTopPredictions = computeNextWordTop)
                }
            }
        }
    }

    /**
     * Checks whether [word] is already known across Tier-1 lexicon, Tier-2 Morphological DAWG,
     * or productive compound morphology for [language].
     */
    fun isKnownDictionaryWord(language: Language, word: String): Boolean {
        if (word.length < 2) return false
        return if (language == Language.RU) {
            val lex = ruLexicon ?: return false
            lex.hasExactSurfaceWord(word) || isValidProductiveRussianCompound(word)
        } else {
            val enKnown = enLexicon?.hasExactSurfaceWord(word) == true
            val etKnown = etLexicon?.hasExactSurfaceWord(word) == true || isValidProductiveEstonianCompound(word)
            enKnown || etKnown
        }
    }

    /**
     * Checks whether [word] is a single valid word known in either the built-in lexicon/morphology
     * or [personalDictionary] for [language]. Single-letter checks intentionally exclude `etLexicon`
     * because Estonian corpus data contains single-letter abbreviations.
     */
    fun isKnownOrPersonalWord(language: Language, word: String): Boolean {
        if (word.isEmpty() || word.any { it.isWhitespace() || it.isDigit() }) return false
        if (word.length == 1) {
            return if (language == Language.RU) {
                (ruLexicon?.findExactSurfaceWordId(word) ?: -1) >= 0
            } else {
                (enLexicon?.findExactSurfaceWordId(word) ?: -1) >= 0
            }
        }
        if (isKnownDictionaryWord(language, word)) return true
        return if (language == Language.RU) {
            personalDictionary.isWhitelisted(word, BinaryLexicon.LANG_RU)
        } else {
            personalDictionary.isWhitelisted(word, BinaryLexicon.LANG_EN) ||
                personalDictionary.isWhitelisted(word, BinaryLexicon.LANG_ET)
        }
    }

    /**
     * Evaluates next-word predictions right after Space (when `composing` is empty and at least 1
     * word has been typed in the current sentence/clause). Never sets `isAutoCorrect = true`.
     */
    fun predictNextWord(
        language: Language,
        recentWords: List<String>,
        capitalizeNext: Boolean,
    ): SuggestionEvaluation {
        if (recentWords.isEmpty()) return SuggestionEvaluation.EMPTY
        val etPrior = if (language == Language.EN) detectEstonianContextScore(recentWords) else 0f
        syncContext(
            language = language,
            recentWords = recentWords,
            computeNextWordTop = true,
            includeEstonianLm = etPrior >= 0.65f,
        )

        val candidates = LinkedHashMap<String, Pair<Float, Int>>()

        fun addCand(word: String, score: Float, langCode: Int) {
            if (word.isEmpty()) return
            val formatted = if (capitalizeNext) capitalizeFirst(word) else word
            val prev = candidates[formatted]
            if (prev == null || score > prev.first) {
                val existingKey = candidates.keys.firstOrNull { it.equals(formatted, ignoreCase = true) }
                if (existingKey != null) {
                    if (score > (candidates[existingKey]?.first ?: -1e9f)) {
                        candidates.remove(existingKey)
                        candidates[formatted] = score to langCode
                    }
                } else {
                    candidates[formatted] = score to langCode
                }
            }
        }

        val lastWord = recentWords.lastOrNull()
        if (language == Language.RU) {
            if (lastWord != null) {
                for ((nextW, cnt) in personalDictionary.nextWordsAfter(lastWord, BinaryLexicon.LANG_RU, maxResults = 3)) {
                    addCand(nextW, 1.5f + min(3.0f, cnt * 0.4f), BinaryLexicon.LANG_RU)
                }
            }
            collectNextWordsForLang(
                lex = ruLexicon,
                lmState = ruLmState,
                recentWords = recentWords,
                priorBias = 0f,
                sink = { w, s -> addCand(w, s, BinaryLexicon.LANG_RU) },
            )
        } else {
            // Query personal bigrams across both EN and ET buckets so bilingual pairs like
            // "in Ülemiste" (ET target in EN context) and "tere hommikust" (ASCII ET) always surface.
            if (lastWord != null) {
                for ((nextW, cnt) in personalDictionary.nextWordsAfter(lastWord, BinaryLexicon.LANG_EN, maxResults = 3)) {
                    addCand(nextW, 1.5f + min(3.0f, cnt * 0.4f), BinaryLexicon.LANG_EN)
                }
                for ((nextW, cnt) in personalDictionary.nextWordsAfter(lastWord, BinaryLexicon.LANG_ET, maxResults = 3)) {
                    addCand(nextW, 1.5f + min(3.0f, cnt * 0.4f), BinaryLexicon.LANG_ET)
                }
            }
            if (etPrior >= 0.65f) {
                collectNextWordsForLang(
                    lex = etLexicon,
                    lmState = etLmState,
                    recentWords = recentWords,
                    priorBias = 1.6f,
                    sink = { w, s -> addCand(w, s, BinaryLexicon.LANG_ET) },
                )
                collectNextWordsForLang(
                    lex = enLexicon,
                    lmState = enLmState,
                    recentWords = recentWords,
                    priorBias = -1.5f,
                    sink = { w, s -> addCand(w, s, BinaryLexicon.LANG_EN) },
                )
            } else {
                collectNextWordsForLang(
                    lex = enLexicon,
                    lmState = enLmState,
                    recentWords = recentWords,
                    priorBias = 0f,
                    sink = { w, s -> addCand(w, s, BinaryLexicon.LANG_EN) },
                )
            }
        }

        val top3 = candidates.entries
            .sortedByDescending { it.value.first }
            .take(3)
            .map {
                SuggestionCandidate(
                    text = it.key,
                    score = it.value.first,
                    langCode = it.value.second,
                )
            }

        return arrangeYandexSlots(top3)
    }

    /**
     * Evaluates active in-word typing (`taps` / `typedWord`) and produces Yandex-style 1–3 slots:
     * - Zero raw-prefix echo during normal typing of prefixes of known words (`willAutoCorrect == false`)
     * - Center Sapphire pill + left `«typed»` escape chip when `willAutoCorrect == true`
     * - `«typed»` quick-add chip for eligible OOV words or words under the cursor when [learningAllowed] is true
     */
    fun evaluateComposing(
        language: Language,
        typedWord: String,
        taps: List<SpatialTouchModel.TapSample>,
        recentWords: List<String>,
        autoCorrectEnabled: Boolean,
        restoreRussianYoEnabled: Boolean,
        suppressedAutocorrectWord: String? = null,
        learningAllowed: Boolean = true,
        isWordUnderCursor: Boolean = false,
        afterAutocorrectUndo: Boolean = false,
    ): SuggestionEvaluation {
        if (typedWord.isEmpty()) return SuggestionEvaluation.EMPTY

        val hasDigits = typedWord.any { it.isDigit() }
        if (hasDigits) return SuggestionEvaluation.EMPTY

        val casing = detectCasingStyle(typedWord)
        val isMixedCamelCase = typedWord.length >= 3 &&
            casing == CasingStyle.LOWER &&
            typedWord.drop(1).any { it.isUpperCase() }

        val etContext = if (language == Language.EN) detectEstonianContextScore(recentWords) else 0f
        if (recentWords.isNotEmpty()) {
            syncContext(
                language = language,
                recentWords = recentWords,
                computeNextWordTop = false,
                includeEstonianLm = true,
            )
        }

        val rawCandidates = ArrayList<ScoredWord>(32)

        if (language == Language.RU) {
            val lex = ruLexicon
            if (lex != null) {
                scoreLanguageCandidates(
                    lex = lex,
                    lm = ruMiniLm,
                    lmState = ruLmState,
                    spatial = ruSpatial,
                    typedWord = typedWord,
                    taps = taps,
                    recentWords = recentWords,
                    langBias = 0f,
                    restoreFoldEnabled = restoreRussianYoEnabled,
                    out = rawCandidates,
                )
            }
        } else {
            val enLex = enLexicon
            val etLex = etLexicon
            val enHasStrongExact = enLex != null && hasStrongExactPrefix(enLex, typedWord)
            val etHasStrongExact = etLex != null && hasStrongExactPrefix(etLex, typedWord)
            val anyStrongExact = enHasStrongExact || etHasStrongExact
            if (enLex != null) {
                scoreLanguageCandidates(
                    lex = enLex,
                    lm = enMiniLm,
                    lmState = enLmState,
                    spatial = enSpatial,
                    typedWord = typedWord,
                    taps = taps,
                    recentWords = recentWords,
                    langBias = if (etContext >= 0.65f) -1.8f else 0.45f,
                    restoreFoldEnabled = true,
                    hasStrongExactPrefixHint = anyStrongExact,
                    out = rawCandidates,
                )
            }
            if (etLex != null) {
                val hasExplicitEstonianChar = typedWord.any { it.lowercaseChar() in "äöõüšž" }
                val etBias = when {
                    hasExplicitEstonianChar -> 3.0f
                    etContext >= 0.65f -> 2.1f
                    else -> -0.55f
                }
                scoreLanguageCandidates(
                    lex = etLex,
                    lm = etMiniLm,
                    lmState = etLmState,
                    spatial = enSpatial,
                    typedWord = typedWord,
                    taps = taps,
                    recentWords = recentWords,
                    langBias = etBias,
                    restoreFoldEnabled = true,
                    hasStrongExactPrefixHint = anyStrongExact,
                    out = rawCandidates,
                )
            }
        }

        // Also include personal dictionary prefix matches (including learned Estonian words on EN layout)
        val primaryLangCode = if (language == Language.RU) BinaryLexicon.LANG_RU else BinaryLexicon.LANG_EN
        fun addPersonalMatches(langCode: Int) {
            val normPrefix = PersonalDictionary.normalize(typedWord, langCode)
            for (lw in personalDictionary.matchingPrefixWords(normPrefix, langCode, maxResults = 3)) {
                val tailLen = (lw.normalizedKey.length - normPrefix.length).coerceAtLeast(0)
                val isExactFold = tailLen == 0
                // Exact personal dictionary matches outscore bundled generic homographs so saved
                // casing/diacritics (e.g. "Padriku", "Sky", "Алёна", "Tõnismägi") always rank #1.
                val score = if (isExactFold) {
                    5.0f + min(1.5f, lw.count * 0.05f)
                } else {
                    -2.2f - tailLen * 0.25f
                }
                rawCandidates.add(
                    ScoredWord(
                        display = lw.display,
                        score = score,
                        editCost = 0f,
                        editOps = 0,
                        isPrefixCompletion = tailLen > 0,
                        isExactFoldMatch = isExactFold,
                        isUnambiguousFold = isExactFold,
                        langCode = langCode,
                        isPersonal = true,
                    ),
                )
            }
        }
        addPersonalMatches(primaryLangCode)
        if (language == Language.EN) {
            addPersonalMatches(BinaryLexicon.LANG_ET)
        }

        // Deduplicate by formatted display string (keeping highest score), then sort once
        val ranked = if (rawCandidates.isEmpty()) {
            emptyList()
        } else {
            val dedupMap = LinkedHashMap<String, ScoredWord>(rawCandidates.size)
            for (sw in rawCandidates) {
                val disp = applyCasing(sw.display, casing)
                val existing = dedupMap[disp]
                if (existing == null || sw.score > existing.score) {
                    dedupMap[disp] = if (disp == sw.display) sw else sw.copy(display = disp)
                }
            }
            dedupMap.values.sortedByDescending { it.score }
        }

        // Whitelist exact surface matches (respecting sentence-start/ALL_CAPS) while allowing saved
        // capitalized or accented personal words (e.g. "Padriku", "Алёна") to auto-restore on Space.
        fun isExactPersonalSurfaceMatch(langCode: Int): Boolean {
            val lw = personalDictionary.findWord(typedWord, langCode) ?: return false
            return applyCasing(lw.display, casing) == typedWord
        }
        val isWhitelisted = isExactPersonalSurfaceMatch(primaryLangCode) ||
            (language == Language.EN && isExactPersonalSurfaceMatch(BinaryLexicon.LANG_ET))

        val top = ranked.firstOrNull()

        // Decide conservatively & intelligently whether Space should auto-correct to `top`
        val shouldAutoCorrect = run {
            if (top == null || !autoCorrectEnabled || isWhitelisted || isMixedCamelCase) return@run false
            if (suppressedAutocorrectWord != null &&
                suppressedAutocorrectWord.equals(typedWord, ignoreCase = true)
            ) {
                return@run false
            }
            if (top.display == typedWord) return@run false
            if (casing == CasingStyle.ALL_CAPS && typedWord.length >= 2 && top.editOps > 0) {
                return@run false
            }

            // 1. Single-letter English 'i' -> 'I'
            if (language == Language.EN && typedWord == "i" && top.display == "I") {
                return@run true
            }
            if (typedWord.length < 2) return@run false

            val exactEnId = if (language == Language.EN) enLexicon?.findExactSurfaceWordId(typedWord) ?: -1 else -1
            val exactEtId = if (language == Language.EN) etLexicon?.findExactSurfaceWordId(typedWord) ?: -1 else -1
            val exactRuId = if (language == Language.RU) ruLexicon?.findExactSurfaceWordId(typedWord) ?: -1 else -1

            val enDawgTier = if (language == Language.EN) enLexicon?.findExactSurfaceInDawg(typedWord) ?: 0 else 0
            val etDawgTier = if (language == Language.EN) etLexicon?.findExactSurfaceInDawg(typedWord) ?: 0 else 0
            val ruDawgTier = if (language == Language.RU) ruLexicon?.findExactSurfaceInDawg(typedWord) ?: 0 else 0

            val hasExactEn = exactEnId >= 0 || enDawgTier > 0
            val hasExactEt = exactEtId >= 0 || etDawgTier > 0 || (language == Language.EN && isValidProductiveEstonianCompound(typedWord))
            val hasExactRu = exactRuId >= 0 || ruDawgTier > 0 || (language == Language.RU && isValidProductiveRussianCompound(typedWord))
            val secondScore = ranked.getOrNull(1)?.score ?: (top.score - 5f)

            // 2. Unambiguous diacritic / apostrophe / 'ё' / personal capitalization restoration (0 letter edits)
            if (top.isExactFoldMatch && top.editOps == 0 && !top.isPrefixCompletion) {
                if (top.isPersonal) {
                    if (language == Language.EN &&
                        hasExactEn &&
                        top.langCode == BinaryLexicon.LANG_ET &&
                        etContext < 0.65f
                    ) {
                        return@run false
                    }
                    if (language == Language.RU &&
                        !restoreRussianYoEnabled &&
                        'ё' in top.display.lowercase(Locale.ROOT) &&
                        'ё' !in typedWord.lowercase(Locale.ROOT)
                    ) {
                        return@run false
                    }
                    return@run true
                }
                if (language == Language.RU) {
                    if (!restoreRussianYoEnabled && top.display.lowercase().replace('ё', 'е') == typedWord.lowercase()) {
                        return@run false
                    }
                    if (hasExactRu) {
                        // Typed form itself exists (e.g. 'все' vs 'всё') -> only auto-switch on overwhelming LM margin
                        val typedCand = ranked.firstOrNull { it.display.equals(typedWord, ignoreCase = true) }
                        return@run typedCand != null && (top.score - typedCand.score) >= 3.4f
                    }
                    return@run top.isUnambiguousFold
                } else {
                    // EN + ET bilingual layout:
                    // Never hijack a valid English word ('too' -> 'töö', 'room' -> 'rõõm') unless sentence is clearly Estonian!
                    if (hasExactEn && top.langCode == BinaryLexicon.LANG_ET) {
                        if (etContext < 0.65f) return@run false
                    }
                    // Intra-Estonian ambiguity ('oli' vs 'õli', 'tool' vs 'tööl')
                    if (hasExactEt && top.langCode == BinaryLexicon.LANG_ET && !top.isUnambiguousFold) {
                        val plainCand = ranked.firstOrNull { it.display.equals(typedWord, ignoreCase = true) }
                        return@run plainCand != null && (top.score - plainCand.score) >= 3.4f
                    }
                    if (hasExactEn && top.langCode == BinaryLexicon.LANG_ET) {
                        val enCand = ranked.firstOrNull { it.display.equals(typedWord, ignoreCase = true) }
                        return@run enCand == null || (top.score - enCand.score) >= 1.6f
                    }
                    return@run top.isUnambiguousFold || (!hasExactEn && !hasExactEt)
                }
            }

            // 3. Typo correction (editOps >= 1): only when typed word is NOT already a valid word or valid common prefix!
            if (typedWord.length < 3) return@run false
            val typedIsValidWord = when (language) {
                Language.RU -> hasExactRu
                Language.EN -> hasExactEn || (etContext >= 0.45f && hasExactEt) || exactEtId >= 0 || etDawgTier >= 3
            }
            if (typedIsValidWord) {
                // Only override a valid word if context + touch margin is overwhelming (e.g. 'вава' -> 'баба' after 'дед да')
                val typedCand = ranked.firstOrNull { it.display.equals(typedWord, ignoreCase = true) }
                val margin = if (typedCand != null) top.score - typedCand.score else 0f
                return@run !top.isPrefixCompletion && top.editOps == 1 && margin >= 3.8f
            }

            // Never truncate/corrupt a valid unfinished exact prefix (e.g. "keyb" of "keyboard", "гидронас" of "гидронасос") into a fuzzy neighbor!
            val bestExactCompletion = ranked.firstOrNull { it.editOps == 0 && it.isPrefixCompletion }
            if (bestExactCompletion != null) {
                if (top.display.length <= typedWord.length || (top.score - bestExactCompletion.score) < 2.4f) {
                    return@run false
                }
            }

            // Do not auto-expand a short valid prefix into a much longer word on Space ('клав' + Space should stay 'клав')
            if (top.isPrefixCompletion && top.editOps == 0) return@run false
            val lenDiff = abs(top.display.length - typedWord.length)
            if (lenDiff > 2) return@run false

            // Spatial + Phonotactic OOV Guard: protect deliberately center-tapped natural unknown words from mangling
            if (isProtectedByOovGuard(language, typedWord, taps, top)) {
                return@run false
            }

            val confidenceMargin = top.score - secondScore
            top.editCost <= 3.6f && top.score >= -11.8f && (confidenceMargin >= 0.45f || top.score >= -7.8f)
        }

        if (shouldAutoCorrect && top != null) {
            val autoCand = SuggestionCandidate(
                text = top.display,
                score = top.score,
                isAutoCorrect = true,
                langCode = top.langCode,
            )
            val secondary = ranked
                .drop(1)
                .filterNot { it.display == typedWord }
                .firstOrNull()
                ?.let { SuggestionCandidate(text = it.display, score = it.score, langCode = it.langCode) }

            val literalChip = SuggestionCandidate(
                text = "«$typedWord»",
                score = top.score - 0.1f,
                isLiteralKeep = true,
                rawCommitText = typedWord,
                langCode = primaryLangCode,
            )
            val slots = if (secondary != null) {
                listOf(literalChip, autoCand, secondary)
            } else {
                listOf(literalChip, autoCand)
            }
            return SuggestionEvaluation(
                slots = slots,
                centerIndex = 1,
                autoCommitCandidate = autoCand,
            )
        }

        val isKnownStandardWord = !isMixedCamelCase && isKnownOrPersonalWord(language, typedWord)
        val isEligibleForAddChip = when {
            isWordUnderCursor -> !isKnownStandardWord
            afterAutocorrectUndo -> true
            else -> !isKnownStandardWord && (
                (suppressedAutocorrectWord != null && suppressedAutocorrectWord.equals(typedWord, ignoreCase = true)) ||
                    ranked.none { it.editOps == 0 && it.isPrefixCompletion }
                )
        }
        val includeLiteralAddChip = learningAllowed &&
            !isWhitelisted &&
            isEligibleForAddChip &&
            PersonalDictionary.validateWord(typedWord) == null

        // Normal typing (no forced Space replacement):
        // STRICT RULE: NEVER echo an unfinished raw prefix of a known word in any slot!
        val visibleWords = ranked
            .filter { it.display != typedWord }
            .take(if (includeLiteralAddChip) 2 else 3)
            .map { SuggestionCandidate(text = it.display, score = it.score, langCode = it.langCode) }

        if (includeLiteralAddChip) {
            val baseScore = visibleWords.firstOrNull()?.score ?: 0f
            val literalChip = SuggestionCandidate(
                text = "«$typedWord»",
                score = baseScore - 0.1f,
                isLiteralKeep = true,
                rawCommitText = typedWord,
                langCode = primaryLangCode,
            )
            return when (visibleWords.size) {
                0 -> SuggestionEvaluation(
                    slots = listOf(literalChip),
                    centerIndex = 0,
                    autoCommitCandidate = null,
                )
                1 -> SuggestionEvaluation(
                    slots = listOf(literalChip, visibleWords[0]),
                    centerIndex = 1,
                    autoCommitCandidate = null,
                )
                else -> SuggestionEvaluation(
                    slots = listOf(literalChip, visibleWords[0], visibleWords[1]),
                    centerIndex = 1,
                    autoCommitCandidate = null,
                )
            }
        }

        return arrangeYandexSlots(visibleWords)
    }

    /**
     * Merges async Gemini cloud continuations into an idle next-word strip without disturbing an active composing word.
     */
    fun mergeCloudSuggestions(
        cloudPhrases: List<String>,
        localEval: SuggestionEvaluation,
        capitalizeNext: Boolean,
    ): SuggestionEvaluation {
        if (cloudPhrases.isEmpty()) return localEval
        val combined = ArrayList<SuggestionCandidate>(4)
        val seen = HashSet<String>()

        for (raw in cloudPhrases) {
            val clean = raw.trim()
            if (clean.isEmpty()) continue
            val formatted = if (capitalizeNext) capitalizeFirst(clean) else clean
            if (seen.add(formatted.lowercase())) {
                combined.add(SuggestionCandidate(text = formatted, score = 0f))
            }
            if (combined.size >= 2) break
        }
        // Keep top local candidate alongside cloud suggestions so strip has 3 diverse options
        val localOrdered = if (localEval.centerIndex in localEval.slots.indices) {
            listOf(localEval.slots[localEval.centerIndex]) +
                localEval.slots.filterIndexed { i, _ -> i != localEval.centerIndex }
        } else {
            localEval.slots
        }
        for (loc in localOrdered) {
            if (combined.size >= 3) break
            if (seen.add(loc.text.lowercase())) {
                combined.add(loc)
            }
        }
        return arrangeYandexSlots(combined.take(3))
    }

    private fun collectNextWordsForLang(
        lex: BinaryLexicon?,
        lmState: QuantizedMiniLm.SessionState?,
        recentWords: List<String>,
        priorBias: Float,
        sink: (String, Float) -> Unit,
    ) {
        val lastWord = recentWords.lastOrNull() ?: return
        if (lex == null) return
        val prev1Id = lex.findWordId(lastWord)
        val prev2Id = if (recentWords.size >= 2) lex.findWordId(recentWords[recentWords.size - 2]) else -1

        val idsBuf = IntArray(8)
        val probsBuf = FloatArray(8)

        // 2. Exact Word Trigrams (e.g. "дед да" -> "баба", "с днём" -> "рождения", "looking forward" -> "to")
        if (prev2Id >= 0 && prev1Id >= 0) {
            val nTp = lex.topTrigramPhrases(prev2Id, prev1Id, idsBuf, probsBuf)
            for (i in 0 until nTp) {
                val wid = idsBuf[i]
                val trigramScore = if (lmState != null) probsBuf[i] * 0.85f + 1.85f else probsBuf[i] + 1.6f
                sink(lex.word(wid), trigramScore + priorBias)
            }
        }

        // 3. Word Bigrams
        if (prev1Id >= 0) {
            val nBg = lex.topBigrams(prev1Id, idsBuf, probsBuf)
            for (i in 0 until nBg) {
                val wid = idsBuf[i]
                sink(lex.word(wid), probsBuf[i] * 0.85f + 0.55f + priorBias)
            }
        }

        // 4. Quantized INT8 GRU Mini-LM full-sentence contextual predictions
        if (lmState != null) {
            for (i in 0 until lmState.topCount) {
                val wid = lmState.topWordIds[i]
                if (wid in 0 until lex.wordCount) {
                    var sc = lmState.topLogProbs[i] + 0.45f
                    var matchedTrigram = false
                    if (prev2Id >= 0 && prev1Id >= 0) {
                        val tp = lex.trigramPhraseLogProb(prev2Id, prev1Id, wid)
                        if (!tp.isNaN()) {
                            sc = max(sc, tp + 2.1f)
                            matchedTrigram = true
                        }
                    }
                    if (!matchedTrigram && prev1Id >= 0) {
                        val bg = lex.bigramLogProb(prev1Id, wid)
                        if (!bg.isNaN()) sc = max(sc, (sc + bg) * 0.55f + 0.8f)
                    }
                    sink(lex.word(wid), sc + priorBias)
                }
            }
        }
    }

    private fun hasStrongExactPrefix(lex: BinaryLexicon, typedWord: String): Boolean {
        val syms = lex.normalizeToSymbols(typedWord)
        if (syms.isEmpty()) return false
        var node = 0
        for (s in syms) {
            node = lex.findChild(node, s)
            if (node < 0) return false
        }
        return lex.nodeMaxSubtreeLogProb(node) >= -11.5f
    }

    private fun scoreLanguageCandidates(
        lex: BinaryLexicon,
        lm: QuantizedMiniLm?,
        lmState: QuantizedMiniLm.SessionState?,
        spatial: SpatialTouchModel,
        typedWord: String,
        taps: List<SpatialTouchModel.TapSample>,
        recentWords: List<String>,
        langBias: Float,
        restoreFoldEnabled: Boolean,
        hasStrongExactPrefixHint: Boolean = false,
        out: MutableList<ScoredWord>,
    ) {
        val syms = lex.normalizeToSymbols(typedWord)
        if (syms.isEmpty()) return
        val L = syms.size

        // Build per-position spatial substitution cost matrix [L][alphabetLen]
        val symCosts = Array(L) { idx ->
            val tap = taps.getOrNull(idx)
                ?: SpatialTouchModel.TapSample(typedWord[min(idx, typedWord.lastIndex)], -1f, -1f)
            spatial.computeSymbolCosts(tap, lex)
        }

        val prev1Id = recentWords.lastOrNull()?.let { lex.findWordId(it) } ?: -1
        val prev2Id = if (recentWords.size >= 2) lex.findWordId(recentWords[recentWords.size - 2]) else -1
        val useNeural = lm != null && lmState != null && recentWords.isNotEmpty()

        fun quickContextScoreFor(wid: Int, unigram: Float): Float {
            var best = unigram
            if (prev2Id >= 0 && prev1Id >= 0) {
                val tp = lex.trigramPhraseLogProb(prev2Id, prev1Id, wid)
                if (!tp.isNaN()) {
                    best = max(best, tp + 2.2f)
                }
            }
            if (prev1Id >= 0) {
                val bg = lex.bigramLogProb(prev1Id, wid)
                if (!bg.isNaN()) {
                    best = max(best, 0.35f * best + 0.65f * bg + 1.15f)
                }
            }
            return best + langBias
        }

        fun fullContextScoreFor(wid: Int, disp: String, unigram: Float): Float {
            var best = unigram
            if (useNeural) {
                val neural = lm!!.scoreWordOrSubwords(lmState!!, wid, disp)
                best = 0.45f * unigram + 0.55f * neural + 0.65f
            }
            if (prev2Id >= 0 && prev1Id >= 0) {
                val tp = lex.trigramPhraseLogProb(prev2Id, prev1Id, wid)
                if (!tp.isNaN()) {
                    best = max(best, tp + 2.2f)
                }
            }
            if (prev1Id >= 0) {
                val bg = lex.bigramLogProb(prev1Id, wid)
                if (!bg.isNaN()) {
                    best = max(best, 0.35f * best + 0.65f * bg + 1.15f)
                }
            }
            return best + langBias
        }

        val stage1Map = HashMap<Int, Stage1Candidate>(48)

        fun recordCandidate(
            wid: Int,
            editCost: Float,
            editOps: Int,
            matchedPrefixLen: Int,
        ) {
            val disp = lex.word(wid)
            val wSymCount = lex.countNormalizedSymbols(disp)
            val tailChars = (wSymCount - matchedPrefixLen).coerceAtLeast(0)
            val isCompletion = tailChars > 0
            val isExactFold = editOps == 0 && !isCompletion

            val zeroEditBonus = when {
                editOps != 0 -> 0f
                L >= 4 -> 2.65f
                L == 3 -> 1.15f
                else -> 0f
            }
            val tailPenalty = if (tailChars == 0) {
                0f
            } else if (editOps == 0) {
                0.22f + min(6, tailChars) * 0.12f
            } else {
                0.38f + min(8, tailChars) * 0.22f
            }

            var surfaceBonus = 0f
            if (lex.hasFoldedChars(wid)) {
                if (disp.equals(typedWord, ignoreCase = true)) {
                    surfaceBonus += 0.95f
                } else if (!restoreFoldEnabled && lex.langCode == BinaryLexicon.LANG_RU && 'ё' in disp) {
                    surfaceBonus -= 0.15f
                } else if (lex.isUnambiguousFold(wid)) {
                    surfaceBonus += 0.35f
                }
            }

            val prev = stage1Map[wid]
            val unigram = prev?.unigram ?: lex.wordLogProb(wid)
            val quickCtx = prev?.bigramOrTrigramFloor ?: quickContextScoreFor(wid, unigram)
            val quickTotal = quickCtx - editCost - tailPenalty + zeroEditBonus + surfaceBonus
            if (prev == null) {
                stage1Map[wid] = Stage1Candidate(
                    wid = wid,
                    display = disp,
                    quickScore = quickTotal,
                    unigram = unigram,
                    bigramOrTrigramFloor = quickCtx,
                    editCost = editCost,
                    editOps = editOps,
                    tailPenalty = tailPenalty,
                    zeroEditBonus = zeroEditBonus,
                    surfaceBonus = surfaceBonus,
                    isPrefixCompletion = isCompletion,
                    isExactFoldMatch = isExactFold,
                )
            } else if (quickTotal > prev.quickScore) {
                prev.quickScore = quickTotal
                prev.editCost = editCost
                prev.editOps = editOps
                prev.tailPenalty = tailPenalty
                prev.zeroEditBonus = zeroEditBonus
                prev.surfaceBonus = surfaceBonus
                prev.isPrefixCompletion = isCompletion
                prev.isExactFoldMatch = isExactFold
            }
        }

        // 1. Exact folded Trie path + top prefix completions
        var exactNode = 0
        for (s in syms) {
            exactNode = lex.findChild(exactNode, s)
            if (exactNode < 0) break
        }
        if (exactNode >= 0) {
            val tStart = lex.nodeTermStart(exactNode)
            val tCount = lex.nodeTermCount(exactNode)
            for (i in 0 until tCount) {
                recordCandidate(lex.termWordId(tStart + i), editCost = 0f, editOps = 0, matchedPrefixLen = L)
            }
            val nComp = lex.collectTopCompletions(exactNode, 10, walkCompBuf)
            for (i in 0 until nComp) {
                recordCandidate(walkCompBuf[i], editCost = 0f, editOps = 0, matchedPrefixLen = L)
            }
        }

        // 2. Full-word Spatial Damerau-Levenshtein Fuzzy Trie Walk (NO sacred first letter!)
        val hasStrongExact = hasStrongExactPrefixHint ||
            (exactNode >= 0 && lex.nodeMaxSubtreeLogProb(exactNode) >= -11.5f)
        if (L in 2..MAX_FUZZY_WORD_LEN) {
            val maxEdits = if (L >= 5 && !hasStrongExact) 2 else 1
            val maxCostBudget = when {
                hasStrongExact -> 2.6f
                L >= 6 -> 4.4f
                else -> 3.4f
            }
            val initRow = walkRows[0]
            val initOps = walkOps[0]
            for (j in 0..L) {
                initRow[j] = j * DELETION_COST
                initOps[j] = j
            }
            fuzzyWalkTrie(
                lex = lex,
                nodeId = 0,
                depth = 0,
                prevSym = -1,
                prevParentRow = null,
                prevParentOps = null,
                parentRow = initRow,
                parentOps = initOps,
                syms = syms,
                symCosts = symCosts,
                maxEdits = maxEdits,
                maxCostBudget = maxCostBudget,
                onCandidate = ::recordCandidate,
            )
        }

        // 3. Mid/Tail Character 3-Gram Rescue Index (recovers severe early-word typos on L >= 5!)
        if (L >= 5 && !hasStrongExact) {
            val rescueBuf = IntArray(28)
            val nRescued = lex.rescueByTailTrigrams(syms, 28, rescueBuf)
            for (i in 0 until nRescued) {
                val wid = rescueBuf[i]
                if (stage1Map.containsKey(wid)) continue
                val wDisp = lex.word(wid)
                val wSyms = lex.normalizeToSymbols(wDisp)
                if (wSyms.size < L - 2) continue
                val align = alignPrefixSpatialDamerau(syms, symCosts, wSyms)
                if (align.editOps <= 3 && align.cost <= 6.2f) {
                    recordCandidate(
                        wid = wid,
                        editCost = align.cost,
                        editOps = align.editOps,
                        matchedPrefixLen = align.matchedWordPrefixLen,
                    )
                }
            }
        }

        // Stage 2: Neural reranking ONLY on exact matches + top Stage-1 fuzzy finalists
        val evaluatedIds = HashMap<Int, ScoredWord>(stage1Map.size + 4)
        fun materialize(c: Stage1Candidate, neural: Boolean): ScoredWord {
            val finalScore = if (neural) {
                fullContextScoreFor(c.wid, c.display, c.unigram) -
                    c.editCost - c.tailPenalty + c.zeroEditBonus + c.surfaceBonus
            } else {
                c.quickScore
            }
            return ScoredWord(
                display = c.display,
                score = finalScore,
                editCost = c.editCost,
                editOps = c.editOps,
                isPrefixCompletion = c.isPrefixCompletion,
                isExactFoldMatch = c.isExactFoldMatch,
                isUnambiguousFold = lex.isUnambiguousFold(c.wid),
                langCode = lex.langCode,
            )
        }
        if (useNeural && stage1Map.size > NEURAL_RERANK_FUZZY_CAP) {
            val fuzzyList = ArrayList<Stage1Candidate>(stage1Map.size)
            for (c in stage1Map.values) {
                if (c.editOps == 0) {
                    evaluatedIds[c.wid] = materialize(c, neural = true)
                } else {
                    fuzzyList.add(c)
                }
            }
            fuzzyList.sortByDescending { it.quickScore }
            val rerankCount = min(NEURAL_RERANK_FUZZY_CAP, fuzzyList.size)
            for (idx in 0 until rerankCount) {
                val c = fuzzyList[idx]
                evaluatedIds[c.wid] = materialize(c, neural = true)
            }
        } else {
            for (c in stage1Map.values) {
                evaluatedIds[c.wid] = materialize(c, neural = useNeural)
            }
        }

        // When starting a sentence with no governing preposition/verb, prefer nominative -а lemma over oblique case siblings
        if (lex.langCode == BinaryLexicon.LANG_RU && recentWords.isEmpty() && evaluatedIds.size >= 3) {
            val byDisplay = evaluatedIds.entries.associate { it.value.display to it.key }
            for ((disp, wid) in byDisplay) {
                if (disp.length >= 5 && disp.endsWith('а')) {
                    val stem = disp.substring(0, disp.length - 1)
                    val cur = evaluatedIds[wid] ?: continue
                    var obliqueSiblings = 0
                    for (suf in arrayOf("е", "у", "ы", "и", "ой")) {
                        val sibId = byDisplay[stem + suf] ?: continue
                        val sib = evaluatedIds[sibId] ?: continue
                        if (sib.editOps == cur.editOps) obliqueSiblings++
                    }
                    if (obliqueSiblings >= 2) {
                        evaluatedIds[wid] = cur.copy(score = cur.score + 0.75f)
                    }
                }
            }
        }

        out.addAll(evaluatedIds.values)

        // 4. Tier-2 Minimal Morphological Surface DAWG (millions of inflected, compound, and colloquial forms!)
        val seenLower = HashSet<String>(evaluatedIds.size + 16)
        for (sw in evaluatedIds.values) {
            seenLower.add(sw.display.lowercase())
        }

        val zeroEditBonus = when {
            L >= 4 -> 2.65f
            L == 3 -> 1.15f
            else -> 0f
        }

        val tier2BaseFloor = if (lex.wordCount > 0) {
            min(-13.6f, lex.wordLogProb(lex.wordCount - 1))
        } else {
            -14.5f
        }

        fun dawgUnigramFor(tier: Int): Float = when (tier) {
            4 -> tier2BaseFloor - 0.15f
            3 -> tier2BaseFloor - 0.60f
            2 -> tier2BaseFloor - 1.10f
            else -> tier2BaseFloor - 1.65f
        }

        fun scoreExtendedSurface(
            surface: String,
            tier: Int,
            tailChars: Int,
            isUnambigFold: Boolean,
            extraBias: Float = 0f,
        ): ScoredWord {
            val baseUnigram = dawgUnigramFor(tier)
            val ctxScore = if (lm != null && lmState != null && recentWords.isNotEmpty()) {
                val neural = lm.scoreWordOrSubwords(lmState, -1, surface)
                (0.45f * baseUnigram + 0.55f * neural + 0.65f) + langBias + extraBias
            } else {
                baseUnigram + langBias + extraBias
            }
            val tailPenalty = if (tailChars == 0) 0f else (0.22f + min(6, tailChars) * 0.12f)
            val hasFoldDiff = tailChars == 0 && !surface.equals(typedWord, ignoreCase = true)
            var surfaceBonus = 0f
            if (surface.equals(typedWord, ignoreCase = true) && surface.any { it.lowercaseChar() in "ёäöõüšž'" }) {
                surfaceBonus += 0.95f
            } else if (hasFoldDiff) {
                if (!restoreFoldEnabled && lex.langCode == BinaryLexicon.LANG_RU && 'ё' in surface) {
                    surfaceBonus -= 0.15f
                } else if (isUnambigFold) {
                    surfaceBonus += 0.35f
                }
            }
            return ScoredWord(
                display = surface,
                score = ctxScore - tailPenalty + zeroEditBonus + surfaceBonus,
                editCost = 0f,
                editOps = 0,
                isPrefixCompletion = tailChars > 0,
                isExactFoldMatch = tailChars == 0,
                isUnambiguousFold = isUnambigFold,
                langCode = lex.langCode,
            )
        }

        if (lex.hasMorphDawg && typedWord.length >= 2) {
            val dawgCands = lex.queryDawgFoldedAndCompletions(typedWord, maxCompletions = 10)
            val fullDawgMatches = dawgCands.count { it.tailChars == 0 }
            val plainExactExists = lex.hasExactSurfaceWord(typedWord)
            for (dc in dawgCands) {
                val lowDisp = dc.surface.lowercase()
                if (!seenLower.add(lowDisp)) continue
                val hasFoldDiff = dc.tailChars == 0 && !dc.surface.equals(typedWord, ignoreCase = true)
                val isUnambig = hasFoldDiff && !plainExactExists && fullDawgMatches == 1
                out.add(
                    scoreExtendedSurface(
                        surface = dc.surface,
                        tier = dc.tier,
                        tailChars = dc.tailChars,
                        isUnambigFold = isUnambig,
                    ),
                )
            }
        }

        // 5. Productive Russian compound completion & 'ё' restoration ('гидро-'/'нейро-'/'крипто-' + known stem)
        if (lex.langCode == BinaryLexicon.LANG_RU && typedWord.length >= 6) {
            val lowTyped = typedWord.lowercase()
            for (pref in RU_PRODUCTIVE_PREFIXES) {
                if (lowTyped.startsWith(pref) && lowTyped.length - pref.length >= 3) {
                    val rem = lowTyped.substring(pref.length)
                    val remPlainExists = lex.hasExactSurfaceWord(rem)
                    if (lex.hasMorphDawg) {
                        val remCands = lex.queryDawgFoldedAndCompletions(rem, maxCompletions = 4)
                        val fullRemCount = remCands.count { it.tailChars == 0 }
                        for (rc in remCands) {
                            if (rc.isProperNoun || rc.surface.length < 4 || rc.tier < 2) continue
                            val compound = pref + rc.surface
                            if (!seenLower.add(compound.lowercase())) continue
                            val hasFoldDiff = rc.tailChars == 0 && !compound.equals(typedWord, ignoreCase = true)
                            val isUnambig = hasFoldDiff && !remPlainExists && fullRemCount == 1
                            out.add(
                                scoreExtendedSurface(
                                    surface = compound,
                                    tier = min(4, rc.tier),
                                    tailChars = rc.tailChars,
                                    isUnambigFold = isUnambig,
                                    extraBias = -0.35f,
                                ),
                            )
                        }
                    } else {
                        val remSyms = lex.normalizeToSymbols(rem)
                        var rNode = 0
                        for (s in remSyms) {
                            rNode = lex.findChild(rNode, s)
                            if (rNode < 0) break
                        }
                        if (rNode >= 0) {
                            val compBuf = IntArray(4)
                            val nComp = lex.collectTopCompletions(rNode, 4, compBuf)
                            for (cIdx in 0 until nComp) {
                                val remWord = lex.word(compBuf[cIdx])
                                if (remWord.length < 3 || remWord[0].isUpperCase()) continue
                                val compound = pref + remWord
                                if (!seenLower.add(compound.lowercase())) continue
                                val tailLen = (remWord.length - rem.length).coerceAtLeast(0)
                                val hasFoldDiff = tailLen == 0 && !compound.equals(typedWord, ignoreCase = true)
                                val isUnambig = hasFoldDiff && !remPlainExists && lex.isUnambiguousFold(compBuf[cIdx])
                                out.add(
                                    scoreExtendedSurface(
                                        surface = compound,
                                        tier = 3,
                                        tailChars = tailLen,
                                        isUnambigFold = isUnambig,
                                        extraBias = -0.35f,
                                    ),
                                )
                            }
                        }
                    }
                    break
                }
            }
        }
    }

    private fun isValidProductiveRussianCompound(word: String): Boolean {
        val lex = ruLexicon ?: return false
        if (word.length < 6) return false
        val low = word.lowercase()
        for (pref in RU_PRODUCTIVE_PREFIXES) {
            if (low.startsWith(pref)) {
                val rem = low.substring(pref.length)
                if (rem.length >= 3) {
                    val t1 = lex.findExactSurfaceWordId(rem)
                    if (t1 >= 0 && !lex.isProperNoun(t1)) return true
                    if (lex.findExactSurfaceInDawg(rem) >= 2) return true
                }
            }
        }
        return false
    }

    private fun isValidProductiveEstonianCompound(word: String): Boolean {
        val lex = etLexicon ?: return false
        if (word.length < 8 || word.length > 34) return false
        val low = word.lowercase()
        for (split in 4..(low.length - 4)) {
            val left = low.substring(0, split)
            val right = low.substring(split)
            val leftOk = lex.findExactSurfaceWordId(left) >= 0 || lex.findExactSurfaceInDawg(left) >= 2
            if (!leftOk) continue
            val rightOk = lex.findExactSurfaceWordId(right) >= 0 || lex.findExactSurfaceInDawg(right) >= 2
            if (rightOk) return true
        }
        return false
    }

    /**
     * Spatial + Phonotactic OOV Guard: suppresses forced Space autocorrection when the user
     * deliberately hit close to every key center and the word obeys the language's character 4-gram
     * phonotactics (e.g., personal surnames, brands, fresh slang), without blocking genuine neighbor
     * fat-finger slips or two-thumb adjacent transpositions.
     */
    private fun isProtectedByOovGuard(
        language: Language,
        typedWord: String,
        taps: List<SpatialTouchModel.TapSample>,
        topCandidate: ScoredWord,
    ): Boolean {
        if (typedWord.length < 5 || topCandidate.editOps < 1) return false
        if (topCandidate.editOps == 1 && isSingleAdjacentTransposition(typedWord, topCandidate.display)) {
            return false
        }

        val spatial = spatialModelFor(language)
        var realTaps = 0
        var distSum = 0f
        var maxDist = 0f
        for (tap in taps) {
            val d = spatial.tapCenterDistance(tap)
            if (d >= 0f) {
                realTaps++
                distSum += d
                if (d > maxDist) maxDist = d
            }
        }
        val minRequiredCoords = max(4, (typedWord.length * 3) / 4)
        if (realTaps < minRequiredCoords) return false
        val avgDist = distSum / realTaps
        if (avgDist > 0.34f || maxDist > 0.48f) return false

        fun isPhonotacticallyNatural(lex: BinaryLexicon?): Boolean {
            if (lex == null || !lex.hasPhonotactics) return false
            val p = lex.evaluatePhonotactics(typedWord)
            return p.transitionCount >= 4 && p.avgLogProb >= -3.25f && p.minLogProb >= -5.75f
        }

        return if (language == Language.RU) {
            isPhonotacticallyNatural(ruLexicon)
        } else {
            isPhonotacticallyNatural(enLexicon) || isPhonotacticallyNatural(etLexicon)
        }
    }

    private fun followExactSuffix(
        lex: BinaryLexicon,
        startNode: Int,
        startDepth: Int,
        syms: IntArray,
        fromIdx: Int,
        editCost: Float,
        editOps: Int,
        maxEdits: Int,
        onCandidate: (wid: Int, editCost: Float, editOps: Int, matchedPrefixLen: Int) -> Unit,
    ) {
        val L = syms.size
        var node = startNode
        for (k in fromIdx until L) {
            node = lex.findChild(node, syms[k])
            if (node < 0) return
        }
        val endDepth = startDepth + (L - fromIdx)
        val tCount = lex.nodeTermCount(node)
        if (tCount > 0 && endDepth >= L - 1) {
            val tStart = lex.nodeTermStart(node)
            for (t in 0 until tCount) {
                onCandidate(lex.termWordId(tStart + t), editCost, editOps, endDepth)
            }
        }
        val compBudget = if (L >= 6) 3.85f else 2.9f
        if (L >= 4 && endDepth >= L - 2 && editOps in 1..maxEdits && editCost <= compBudget) {
            val nComp = lex.collectTopCompletions(node, 10, walkCompBuf)
            for (c in 0 until nComp) {
                onCandidate(walkCompBuf[c], editCost, editOps, endDepth)
            }
        }
    }

    private fun fuzzyWalkTrie(
        lex: BinaryLexicon,
        nodeId: Int,
        depth: Int,
        prevSym: Int,
        prevParentRow: FloatArray?,
        prevParentOps: IntArray?,
        parentRow: FloatArray,
        parentOps: IntArray,
        syms: IntArray,
        symCosts: Array<FloatArray>,
        maxEdits: Int,
        maxCostBudget: Float,
        onCandidate: (wid: Int, editCost: Float, editOps: Int, matchedPrefixLen: Int) -> Unit,
    ) {
        val L = syms.size
        val curDepth = depth + 1
        if (curDepth > L + 2 || curDepth > MAX_FUZZY_DEPTH) return

        val eStart = lex.nodeEdgeStart(nodeId)
        val eCount = lex.nodeEdgeCount(nodeId)
        val curRow = walkRows[curDepth]
        val curOps = walkOps[curDepth]

        for (e in 0 until eCount) {
            val sym = lex.edgeSymbol(eStart + e)
            val child = lex.edgeChild(eStart + e)

            curRow[0] = curDepth * INSERTION_COST
            curOps[0] = curDepth

            var hasAliveCell = curRow[0] <= maxCostBudget && curOps[0] <= maxEdits
            var hasEditCapableCell = curOps[0] < maxEdits && curRow[0] <= maxCostBudget - MIN_EDIT_STEP_COST

            for (j in 1..L) {
                val subStep = symCosts[j - 1][sym]
                val subCost = parentRow[j - 1] + subStep
                val subOp = parentOps[j - 1] + (if (subStep > 0.01f) 1 else 0)

                val delCost = curRow[j - 1] + DELETION_COST // user typed an extra char
                val delOp = curOps[j - 1] + 1

                val insCost = parentRow[j] + INSERTION_COST // user skipped a char in word
                val insOp = parentOps[j] + 1

                var bestCost = subCost
                var bestOp = subOp
                if (delCost < bestCost) {
                    bestCost = delCost
                    bestOp = delOp
                }
                if (insCost < bestCost) {
                    bestCost = insCost
                    bestOp = insOp
                }

                // Adjacent transposition (e.g. "калвиату" -> "клавиатура", "привте" -> "привет", even at pos 0-1!)
                if (j >= 2 && prevParentRow != null && prevParentOps != null && prevSym >= 0 &&
                    syms[j - 1] == prevSym && syms[j - 2] == sym
                ) {
                    val transCost = prevParentRow[j - 2] + TRANSPOSITION_COST
                    val transOp = prevParentOps[j - 2] + 1
                    if (transCost < bestCost) {
                        bestCost = transCost
                        bestOp = transOp
                    }
                }

                curRow[j] = bestCost
                curOps[j] = bestOp
                if (bestCost <= maxCostBudget && bestOp <= maxEdits) {
                    hasAliveCell = true
                    if (bestOp < maxEdits && bestCost <= maxCostBudget - MIN_EDIT_STEP_COST) {
                        hasEditCapableCell = true
                    }
                }
            }

            if (!hasAliveCell) continue

            // Full-word match at this node (explains all L typed taps!)
            val fullCost = curRow[L]
            val fullOps = curOps[L]
            if (fullCost <= maxCostBudget && fullOps <= maxEdits) {
                val tCount = lex.nodeTermCount(child)
                if (tCount > 0 && curDepth >= L - 1) {
                    val tStart = lex.nodeTermStart(child)
                    for (t in 0 until tCount) {
                        onCandidate(lex.termWordId(tStart + t), fullCost, fullOps, curDepth)
                    }
                }

                // Early-typo prefix completion! If all L>=4 typed letters align cleanly to this node
                // (e.g. "слобщен" -> node "сообщен", "калвиату" -> node "клавиату"), pull top completions!
                val compBudget = if (L >= 6) 3.85f else 2.9f
                if (L >= 4 && curDepth >= L - 2 && fullOps in 1..maxEdits && fullCost <= compBudget) {
                    val nComp = lex.collectTopCompletions(child, 10, walkCompBuf)
                    for (c in 0 until nComp) {
                        onCandidate(walkCompBuf[c], fullCost, fullOps, curDepth)
                    }
                }
            }

            // Exact-suffix fast path: when no alive cell can afford another edit and no transposition
            // can start at curDepth+1, jump straight along exact remaining syms[j..L-1] via findChild!
            if (!hasEditCapableCell) {
                var canTransposeNext = false
                for (j in 2..L) {
                    if (syms[j - 1] == sym &&
                        parentOps[j - 2] < maxEdits &&
                        parentRow[j - 2] + TRANSPOSITION_COST <= maxCostBudget
                    ) {
                        canTransposeNext = true
                        break
                    }
                }
                if (!canTransposeNext) {
                    for (j in 0 until L) {
                        if (curOps[j] <= maxEdits && curRow[j] <= maxCostBudget) {
                            followExactSuffix(
                                lex = lex,
                                startNode = child,
                                startDepth = curDepth,
                                syms = syms,
                                fromIdx = j,
                                editCost = curRow[j],
                                editOps = curOps[j],
                                maxEdits = maxEdits,
                                onCandidate = onCandidate,
                            )
                        }
                    }
                    continue
                }
            }

            fuzzyWalkTrie(
                lex = lex,
                nodeId = child,
                depth = curDepth,
                prevSym = sym,
                prevParentRow = parentRow,
                prevParentOps = parentOps,
                parentRow = curRow,
                parentOps = curOps,
                syms = syms,
                symCosts = symCosts,
                maxEdits = maxEdits,
                maxCostBudget = maxCostBudget,
                onCandidate = onCandidate,
            )
        }
    }

    private data class PrefixAlignment(
        val cost: Float,
        val editOps: Int,
        val matchedWordPrefixLen: Int,
    )

    /**
     * Aligns all `L` typed taps against the best matching prefix `1..min(W, L+2)` of rescued word `wSyms`,
     * heavily penalizing consecutive mismatches at the tail while forgiving 1–2 early typos.
     */
    private fun alignPrefixSpatialDamerau(
        syms: IntArray,
        symCosts: Array<FloatArray>,
        wSyms: IntArray,
    ): PrefixAlignment {
        val L = syms.size
        val maxPrefix = min(wSyms.size, L + 2)
        val dp = Array(maxPrefix + 1) { FloatArray(L + 1) }
        val ops = Array(maxPrefix + 1) { IntArray(L + 1) }

        for (j in 0..L) {
            dp[0][j] = j * DELETION_COST
            ops[0][j] = j
        }
        for (i in 1..maxPrefix) {
            dp[i][0] = i * INSERTION_COST
            ops[i][0] = i
        }

        for (i in 1..maxPrefix) {
            val wSym = wSyms[i - 1]
            for (j in 1..L) {
                val subStep = symCosts[j - 1][wSym]
                var bestCost = dp[i - 1][j - 1] + subStep
                var bestOp = ops[i - 1][j - 1] + (if (subStep > 0.01f) 1 else 0)

                val delCost = dp[i][j - 1] + DELETION_COST
                if (delCost < bestCost) {
                    bestCost = delCost
                    bestOp = ops[i][j - 1] + 1
                }
                val insCost = dp[i - 1][j] + INSERTION_COST
                if (insCost < bestCost) {
                    bestCost = insCost
                    bestOp = ops[i - 1][j] + 1
                }
                if (i >= 2 && j >= 2 && syms[j - 1] == wSyms[i - 2] && syms[j - 2] == wSym) {
                    val trCost = dp[i - 2][j - 2] + TRANSPOSITION_COST
                    if (trCost < bestCost) {
                        bestCost = trCost
                        bestOp = ops[i - 2][j - 2] + 1
                    }
                }
                dp[i][j] = bestCost
                ops[i][j] = bestOp
            }
        }

        val minPrefix = max(1, L - 2)
        var bestI = minPrefix
        var bestCost = dp[minPrefix][L]
        var bestOps = ops[minPrefix][L]
        for (i in (minPrefix + 1)..maxPrefix) {
            if (dp[i][L] < bestCost) {
                bestCost = dp[i][L]
                bestOps = ops[i][L]
                bestI = i
            }
        }
        return PrefixAlignment(bestCost, bestOps, bestI)
    }

    /**
     * Detects whether the current sentence on the `EN` layout is being written in Estonian (`0f..1f`).
     */
    fun detectEstonianContextScore(recentWords: List<String>): Float {
        if (recentWords.isEmpty()) return 0f
        val enLex = enLexicon
        val etLex = etLexicon ?: return 0f
        val window = recentWords.takeLast(3)
        if (lastEtCtxWords == window) return lastEtCtxScore
        var etEvidence = 0f
        for ((idx, raw) in window.withIndex()) {
            val weight = if (idx == window.lastIndex) 1.0f else 0.65f
            if (raw.any { it.lowercaseChar() in "äöõüšž" }) {
                etEvidence += 1.2f * weight
                continue
            }
            val etId = etLex.findWordId(raw)
            val enId = enLex?.findExactSurfaceWordId(raw) ?: -1
            if (etId >= 0 && enId < 0) {
                etEvidence += 0.95f * weight
            } else if (etId >= 0 && enId >= 0) {
                val diff = etLex.wordLogProb(etId) - (enLex?.wordLogProb(enId) ?: -20f)
                if (diff > 1.8f) {
                    etEvidence += 0.65f * weight
                } else if (diff < -1.5f) {
                    etEvidence -= 0.7f * weight
                }
            } else if (enId >= 0) {
                etEvidence -= 0.8f * weight
            }
        }
        val score = etEvidence.coerceIn(0f, 1.5f)
        lastEtCtxWords = window
        lastEtCtxScore = score
        return score
    }

    companion object {
        private const val INSERTION_COST = 1.85f
        private const val DELETION_COST = 1.95f
        private const val TRANSPOSITION_COST = 1.05f
        private const val MIN_EDIT_STEP_COST = 0.65f
        private const val MAX_FUZZY_WORD_LEN = 24
        private const val MAX_FUZZY_DEPTH = MAX_FUZZY_WORD_LEN + 2
        private const val NEURAL_RERANK_FUZZY_CAP = 24

        val RU_PRODUCTIVE_PREFIXES = arrayOf(
            "гидро", "электро", "авто", "авиа", "нейро", "видео", "аудио",
            "микро", "макро", "мега", "супер", "гипер", "анти", "псевдо",
            "полу", "само", "мульти", "кибер", "крипто", "био", "гео",
            "термо", "фото", "радио", "теле", "мото", "вело", "аэро",
            "агро", "эко", "нано", "техно", "инфо", "стерео", "моно",
            "поли", "ультра", "экстра", "интер", "транс", "контр", "сверх",
            "внутри", "много", "мало", "высоко", "низко", "обще", "взаимо",
        )

        private fun isSingleAdjacentTransposition(a: String, b: String): Boolean {
            if (a.length != b.length || a.length < 2) return false
            val la = a.lowercase()
            val lb = b.lowercase()
            var diffIdx = -1
            var i = 0
            while (i < la.length) {
                if (la[i] != lb[i]) {
                    if (diffIdx >= 0 || i + 1 >= la.length) return false
                    if (la[i] != lb[i + 1] || la[i + 1] != lb[i]) return false
                    diffIdx = i
                    i += 2
                } else {
                    i++
                }
            }
            return diffIdx >= 0
        }

        /**
         * Orders 1–3 candidates in Yandex Keyboard's center-out layout:
         * - 1 candidate:  `[ 1st ]`, `centerIndex = 0`
         * - 2 candidates: `[ 2nd, 1st ]`, `centerIndex = 1`
         * - 3 candidates: `[ 2nd, 1st, 3rd ]`, `centerIndex = 1`
         */
        fun arrangeYandexSlots(
            rankedTop: List<SuggestionCandidate>,
        ): SuggestionEvaluation = when (rankedTop.size) {
            0 -> SuggestionEvaluation.EMPTY
            1 -> SuggestionEvaluation(listOf(rankedTop[0]), centerIndex = 0, autoCommitCandidate = null)
            2 -> SuggestionEvaluation(
                listOf(rankedTop[1], rankedTop[0]),
                centerIndex = 1,
                autoCommitCandidate = null,
            )
            else -> SuggestionEvaluation(
                listOf(rankedTop[1], rankedTop[0], rankedTop[2]),
                centerIndex = 1,
                autoCommitCandidate = null,
            )
        }

        fun detectCasingStyle(typed: String): CasingStyle {
            if (typed.isEmpty()) return CasingStyle.LOWER
            val letters = typed.filter { it.isLetter() }
            if (letters.isEmpty()) return CasingStyle.LOWER
            if (letters.length >= 2 && letters.all { it.isUpperCase() }) return CasingStyle.ALL_CAPS
            if (typed[0].isUpperCase()) return CasingStyle.INITIAL_CAP
            return CasingStyle.LOWER
        }

        fun applyCasing(word: String, style: CasingStyle): String {
            if (word.isEmpty()) return word
            return when (style) {
                CasingStyle.ALL_CAPS -> word.uppercase(Locale.ROOT)
                CasingStyle.INITIAL_CAP -> capitalizeFirst(word)
                CasingStyle.LOWER -> word
            }
        }

        fun capitalizeFirst(s: String): String {
            if (s.isEmpty() || s[0].isUpperCase()) return s
            return s[0].uppercaseChar() + s.substring(1)
        }

        private fun BinaryLexicon.hasExactSurfaceWord(surface: String): Boolean =
            findExactSurfaceWordId(surface) >= 0 || findExactSurfaceInDawg(surface) > 0

        private fun BinaryLexicon.findExactSurfaceWordId(surface: String): Int {
            val syms = normalizeToSymbols(surface)
            if (syms.isEmpty()) return -1
            var node = 0
            for (s in syms) {
                node = findChild(node, s)
                if (node < 0) return -1
            }
            val tStart = nodeTermStart(node)
            val tCount = nodeTermCount(node)
            for (i in 0 until tCount) {
                val wid = termWordId(tStart + i)
                if (word(wid).equals(surface, ignoreCase = true)) return wid
            }
            return -1
        }
    }
}
