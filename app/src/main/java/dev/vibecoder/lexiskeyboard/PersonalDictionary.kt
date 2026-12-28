package dev.vibecoder.lexiskeyboard

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/**
 * On-device personal dictionary and user bigram memory.
 *
 * Words explicitly kept via the `«word»` chip (or typed repeatedly after undoing autocorrect)
 * are whitelisted so Lexis Keyboard never overwrites personal names, slang, technical terms, or
 * local Estonian addresses.
 */
class PersonalDictionary(
    private var backingPrefs: SharedPreferences? = null,
) {
    data class LearnedWord(
        val display: String,
        val normalizedKey: String,
        val langCode: Int,
        val count: Int,
    )

    private val wordsByLang = Array(3) { LinkedHashMap<String, LearnedWord>() }
    private val stagingByLang = Array(3) { LinkedHashMap<String, String>() }
    private val bigramsByLang = Array(3) { LinkedHashMap<String, LinkedHashMap<String, Int>>() }
    private val persistScheduled = AtomicBoolean(false)
    @Volatile
    private var clearGeneration: Int = 0

    init {
        loadFromPrefs()
    }

    @Synchronized
    fun learnWord(word: String, langCode: Int, increment: Int = 2) {
        val clean = word.trim()
        if (clean.length < 2 || clean.length > 40 || langCode !in 0..2) return
        if (clean.any { it.isWhitespace() || it.isDigit() }) return
        val norm = normalize(clean, langCode)
        if (norm.isEmpty()) return

        val map = wordsByLang[langCode]
        stagingByLang[langCode].remove(clean.lowercase())
        val existing = map.remove(clean.lowercase())
        val updated = if (existing != null) {
            existing.copy(display = clean, count = (existing.count + increment).coerceAtMost(10_000))
        } else {
            while (map.size >= MAX_WORDS_PER_LANG) {
                val eldestKey = map.keys.firstOrNull() ?: break
                map.remove(eldestKey)
            }
            LearnedWord(display = clean, normalizedKey = norm, langCode = langCode, count = increment)
        }
        map[clean.lowercase()] = updated
        persistToPrefs()
    }

    @Synchronized
    fun recordBigram(prevWord: String, nextWord: String, langCode: Int) {
        if (langCode !in 0..2) return
        val p = prevWord.trim().lowercase()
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
    @Synchronized
    fun observeUnconfirmedOovWord(word: String, langCode: Int): Boolean {
        val clean = word.trim()
        if (clean.length < 3 || clean.length > 40 || langCode !in 0..2) return false
        if (clean.any { it.isWhitespace() || it.isDigit() }) return false
        val norm = normalize(clean, langCode)
        if (norm.length < 3) return false

        val key = clean.lowercase()
        if (wordsByLang[langCode].containsKey(key)) {
            learnWord(clean, langCode, increment = 1)
            return true
        }
        val stage = stagingByLang[langCode]
        if (stage.remove(key) != null) {
            learnWord(clean, langCode, increment = 2)
            return true
        }
        while (stage.size >= MAX_STAGING_PER_LANG) {
            val eldest = stage.keys.firstOrNull() ?: break
            stage.remove(eldest)
        }
        stage[key] = clean
        persistToPrefs()
        return false
    }

    @Synchronized
    fun isStagedCandidate(word: String, langCode: Int): Boolean {
        if (langCode !in 0..2) return false
        return stagingByLang[langCode].containsKey(word.trim().lowercase())
    }

    @Synchronized
    fun isWhitelisted(word: String, langCode: Int): Boolean {
        if (langCode !in 0..2) return false
        return wordsByLang[langCode].containsKey(word.lowercase())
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
        out.sortByDescending { it.count }
        return if (out.size <= maxResults) out else out.subList(0, maxResults)
    }

    @Synchronized
    fun nextWordsAfter(prevWord: String, langCode: Int, maxResults: Int = 3): List<Pair<String, Int>> {
        if (langCode !in 0..2) return emptyList()
        val inner = bigramsByLang[langCode][prevWord.trim().lowercase()] ?: return emptyList()
        return inner.entries
            .sortedByDescending { it.value }
            .take(maxResults)
            .map { it.key to it.value }
    }

    @Synchronized
    fun totalLearnedWords(): Int = wordsByLang.sumOf { it.size }

    @Synchronized
    fun attachBackingPrefs(prefs: SharedPreferences): Boolean {
        if (backingPrefs != null) return false
        clearGeneration++
        persistScheduled.set(false)
        for (m in wordsByLang) m.clear()
        for (s in stagingByLang) s.clear()
        for (b in bigramsByLang) b.clear()
        backingPrefs = prefs
        loadFromPrefs()
        return true
    }

    fun attachToContext(context: Context): Boolean {
        if (!KeyboardSettings.isUserUnlocked(context)) return false
        val prefs = runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull() ?: return false
        return attachBackingPrefs(prefs)
    }

    @Synchronized
    fun clearAll() {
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
                        wordsByLang[lang][disp.lowercase()] = LearnedWord(
                            display = disp,
                            normalizedKey = normalize(disp, lang),
                            langCode = lang,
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
                        stagingByLang[lang][disp.lowercase()] = disp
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
        persistExecutor.execute {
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
        }
    }

    companion object {
        private val persistExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "lexis-personal-dict-io").apply { isDaemon = true }
        }
        private const val PREFS_NAME = "lexis_personal_dict"
        private const val KEY_LEARNED_WORDS_JSON = "learned_words_v1"
        private const val KEY_STAGING_WORDS_JSON = "staging_words_v1"
        private const val KEY_PERSONAL_BIGRAMS_JSON = "personal_bigrams_v1"
        private const val MAX_WORDS_PER_LANG = 800
        private const val MAX_STAGING_PER_LANG = 400
        private const val MAX_BIGRAM_CONTEXTS_PER_LANG = 600

        fun create(context: Context): PersonalDictionary {
            val prefs = if (KeyboardSettings.isUserUnlocked(context)) {
                runCatching {
                    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                }.getOrNull()
            } else {
                null
            }
            return PersonalDictionary(prefs)
        }

        fun countLearnedWords(context: Context): Int {
            if (!KeyboardSettings.isUserUnlocked(context)) return 0
            val prefs = runCatching {
                context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            }.getOrNull() ?: return 0
            val raw = prefs.getString(KEY_LEARNED_WORDS_JSON, null)
            if (raw.isNullOrBlank()) return 0
            return runCatching { JSONArray(raw).length() }.getOrDefault(0)
        }

        fun clearPersisted(context: Context) {
            if (!KeyboardSettings.isUserUnlocked(context)) return
            val prefs = runCatching {
                context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            }.getOrNull() ?: return
            prefs.edit {
                remove(KEY_LEARNED_WORDS_JSON)
                remove(KEY_STAGING_WORDS_JSON)
                remove(KEY_PERSONAL_BIGRAMS_JSON)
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
