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
        val isProperNoun: Boolean,
        val langCode: Int,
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
    ): List<String> {
        val tail = if (recentWords.size <= 12) recentWords else recentWords.subList(recentWords.size - 12, recentWords.size)
        if (language == Language.RU) {
            val lex = ruLexicon
            val lm = ruMiniLm
            val st = ruLmState
            if (lex != null && lm != null && st != null) {
                val ids = IntArray(tail.size) { idx -> lex.findWordId(tail[idx]) }
                lm.setContextWords(st, ids, ids.size, computeTopPredictions = computeNextWordTop)
            }
        } else {
            val enLex = enLexicon
            val enLm = enMiniLm
            val enSt = enLmState
            if (enLex != null && enLm != null && enSt != null) {
                val ids = IntArray(tail.size) { idx -> enLex.findWordId(tail[idx]) }
                enLm.setContextWords(enSt, ids, ids.size, computeTopPredictions = computeNextWordTop)
            }
            val etLex = etLexicon
            val etLm = etMiniLm
            val etSt = etLmState
            if (etLex != null && etLm != null && etSt != null) {
                val ids = IntArray(tail.size) { idx -> etLex.findWordId(tail[idx]) }
                etLm.setContextWords(etSt, ids, ids.size, computeTopPredictions = computeNextWordTop)
            }
        }
        return tail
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
        syncContext(language, recentWords, computeNextWordTop = true)

        val candidates = LinkedHashMap<String, Float>()

        fun addCand(word: String, score: Float) {
            if (word.isEmpty()) return
            val formatted = if (capitalizeNext) capitalizeFirst(word) else word
            val key = formatted.lowercase()
            val prev = candidates[formatted]
            if (prev == null || score > prev) {
                // Ensure case-insensitive dedup
                val existingKey = candidates.keys.firstOrNull { it.equals(formatted, ignoreCase = true) }
                if (existingKey != null) {
                    if (score > (candidates[existingKey] ?: -1e9f)) {
                        candidates.remove(existingKey)
                        candidates[formatted] = score
                    }
                } else {
                    candidates[formatted] = score
                }
            }
        }

        if (language == Language.RU) {
            collectNextWordsForLang(
                lex = ruLexicon,
                lmState = ruLmState,
                langCode = BinaryLexicon.LANG_RU,
                recentWords = recentWords,
                priorBias = 0f,
                sink = ::addCand,
            )
        } else {
            val etPrior = detectEstonianContextScore(recentWords)
            if (etPrior >= 0.65f) {
                collectNextWordsForLang(
                    lex = etLexicon,
                    lmState = etLmState,
                    langCode = BinaryLexicon.LANG_ET,
                    recentWords = recentWords,
                    priorBias = 1.6f,
                    sink = ::addCand,
                )
                collectNextWordsForLang(
                    lex = enLexicon,
                    lmState = enLmState,
                    langCode = BinaryLexicon.LANG_EN,
                    recentWords = recentWords,
                    priorBias = -1.5f,
                    sink = ::addCand,
                )
            } else {
                collectNextWordsForLang(
                    lex = enLexicon,
                    lmState = enLmState,
                    langCode = BinaryLexicon.LANG_EN,
                    recentWords = recentWords,
                    priorBias = 0f,
                    sink = ::addCand,
                )
            }
        }

        val top3 = candidates.entries
            .sortedByDescending { it.value }
            .take(3)
            .map {
                SuggestionCandidate(
                    text = it.key,
                    score = it.value,
                    langCode = if (language == Language.RU) BinaryLexicon.LANG_RU else BinaryLexicon.LANG_EN,
                )
            }

        return arrangeYandexSlots(top3, autoCommit = null, literalTyped = null)
    }

    /**
     * Evaluates active in-word typing (`taps` / `typedWord`) and produces Yandex-style 1–3 slots:
     * - Zero raw-prefix echo during normal typing (`willAutoCorrect == false`)
     * - Center Sapphire pill + left `«typed»` escape chip when `willAutoCorrect == true`
     */
    fun evaluateComposing(
        language: Language,
        typedWord: String,
        taps: List<SpatialTouchModel.TapSample>,
        recentWords: List<String>,
        autoCorrectEnabled: Boolean,
        restoreRussianYoEnabled: Boolean,
        suppressedAutocorrectWord: String? = null,
    ): SuggestionEvaluation {
        if (typedWord.isEmpty()) return SuggestionEvaluation.EMPTY

        val hasDigits = typedWord.any { it.isDigit() }
        if (hasDigits) return SuggestionEvaluation.EMPTY

        val casing = detectCasingStyle(typedWord)
        val isMixedCamelCase = typedWord.length >= 3 &&
            casing == CasingStyle.LOWER &&
            typedWord.drop(1).any { it.isUpperCase() }

        syncContext(language, recentWords, computeNextWordTop = false)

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
            val etContext = detectEstonianContextScore(recentWords)
            val enLex = enLexicon
            val etLex = etLexicon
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
                    out = rawCandidates,
                )
            }
        }

        // Also include personal dictionary prefix matches
        val primaryLangCode = if (language == Language.RU) BinaryLexicon.LANG_RU else BinaryLexicon.LANG_EN
        val normPrefix = PersonalDictionary.normalize(typedWord, primaryLangCode)
        for (lw in personalDictionary.matchingPrefixWords(normPrefix, primaryLangCode, maxResults = 3)) {
            val tailLen = (lw.normalizedKey.length - normPrefix.length).coerceAtLeast(0)
            rawCandidates.add(
                ScoredWord(
                    display = applyCasing(lw.display, casing, isProperNoun = lw.display[0].isUpperCase()),
                    score = -2.2f - tailLen * 0.25f,
                    editCost = 0f,
                    editOps = 0,
                    isPrefixCompletion = tailLen > 0,
                    isExactFoldMatch = tailLen == 0,
                    isUnambiguousFold = false,
                    isProperNoun = lw.display[0].isUpperCase(),
                    langCode = primaryLangCode,
                ),
            )
        }

        if (rawCandidates.isEmpty()) return SuggestionEvaluation.EMPTY

        // Deduplicate by formatted display string (keeping highest score)
        val dedupMap = LinkedHashMap<String, ScoredWord>()
        val formattedList = rawCandidates.map { sw ->
            val disp = applyCasing(sw.display, casing, sw.isProperNoun)
            sw.copy(display = disp)
        }.sortedByDescending { it.score }

        for (sw in formattedList) {
            val key = sw.display
            val existing = dedupMap[key]
            if (existing == null || sw.score > existing.score) {
                dedupMap[key] = sw
            }
        }
        val ranked = dedupMap.values.sortedByDescending { it.score }
        if (ranked.isEmpty()) return SuggestionEvaluation.EMPTY

        // Check whether the user's exact typed string is ALREADY a valid known word
        val isWhitelisted = personalDictionary.isWhitelisted(typedWord, primaryLangCode) ||
            (language == Language.EN && personalDictionary.isWhitelisted(typedWord, BinaryLexicon.LANG_ET))

        val exactEnId = if (language == Language.EN) enLexicon?.findExactSurfaceWordId(typedWord) ?: -1 else -1
        val exactEtId = if (language == Language.EN) etLexicon?.findExactSurfaceWordId(typedWord) ?: -1 else -1
        val exactRuId = if (language == Language.RU) ruLexicon?.findExactSurfaceWordId(typedWord) ?: -1 else -1

        val etContext = if (language == Language.EN) detectEstonianContextScore(recentWords) else 0f

        val top = ranked[0]
        val secondScore = ranked.getOrNull(1)?.score ?: (top.score - 5f)

        // Decide conservatively & intelligently whether Space should auto-correct to `top`
        val shouldAutoCorrect = run {
            if (!autoCorrectEnabled || isWhitelisted || isMixedCamelCase) return@run false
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

            // 2. Unambiguous diacritic / apostrophe / 'ё' restoration (0 letter edits, e.g. aitah -> aitäh, oismae -> Õismäe, еще -> ещё, dont -> don't)
            if (top.isExactFoldMatch && top.editOps == 0 && !top.isPrefixCompletion) {
                if (language == Language.RU) {
                    if (!restoreRussianYoEnabled && top.display.lowercase().replace('ё', 'е') == typedWord.lowercase()) {
                        return@run false
                    }
                    if (exactRuId >= 0) {
                        // Typed form itself exists (e.g. 'все' vs 'всё') -> only auto-switch on overwhelming LM margin
                        val typedCand = ranked.firstOrNull { it.display.equals(typedWord, ignoreCase = true) }
                        return@run typedCand != null && (top.score - typedCand.score) >= 3.4f
                    }
                    return@run top.isUnambiguousFold
                } else {
                    // EN + ET bilingual layout:
                    // Never hijack a valid English word ('too' -> 'töö', 'room' -> 'rõõm') unless sentence is clearly Estonian!
                    if (exactEnId >= 0 && top.langCode == BinaryLexicon.LANG_ET) {
                        if (etContext < 0.65f) return@run false
                        val enCand = ranked.firstOrNull {
                            it.langCode == BinaryLexicon.LANG_EN && it.display.equals(typedWord, ignoreCase = true)
                        }
                        return@run enCand == null || (top.score - enCand.score) >= 1.6f
                    }
                    // Intra-Estonian ambiguity ('oli' vs 'õli')
                    if (exactEtId >= 0 && top.langCode == BinaryLexicon.LANG_ET && !top.isUnambiguousFold) {
                        val plainCand = ranked.firstOrNull { it.display.equals(typedWord, ignoreCase = true) }
                        return@run plainCand != null && (top.score - plainCand.score) >= 3.4f
                    }
                    return@run top.isUnambiguousFold || (exactEnId < 0 && exactEtId < 0)
                }
            }

        // 3. Typo correction (editOps >= 1): only when typed word is NOT already a valid word or valid common prefix!
            if (typedWord.length < 3) return@run false
            val typedIsValidWord = when (language) {
                Language.RU -> exactRuId >= 0
                Language.EN -> exactEnId >= 0 || (etContext >= 0.5f && exactEtId >= 0)
            }
            if (typedIsValidWord) {
                // Only override a valid word if context + touch margin is overwhelming (e.g. 'вава' -> 'баба' after 'дед да')
                val typedCand = ranked.firstOrNull { it.display.equals(typedWord, ignoreCase = true) }
                val margin = if (typedCand != null) top.score - typedCand.score else 0f
                return@run !top.isPrefixCompletion && top.editOps == 1 && margin >= 3.8f
            }

            // Never truncate/corrupt a valid unfinished exact prefix (e.g. "keyb" of "keyboard") into a fuzzy neighbor ("key")!
            val bestExactCompletion = ranked.firstOrNull { it.editOps == 0 && it.isPrefixCompletion }
            if (bestExactCompletion != null) {
                if (top.display.length <= typedWord.length || (top.score - bestExactCompletion.score) < 2.4f) {
                    return@run false
                }
            }

            // Do not auto-expand a short valid prefix into a much longer word on Space ('клав' + Space should stay 'клав' unless it's a typo of a same-length word!)
            if (top.isPrefixCompletion && top.editOps == 0) return@run false
            val lenDiff = abs(top.display.length - typedWord.length)
            if (lenDiff > 2) return@run false

            val confidenceMargin = top.score - secondScore
            top.editCost <= 3.6f && top.score >= -11.8f && (confidenceMargin >= 0.45f || top.score >= -7.8f)
        }

        if (shouldAutoCorrect) {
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

        // Normal typing (no forced Space replacement):
        // STRICT RULE: NEVER echo the raw unfinished typed string in any slot!
        val visibleWords = ranked
            .filter { it.display != typedWord }
            .take(3)
            .map { SuggestionCandidate(text = it.display, score = it.score, langCode = it.langCode) }

        return arrangeYandexSlots(visibleWords, autoCommit = null, literalTyped = null)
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
        return arrangeYandexSlots(combined.take(3), autoCommit = null, literalTyped = null)
    }

    private fun collectNextWordsForLang(
        lex: BinaryLexicon?,
        lmState: QuantizedMiniLm.SessionState?,
        langCode: Int,
        recentWords: List<String>,
        priorBias: Float,
        sink: (String, Float) -> Unit,
    ) {
        val lastWord = recentWords.lastOrNull() ?: return
        // 1. Personal user bigrams get highest priority
        for ((nextW, cnt) in personalDictionary.nextWordsAfter(lastWord, langCode, maxResults = 3)) {
            sink(nextW, 1.5f + min(3.0f, cnt * 0.4f) + priorBias)
        }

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
                val lmBoost = if (lmState != null && wid < (lmState.topWordIds.size * 2048)) {
                    // Mix trigram conditional logProb with neural context
                    probsBuf[i] * 0.85f + 1.85f
                } else {
                    probsBuf[i] + 1.6f
                }
                sink(lex.word(wid), lmBoost + priorBias)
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
                    var sc = lmState.topLogProbs[i] + 0.45f + priorBias
                    if (prev2Id >= 0 && prev1Id >= 0) {
                        val tp = lex.trigramPhraseLogProb(prev2Id, prev1Id, wid)
                        if (!tp.isNaN()) sc = max(sc, tp + 2.1f + priorBias)
                    } else if (prev1Id >= 0) {
                        val bg = lex.bigramLogProb(prev1Id, wid)
                        if (!bg.isNaN()) sc = max(sc, (sc + bg) * 0.55f + 0.8f + priorBias)
                    }
                    sink(lex.word(wid), sc)
                }
            }
        }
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
        out: MutableList<ScoredWord>,
    ) {
        val syms = lex.normalizeToSymbols(typedWord)
        if (syms.isEmpty()) return
        val L = syms.size

        // Build per-position spatial substitution cost matrix [L][alphabetLen]
        val symCosts = Array(L) { idx ->
            val tap = taps.getOrNull(idx)
                ?: SpatialTouchModel.TapSample(typedWord[min(idx, typedWord.lastIndex)], false, -1f, -1f)
            spatial.computeSymbolCosts(tap, lex)
        }

        val prev1Id = recentWords.lastOrNull()?.let { lex.findWordId(it) } ?: -1
        val prev2Id = if (recentWords.size >= 2) lex.findWordId(recentWords[recentWords.size - 2]) else -1

        fun contextScoreFor(wid: Int): Float {
            val unigram = lex.wordLogProb(wid)
            var best = unigram
            if (lm != null && lmState != null && recentWords.isNotEmpty()) {
                val neural = lm.scoreWord(lmState, wid)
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

        val evaluatedIds = HashMap<Int, ScoredWord>(48)

        fun recordCandidate(
            wid: Int,
            editCost: Float,
            editOps: Int,
            matchedPrefixLen: Int,
        ) {
            val disp = lex.word(wid)
            val wSyms = lex.normalizeToSymbols(disp)
            val tailChars = (wSyms.size - matchedPrefixLen).coerceAtLeast(0)
            val isCompletion = tailChars > 0
            val isExactFold = editOps == 0 && !isCompletion

            // Strictly monotonic completion tail penalty (tailChars == 0 always beats tailChars > 0),
            // paired with a zero-edit coherence bonus so exact prefixes ("keyb" -> "keyboard") beat 1-edit truncations ("key")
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

            // Slight bonus if user explicitly typed a diacritic / 'ё' / apostrophe that matches `disp`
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

            val totalScore = contextScoreFor(wid) - editCost - tailPenalty + zeroEditBonus + surfaceBonus
            val prev = evaluatedIds[wid]
            if (prev == null || totalScore > prev.score) {
                evaluatedIds[wid] = ScoredWord(
                    display = disp,
                    score = totalScore,
                    editCost = editCost,
                    editOps = editOps,
                    isPrefixCompletion = isCompletion,
                    isExactFoldMatch = isExactFold,
                    isUnambiguousFold = lex.isUnambiguousFold(wid),
                    isProperNoun = lex.isProperNoun(wid),
                    langCode = lex.langCode,
                )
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
            val compBuf = IntArray(10)
            val nComp = lex.collectTopCompletions(exactNode, 10, compBuf)
            for (i in 0 until nComp) {
                recordCandidate(compBuf[i], editCost = 0f, editOps = 0, matchedPrefixLen = L)
            }
        }

        // 2. Full-word Spatial Damerau-Levenshtein Fuzzy Trie Walk (NO sacred first letter!)
        if (L >= 2) {
            val maxEdits = if (L >= 5) 2 else 1
            val maxCostBudget = if (L >= 6) 4.4f else 3.4f
            val initRow = FloatArray(L + 1) { j -> j * DELETION_COST }
            val initOps = IntArray(L + 1) { j -> j }
            fuzzyWalkTrie(
                lex = lex,
                nodeId = 0,
                depth = 0,
                prevSym = -1,
                prevParentRow = null,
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
        if (L >= 5) {
            val rescueBuf = IntArray(28)
            val nRescued = lex.rescueByTailTrigrams(syms, 28, rescueBuf)
            for (i in 0 until nRescued) {
                val wid = rescueBuf[i]
                if (evaluatedIds.containsKey(wid)) continue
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
    }

    private fun fuzzyWalkTrie(
        lex: BinaryLexicon,
        nodeId: Int,
        depth: Int,
        prevSym: Int,
        prevParentRow: FloatArray?,
        parentRow: FloatArray,
        parentOps: IntArray,
        syms: IntArray,
        symCosts: Array<FloatArray>,
        maxEdits: Int,
        maxCostBudget: Float,
        onCandidate: (wid: Int, editCost: Float, editOps: Int, matchedPrefixLen: Int) -> Unit,
    ) {
        val L = syms.size
        if (depth > L + 2) return

        val eStart = lex.nodeEdgeStart(nodeId)
        val eCount = lex.nodeEdgeCount(nodeId)

        for (e in 0 until eCount) {
            val sym = lex.edgeSymbol(eStart + e)
            val child = lex.edgeChild(eStart + e)
            val curDepth = depth + 1

            val curRow = FloatArray(L + 1)
            val curOps = IntArray(L + 1)
            curRow[0] = curDepth * INSERTION_COST
            curOps[0] = curDepth

            var rowMinCost = curRow[0]
            var rowMinOps = curOps[0]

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
                if (j >= 2 && prevParentRow != null && prevSym >= 0 &&
                    syms[j - 1] == prevSym && syms[j - 2] == sym
                ) {
                    val transCost = prevParentRow[j - 2] + TRANSPOSITION_COST
                    val transOp = min(maxEdits, (if (j - 2 == 0) 0 else parentOps[j - 2]) + 1)
                    if (transCost < bestCost) {
                        bestCost = transCost
                        bestOp = transOp
                    }
                }

                curRow[j] = bestCost
                curOps[j] = bestOp
                if (bestCost < rowMinCost) rowMinCost = bestCost
                if (bestOp < rowMinOps) rowMinOps = bestOp
            }

            if (rowMinCost > maxCostBudget || rowMinOps > maxEdits) continue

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
                    val compBuf = IntArray(10)
                    val nComp = lex.collectTopCompletions(child, 10, compBuf)
                    for (c in 0 until nComp) {
                        onCandidate(compBuf[c], fullCost, fullOps, curDepth)
                    }
                }
            }

            fuzzyWalkTrie(
                lex = lex,
                nodeId = child,
                depth = curDepth,
                prevSym = sym,
                prevParentRow = parentRow,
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
        return etEvidence.coerceIn(0f, 1.5f)
    }

    companion object {
        private const val INSERTION_COST = 1.85f
        private const val DELETION_COST = 1.95f
        private const val TRANSPOSITION_COST = 1.05f

        /**
         * Orders 1–3 candidates in Yandex Keyboard's center-out layout:
         * - 1 candidate:  `[ 1st ]`, `centerIndex = 0`
         * - 2 candidates: `[ 2nd, 1st ]`, `centerIndex = 1`
         * - 3 candidates: `[ 2nd, 1st, 3rd ]`, `centerIndex = 1`
         */
        fun arrangeYandexSlots(
            rankedTop: List<SuggestionCandidate>,
            autoCommit: SuggestionCandidate?,
            literalTyped: SuggestionCandidate?,
        ): SuggestionEvaluation {
            if (literalTyped != null && autoCommit != null) {
                val third = rankedTop.firstOrNull { it.text != autoCommit.text }
                val slots = if (third != null) {
                    listOf(literalTyped, autoCommit, third)
                } else {
                    listOf(literalTyped, autoCommit)
                }
                return SuggestionEvaluation(slots, centerIndex = 1, autoCommitCandidate = autoCommit)
            }
            return when (rankedTop.size) {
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
        }

        fun detectCasingStyle(typed: String): CasingStyle {
            if (typed.isEmpty()) return CasingStyle.LOWER
            val letters = typed.filter { it.isLetter() }
            if (letters.isEmpty()) return CasingStyle.LOWER
            if (letters.length >= 2 && letters.all { it.isUpperCase() }) return CasingStyle.ALL_CAPS
            if (typed[0].isUpperCase()) return CasingStyle.INITIAL_CAP
            return CasingStyle.LOWER
        }

        fun applyCasing(word: String, style: CasingStyle, isProperNoun: Boolean): String {
            if (word.isEmpty()) return word
            return when (style) {
                CasingStyle.ALL_CAPS -> word.uppercase(Locale.ROOT)
                CasingStyle.INITIAL_CAP -> capitalizeFirst(word)
                CasingStyle.LOWER -> if (isProperNoun) word else word
            }
        }

        fun capitalizeFirst(s: String): String {
            if (s.isEmpty() || s[0].isUpperCase()) return s
            return s[0].uppercaseChar() + s.substring(1)
        }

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
