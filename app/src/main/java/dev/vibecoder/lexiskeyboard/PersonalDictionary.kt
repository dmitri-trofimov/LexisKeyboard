package dev.vibecoder.lexiskeyboard

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/**
 * On-device personal dictionary and user bigram memory.
 *
 * Words explicitly kept via the `«word»` chip, typed repeatedly, or managed in Settings are stored
 * in Credential-Encrypted storage so Lexis Keyboard preserves personal names, slang, technical
 * terms, and local Estonian addresses.
 */
class PersonalDictionary(
    private var backingPrefs: SharedPreferences? = null,
    // Background persistence runs on a single daemon executor unless overridden in deterministic tests.
    private val persistRunner: (Runnable) -> Unit = persistExecutor::execute,
) {
    data class LearnedWord(
        val display: String,
        val normalizedKey: String,
        val langCode: Int,
        val count: Int,
    )

    enum class ChangeSource {
        TYPING,
        EDITOR,
    }

    enum class WordValidationError {
        TOO_SHORT,
        TOO_LONG,
        HAS_WHITESPACE,
        HAS_DIGITS,
        INVALID_CHARS,
        MIXED_SCRIPT,
    }

    private val wordsByLang = Array(3) { LinkedHashMap<String, LearnedWord>() }
    private val stagingByLang = Array(3) { LinkedHashMap<String, String>() }
    private val bigramsByLang = Array(3) { LinkedHashMap<String, LinkedHashMap<String, Int>>() }
    private val persistScheduled = AtomicBoolean(false)
    private val listeners = CopyOnWriteArrayList<(ChangeSource) -> Unit>()
    @Volatile
    private var clearGeneration: Int = 0

    init {
        loadFromPrefs()
    }

    fun addListener(listener: (ChangeSource) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: (ChangeSource) -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners(source: ChangeSource) {
        for (listener in listeners) {
            listener(source)
        }
    }

    fun learnWord(word: String, langCode: Int, increment: Int = 2) {
        val changed = synchronized(this) {
            val clean = word.trim()
            if (clean.length < MIN_WORD_LEN || clean.length > MAX_WORD_LEN || langCode !in 0..2) return@synchronized false
            if (clean.any { it.isWhitespace() || it.isDigit() }) return@synchronized false
            val effectiveLang = if (langCode == BinaryLexicon.LANG_EN &&
                clean.any { it.lowercaseChar() in "äöõüšž" }
            ) {
                BinaryLexicon.LANG_ET
            } else {
                langCode
            }
            val norm = normalize(clean, effectiveLang)
            if (norm.isEmpty()) return@synchronized false

            val key = clean.lowercase(Locale.ROOT)
            var existingCount = 0
            if (effectiveLang != BinaryLexicon.LANG_RU) {
                val sibling = if (effectiveLang == BinaryLexicon.LANG_EN) BinaryLexicon.LANG_ET else BinaryLexicon.LANG_EN
                wordsByLang[sibling].remove(key)?.let { existingCount = maxOf(existingCount, it.count) }
                stagingByLang[sibling].remove(key)
            }
            stagingByLang[effectiveLang].remove(key)
            val map = wordsByLang[effectiveLang]
            val existing = map.remove(key)
            if (existing != null) {
                existingCount = maxOf(existingCount, existing.count)
            }
            val updated = if (existingCount > 0) {
                LearnedWord(
                    display = clean,
                    normalizedKey = norm,
                    langCode = effectiveLang,
                    count = (existingCount + increment).coerceAtMost(MAX_WORD_COUNT),
                )
            } else {
                evictIfFullLocked(map)
                LearnedWord(display = clean, normalizedKey = norm, langCode = effectiveLang, count = increment)
            }
            map[key] = updated
            persistToPrefs()
            true
        }
        if (changed) notifyListeners(ChangeSource.TYPING)
    }

    /**
     * Validates and inserts/updates a word directly from the Personal Dictionary editor, bypassing
     * staging and deduplicating case-insensitively across Latin (`EN`/`ET`) or Cyrillic (`RU`).
     */
    fun addOrUpdateWord(rawWord: String): LearnedWord? {
        val saved = synchronized(this) {
            val clean = rawWord.trim()
            if (validateWord(clean) != null) return@synchronized null
            val targetLang = inferLangCode(clean)
            val norm = normalize(clean, targetLang)
            if (norm.length < MIN_WORD_LEN) return@synchronized null

            val key = clean.lowercase(Locale.ROOT)
            var existingCount = 0
            if (targetLang != BinaryLexicon.LANG_RU) {
                wordsByLang[BinaryLexicon.LANG_EN].remove(key)?.let { existingCount = maxOf(existingCount, it.count) }
                wordsByLang[BinaryLexicon.LANG_ET].remove(key)?.let { existingCount = maxOf(existingCount, it.count) }
                stagingByLang[BinaryLexicon.LANG_EN].remove(key)
                stagingByLang[BinaryLexicon.LANG_ET].remove(key)
            } else {
                wordsByLang[BinaryLexicon.LANG_RU].remove(key)?.let { existingCount = maxOf(existingCount, it.count) }
                stagingByLang[BinaryLexicon.LANG_RU].remove(key)
            }

            val map = wordsByLang[targetLang]
            if (existingCount == 0) {
                evictIfFullLocked(map)
            }
            val entry = LearnedWord(
                display = clean,
                normalizedKey = norm,
                langCode = targetLang,
                count = maxOf(existingCount, DEFAULT_MANUAL_COUNT).coerceAtMost(MAX_WORD_COUNT),
            )
            map[key] = entry
            persistToPrefs()
            entry
        }
        if (saved != null) notifyListeners(ChangeSource.EDITOR)
        return saved
    }

    /**
     * Edits an existing dictionary entry, handling script/diacritic bucket changes, merging with
     * any existing target entry, and purging or updating staging/bigram references cleanly.
     */
    fun updateWord(oldDisplay: String, oldLangCode: Int, newRawWord: String): LearnedWord? {
        val updated = synchronized(this) {
            if (oldLangCode !in 0..2) return@synchronized null
            val newClean = newRawWord.trim()
            if (validateWord(newClean) != null) return@synchronized null
            val newLang = inferLangCode(newClean)
            val newNorm = normalize(newClean, newLang)
            if (newNorm.length < MIN_WORD_LEN) return@synchronized null

            val oldKey = oldDisplay.trim().lowercase(Locale.ROOT)
            val oldEntry = wordsByLang[oldLangCode][oldKey] ?: return@synchronized null
            if (oldEntry.display == newClean && oldLangCode == newLang) {
                return@synchronized oldEntry
            }

            wordsByLang[oldLangCode].remove(oldKey)
            val sameIgnoreCase = newClean.equals(oldEntry.display, ignoreCase = true)
            if (sameIgnoreCase) {
                retargetBigramDisplayLocked(oldEntry.display, newClean)
                for (lang in 0..2) stagingByLang[lang].remove(oldKey)
            } else {
                purgeFromStagingAndBigramsLocked(oldEntry.display)
            }

            val newKey = newClean.lowercase(Locale.ROOT)
            var mergedCount = oldEntry.count
            if (newLang != BinaryLexicon.LANG_RU) {
                wordsByLang[BinaryLexicon.LANG_EN].remove(newKey)?.let { mergedCount = maxOf(mergedCount, it.count) }
                wordsByLang[BinaryLexicon.LANG_ET].remove(newKey)?.let { mergedCount = maxOf(mergedCount, it.count) }
                stagingByLang[BinaryLexicon.LANG_EN].remove(newKey)
                stagingByLang[BinaryLexicon.LANG_ET].remove(newKey)
            } else {
                wordsByLang[BinaryLexicon.LANG_RU].remove(newKey)?.let { mergedCount = maxOf(mergedCount, it.count) }
                stagingByLang[BinaryLexicon.LANG_RU].remove(newKey)
            }

            val map = wordsByLang[newLang]
            evictIfFullLocked(map)
            val entry = LearnedWord(
                display = newClean,
                normalizedKey = newNorm,
                langCode = newLang,
                count = maxOf(mergedCount, DEFAULT_MANUAL_COUNT).coerceAtMost(MAX_WORD_COUNT),
            )
            map[newKey] = entry
            persistToPrefs()
            entry
        }
        if (updated != null) notifyListeners(ChangeSource.EDITOR)
        return updated
    }

    /**
     * Deletes a learned word and purges any matching staging candidates and personal bigrams so
     * deleted typos cannot reappear in next-word predictions or promote on a single subsequent tap.
     */
    fun removeWord(display: String, langCode: Int): LearnedWord? {
        val removed = synchronized(this) {
            if (langCode !in 0..2) return@synchronized null
            val key = display.trim().lowercase(Locale.ROOT)
            val existing = wordsByLang[langCode].remove(key) ?: return@synchronized null
            purgeFromStagingAndBigramsLocked(existing.display)
            persistToPrefs()
            existing
        }
        if (removed != null) notifyListeners(ChangeSource.EDITOR)
        return removed
    }

    /**
     * Restores a previously deleted word (e.g. from Snackbar Undo) with its accumulated count.
     */
    fun restoreWord(word: LearnedWord): Boolean {
        val restored = synchronized(this) {
            val clean = word.display.trim()
            if (word.langCode !in 0..2 || clean.length < MIN_WORD_LEN || clean.length > MAX_WORD_LEN) {
                return@synchronized false
            }
            if (clean.any { it.isWhitespace() || it.isDigit() }) return@synchronized false
            val norm = normalize(clean, word.langCode)
            if (norm.isEmpty()) return@synchronized false
            val key = clean.lowercase(Locale.ROOT)
            val map = wordsByLang[word.langCode]
            if (map.containsKey(key)) return@synchronized false
            if (word.langCode != BinaryLexicon.LANG_RU) {
                val sibling = if (word.langCode == BinaryLexicon.LANG_EN) BinaryLexicon.LANG_ET else BinaryLexicon.LANG_EN
                if (wordsByLang[sibling].containsKey(key)) return@synchronized false
            }
            evictIfFullLocked(map)
            map[key] = word.copy(
                display = clean,
                normalizedKey = norm,
                count = word.count.coerceIn(1, MAX_WORD_COUNT),
            )
            stagingByLang[word.langCode].remove(key)
            persistToPrefs()
            true
        }
        if (restored) notifyListeners(ChangeSource.EDITOR)
        return restored
    }

    @Synchronized
    fun recordBigram(prevWord: String, nextWord: String, langCode: Int) {
        if (langCode !in 0..2) return
        val p = prevWord.trim().lowercase(Locale.ROOT)
        val n = nextWord.trim()
        if (p.isEmpty() || n.isEmpty() || p.length > 36 || n.length > 36) return
        if (n.any { it.isDigit() }) return

        val outer = bigramsByLang[langCode]
        val inner = outer.remove(p) ?: LinkedHashMap()
        if (outer.size >= MAX_BIGRAM_CONTEXTS_PER_LANG) {
            outer.keys.firstOrNull()?.let { outer.remove(it) }
        }
        val prevCnt = inner.remove(n) ?: 0
        if (inner.size >= 8) {
            inner.keys.firstOrNull()?.let { inner.remove(it) }
        }
        inner[n] = (prevCnt + 1).coerceAtMost(5_000)
        outer[p] = inner
        if ((prevCnt + 1) % 2 == 1) {
            persistToPrefs()
        }
    }

    /**
     * Observes a cleanly committed out-of-vocabulary word:
     * - 1st occurrence enters the bounded staging buffer (so one-off typos never pollute dictionary).
     * - 2nd occurrence automatically promotes the word into [wordsByLang].
     * Returns `true` if the word is now learned/whitelisted in the personal dictionary.
     */
    fun observeUnconfirmedOovWord(word: String, langCode: Int): Boolean {
        val clean = word.trim()
        if (clean.length < 3 || clean.length > MAX_WORD_LEN || langCode !in 0..2) return false
        if (clean.any { it.isWhitespace() || it.isDigit() }) return false
        val norm = normalize(clean, langCode)
        if (norm.length < 3) return false

        val key = clean.lowercase(Locale.ROOT)
        var shouldLearnIncrement = 0
        synchronized(this) {
            if (wordsByLang[langCode].containsKey(key)) {
                shouldLearnIncrement = 1
                return@synchronized
            }
            val stage = stagingByLang[langCode]
            if (stage.remove(key) != null) {
                shouldLearnIncrement = 2
                return@synchronized
            }
            while (stage.size >= MAX_STAGING_PER_LANG) {
                val eldest = stage.keys.firstOrNull() ?: break
                stage.remove(eldest)
            }
            stage[key] = clean
            persistToPrefs()
        }
        if (shouldLearnIncrement > 0) {
            learnWord(clean, langCode, increment = shouldLearnIncrement)
            return true
        }
        return false
    }

    @Synchronized
    fun isStagedCandidate(word: String, langCode: Int): Boolean {
        if (langCode !in 0..2) return false
        return stagingByLang[langCode].containsKey(word.trim().lowercase(Locale.ROOT))
    }

    @Synchronized
    fun isWhitelisted(word: String, langCode: Int): Boolean {
        if (langCode !in 0..2) return false
        return wordsByLang[langCode].containsKey(word.lowercase(Locale.ROOT))
    }

    @Synchronized
    fun findWord(word: String, langCode: Int): LearnedWord? {
        if (langCode !in 0..2) return null
        return wordsByLang[langCode][word.lowercase(Locale.ROOT)]
    }

    @Synchronized
    fun matchingPrefixWords(prefixNorm: String, langCode: Int, maxResults: Int = 4): List<LearnedWord> {
        if (prefixNorm.isEmpty() || langCode !in 0..2) return emptyList()
        val out = ArrayList<LearnedWord>()
        for (lw in wordsByLang[langCode].values) {
            if (lw.normalizedKey.startsWith(prefixNorm)) {
                out.add(lw)
            }
        }
        out.sortWith(
            compareByDescending<LearnedWord> { it.normalizedKey == prefixNorm }
                .thenByDescending { it.count },
        )
        return if (out.size <= maxResults) out else out.subList(0, maxResults)
    }

    @Synchronized
    fun nextWordsAfter(prevWord: String, langCode: Int, maxResults: Int = 3): List<Pair<String, Int>> {
        if (langCode !in 0..2) return emptyList()
        val inner = bigramsByLang[langCode][prevWord.trim().lowercase(Locale.ROOT)] ?: return emptyList()
        return inner.entries
            .sortedByDescending { it.value }
            .take(maxResults)
            .map { it.key to it.value }
    }

    /**
     * Returns all confirmed personal dictionary words sorted deterministically in alphabetical
     * order (Latin `A–Z` before Cyrillic `А–Я`, locale-independent folded primary key).
     */
    @Synchronized
    fun allLearnedWords(): List<LearnedWord> {
        val total = wordsByLang.sumOf { it.size }
        if (total == 0) return emptyList()
        val out = ArrayList<LearnedWord>(total)
        for (map in wordsByLang) {
            out.addAll(map.values)
        }
        out.sortWith(ALPHABETICAL_COMPARATOR)
        return out
    }

    @Synchronized
    fun totalLearnedWords(): Int = wordsByLang.sumOf { it.size }

    fun attachBackingPrefs(prefs: SharedPreferences): Boolean {
        val attached = synchronized(this) {
            if (backingPrefs != null) return@synchronized false
            clearGeneration++
            persistScheduled.set(false)
            for (m in wordsByLang) m.clear()
            for (s in stagingByLang) s.clear()
            for (b in bigramsByLang) b.clear()
            backingPrefs = prefs
            loadFromPrefs()
            true
        }
        if (attached) notifyListeners(ChangeSource.EDITOR)
        return attached
    }

    fun attachToContext(context: Context): Boolean {
        if (!KeyboardSettings.isUserUnlocked(context)) return false
        val prefs = runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull() ?: return false
        return attachBackingPrefs(prefs)
    }

    fun clearAll() {
        synchronized(this) {
            clearGeneration++
            persistScheduled.set(false)
            for (m in wordsByLang) m.clear()
            for (s in stagingByLang) s.clear()
            for (b in bigramsByLang) b.clear()
            backingPrefs?.edit {
                remove(KEY_LEARNED_WORDS_JSON)
                remove(KEY_STAGING_WORDS_JSON)
                remove(KEY_PERSONAL_BIGRAMS_JSON)
            }
        }
        notifyListeners(ChangeSource.EDITOR)
    }

    private fun evictIfFullLocked(map: LinkedHashMap<String, LearnedWord>) {
        while (map.size >= MAX_WORDS_PER_LANG) {
            val eldestKey = map.keys.firstOrNull() ?: break
            map.remove(eldestKey)
        }
    }

    private fun purgeFromStagingAndBigramsLocked(word: String) {
        val key = word.trim().lowercase(Locale.ROOT)
        if (key.isEmpty()) return
        for (lang in 0..2) {
            stagingByLang[lang].remove(key)
            val outer = bigramsByLang[lang]
            outer.remove(key)
            val outerIt = outer.entries.iterator()
            while (outerIt.hasNext()) {
                val inner = outerIt.next().value
                val innerIt = inner.entries.iterator()
                while (innerIt.hasNext()) {
                    if (innerIt.next().key.equals(key, ignoreCase = true)) {
                        innerIt.remove()
                    }
                }
                if (inner.isEmpty()) {
                    outerIt.remove()
                }
            }
        }
    }

    private fun retargetBigramDisplayLocked(oldDisplay: String, newDisplay: String) {
        if (oldDisplay == newDisplay) return
        for (lang in 0..2) {
            for (inner in bigramsByLang[lang].values) {
                var matchedCount = 0
                val it = inner.entries.iterator()
                while (it.hasNext()) {
                    val entry = it.next()
                    if (entry.key.equals(oldDisplay, ignoreCase = true)) {
                        matchedCount += entry.value
                        it.remove()
                    }
                }
                if (matchedCount > 0) {
                    inner[newDisplay] = matchedCount.coerceAtMost(5_000)
                }
            }
        }
    }

    private fun loadFromPrefs() {
        val prefs = backingPrefs ?: return
        runCatching {
            val rawWords = prefs.getString(KEY_LEARNED_WORDS_JSON, null)
            if (!rawWords.isNullOrBlank()) {
                val arr = JSONArray(rawWords)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val disp = obj.optString("w", "")
                    val lang = obj.optInt("l", 0)
                    val cnt = obj.optInt("c", 1)
                    if (disp.isNotEmpty() && lang in 0..2) {
                        val effectiveLang = if (lang == BinaryLexicon.LANG_EN &&
                            disp.any { it.lowercaseChar() in "äöõüšž" }
                        ) {
                            BinaryLexicon.LANG_ET
                        } else {
                            lang
                        }
                        wordsByLang[effectiveLang][disp.lowercase(Locale.ROOT)] = LearnedWord(
                            display = disp,
                            normalizedKey = normalize(disp, effectiveLang),
                            langCode = effectiveLang,
                            count = cnt,
                        )
                    }
                }
            }
        }
        runCatching {
            val rawStage = prefs.getString(KEY_STAGING_WORDS_JSON, null)
            if (!rawStage.isNullOrBlank()) {
                val arr = JSONArray(rawStage)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val disp = obj.optString("w", "")
                    val lang = obj.optInt("l", 0)
                    if (disp.isNotEmpty() && lang in 0..2) {
                        stagingByLang[lang][disp.lowercase(Locale.ROOT)] = disp
                    }
                }
            }
        }
        runCatching {
            val rawBg = prefs.getString(KEY_PERSONAL_BIGRAMS_JSON, null)
            if (!rawBg.isNullOrBlank()) {
                val arr = JSONArray(rawBg)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val lang = obj.optInt("l", 0)
                    val prev = obj.optString("p", "")
                    val next = obj.optString("n", "")
                    val cnt = obj.optInt("c", 1)
                    if (lang in 0..2 && prev.isNotEmpty() && next.isNotEmpty()) {
                        val inner = bigramsByLang[lang].getOrPut(prev) { LinkedHashMap() }
                        inner[next] = cnt
                    }
                }
            }
        }
    }

    private data class PersistSnapshot(
        val generation: Int,
        val words: List<LearnedWord>,
        val staging: List<Pair<Int, String>>,
        val bigrams: List<Triple<Int, String, List<Pair<String, Int>>>>,
    )

    @Synchronized
    private fun capturePersistSnapshot(): PersistSnapshot {
        val words = ArrayList<LearnedWord>()
        val staging = ArrayList<Pair<Int, String>>()
        val bigrams = ArrayList<Triple<Int, String, List<Pair<String, Int>>>>()
        for (lang in 0..2) {
            words.addAll(wordsByLang[lang].values)
            for (disp in stagingByLang[lang].values) {
                staging.add(lang to disp)
            }
            for ((prev, inner) in bigramsByLang[lang]) {
                val pairs = ArrayList<Pair<String, Int>>(inner.size)
                for ((next, cnt) in inner) {
                    pairs.add(next to cnt)
                }
                bigrams.add(Triple(lang, prev, pairs))
            }
        }
        return PersistSnapshot(clearGeneration, words, staging, bigrams)
    }

    private fun persistToPrefs() {
        val prefs = backingPrefs ?: return
        if (!persistScheduled.compareAndSet(false, true)) return
        persistRunner(
            Runnable {
                persistScheduled.set(false)
                val snap = capturePersistSnapshot()
                runCatching {
                    val wArr = JSONArray()
                    for (lw in snap.words) {
                        wArr.put(
                            JSONObject()
                                .put("w", lw.display)
                                .put("l", lw.langCode)
                                .put("c", lw.count),
                        )
                    }
                    val bArr = JSONArray()
                    for ((lang, prev, inner) in snap.bigrams) {
                        for ((next, cnt) in inner) {
                            bArr.put(
                                JSONObject()
                                    .put("l", lang)
                                    .put("p", prev)
                                    .put("n", next)
                                    .put("c", cnt),
                            )
                        }
                    }
                    val sArr = JSONArray()
                    for ((lang, disp) in snap.staging) {
                        sArr.put(
                            JSONObject()
                                .put("w", disp)
                                .put("l", lang),
                        )
                    }
                    val wJson = wArr.toString()
                    val sJson = sArr.toString()
                    val bJson = bArr.toString()
                    synchronized(this) {
                        if (snap.generation == clearGeneration) {
                            prefs.edit {
                                putString(KEY_LEARNED_WORDS_JSON, wJson)
                                putString(KEY_STAGING_WORDS_JSON, sJson)
                                putString(KEY_PERSONAL_BIGRAMS_JSON, bJson)
                            }
                        }
                    }
                }
            },
        )
    }

    companion object {
        // Single daemon executor owned for process lifetime; generation guard prevents stale writes after clearAll().
        private val persistExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "lexis-personal-dict-io").apply { isDaemon = true }
        }
        private val sharedLock = Any()
        @Volatile
        private var sharedInstance: PersonalDictionary? = null

        private const val PREFS_NAME = "lexis_personal_dict"
        private const val KEY_LEARNED_WORDS_JSON = "learned_words_v1"
        private const val KEY_STAGING_WORDS_JSON = "staging_words_v1"
        private const val KEY_PERSONAL_BIGRAMS_JSON = "personal_bigrams_v1"
        const val MIN_WORD_LEN = 2
        const val MAX_WORD_LEN = 40
        private const val DEFAULT_MANUAL_COUNT = 2
        private const val MAX_WORD_COUNT = 10_000
        private const val MAX_WORDS_PER_LANG = 800
        private const val MAX_STAGING_PER_LANG = 400
        private const val MAX_BIGRAM_CONTEXTS_PER_LANG = 600

        private val ALPHABETICAL_COMPARATOR = Comparator<LearnedWord> { a, b ->
            val aGroup = if (a.langCode == BinaryLexicon.LANG_RU) 1 else 0
            val bGroup = if (b.langCode == BinaryLexicon.LANG_RU) 1 else 0
            if (aGroup != bGroup) return@Comparator aGroup.compareTo(bGroup)

            val foldCmp = a.normalizedKey.compareTo(b.normalizedKey)
            if (foldCmp != 0) return@Comparator foldCmp

            val lowerCmp = a.display.lowercase(Locale.ROOT).compareTo(b.display.lowercase(Locale.ROOT))
            if (lowerCmp != 0) return@Comparator lowerCmp

            a.display.compareTo(b.display)
        }

        /**
         * Returns the single process-wide [PersonalDictionary] shared by the IME service and
         * Settings screens, attaching Credential-Encrypted storage once the user is unlocked.
         */
        fun shared(context: Context): PersonalDictionary {
            val existing = sharedInstance
            if (existing != null) {
                existing.attachToContext(context)
                return existing
            }
            return synchronized(sharedLock) {
                val again = sharedInstance
                if (again != null) {
                    again.attachToContext(context)
                    again
                } else {
                    val prefs = if (KeyboardSettings.isUserUnlocked(context)) {
                        runCatching {
                            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        }.getOrNull()
                    } else {
                        null
                    }
                    PersonalDictionary(prefs).also { sharedInstance = it }
                }
            }
        }

        fun validateWord(raw: String): WordValidationError? {
            val clean = raw.trim()
            if (clean.length < MIN_WORD_LEN) return WordValidationError.TOO_SHORT
            if (clean.length > MAX_WORD_LEN) return WordValidationError.TOO_LONG
            if (clean.any { it.isWhitespace() }) return WordValidationError.HAS_WHITESPACE
            if (clean.any { it.isDigit() }) return WordValidationError.HAS_DIGITS

            var hasLatin = false
            var hasCyrillic = false
            var letterCount = 0
            var prevConnector = false

            for (i in clean.indices) {
                val ch = clean[i]
                if (ch == '\'' || ch == '’' || ch == '-') {
                    if (i == 0 || i == clean.lastIndex || prevConnector) {
                        return WordValidationError.INVALID_CHARS
                    }
                    prevConnector = true
                    continue
                }
                prevConnector = false
                if (!ch.isLetter()) return WordValidationError.INVALID_CHARS

                when {
                    ch in '\u0400'..'\u04FF' -> hasCyrillic = true
                    Character.UnicodeScript.of(ch.code) == Character.UnicodeScript.LATIN -> hasLatin = true
                    else -> return WordValidationError.INVALID_CHARS
                }
                letterCount++
            }
            if (hasLatin && hasCyrillic) return WordValidationError.MIXED_SCRIPT
            if (letterCount < MIN_WORD_LEN) return WordValidationError.TOO_SHORT
            return null
        }

        fun inferLangCode(word: String): Int {
            for (ch in word) {
                if (ch in '\u0400'..'\u04FF') return BinaryLexicon.LANG_RU
            }
            for (ch in word) {
                if (ch.lowercaseChar() in "äöõüšž") return BinaryLexicon.LANG_ET
            }
            return BinaryLexicon.LANG_EN
        }

        fun filterWords(words: List<LearnedWord>, rawQuery: String): List<LearnedWord> {
            val q = rawQuery.trim()
            if (q.isEmpty()) return words
            val qLower = q.lowercase(Locale.ROOT)
            val qLang = if (q.any { it in '\u0400'..'\u04FF' }) BinaryLexicon.LANG_RU else BinaryLexicon.LANG_ET
            val qFolded = normalize(q, qLang)
            return words.filter { lw ->
                lw.display.lowercase(Locale.ROOT).contains(qLower) ||
                    (qFolded.isNotEmpty() && lw.normalizedKey.contains(qFolded))
            }
        }

        fun normalize(word: String, langCode: Int): String {
            val sb = StringBuilder(word.length)
            for (ch in word) {
                val f = BinaryLexicon.foldChar(ch, langCode)
                if (f.isLetter()) sb.append(f)
            }
            return sb.toString()
        }
    }
}
