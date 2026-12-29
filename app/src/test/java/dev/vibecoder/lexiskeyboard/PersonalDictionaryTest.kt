package dev.vibecoder.lexiskeyboard

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalDictionaryTest {

    @Test
    fun validateWordEnforcesLengthScriptAndPunctuationRules() {
        assertNull(PersonalDictionary.validateWord("Padriku"))
        assertNull(PersonalDictionary.validateWord("Tõnismägi"))
        assertNull(PersonalDictionary.validateWord("McDonald's"))
        assertNull(PersonalDictionary.validateWord("Põhja-Tallinn"))
        assertNull(PersonalDictionary.validateWord("Алёна"))
        assertNull(PersonalDictionary.validateWord("Санкт-Петербург"))
        assertNull(PersonalDictionary.validateWord("  Padriku  "))

        assertEquals(PersonalDictionary.WordValidationError.TOO_SHORT, PersonalDictionary.validateWord(""))
        assertEquals(PersonalDictionary.WordValidationError.TOO_SHORT, PersonalDictionary.validateWord("a"))
        assertEquals(PersonalDictionary.WordValidationError.TOO_LONG, PersonalDictionary.validateWord("a".repeat(41)))
        assertEquals(
            PersonalDictionary.WordValidationError.HAS_WHITESPACE,
            PersonalDictionary.validateWord("Padriku tee"),
        )
        assertEquals(PersonalDictionary.WordValidationError.HAS_DIGITS, PersonalDictionary.validateWord("Padriku16"))
        assertEquals(
            PersonalDictionary.WordValidationError.INVALID_CHARS,
            PersonalDictionary.validateWord("-Padriku"),
        )
        assertEquals(
            PersonalDictionary.WordValidationError.INVALID_CHARS,
            PersonalDictionary.validateWord("Padriku-"),
        )
        assertEquals(
            PersonalDictionary.WordValidationError.INVALID_CHARS,
            PersonalDictionary.validateWord("Pad--riku"),
        )
        assertEquals(
            PersonalDictionary.WordValidationError.INVALID_CHARS,
            PersonalDictionary.validateWord("Padriku!"),
        )
        assertEquals(
            PersonalDictionary.WordValidationError.MIXED_SCRIPT,
            PersonalDictionary.validateWord("Cаша"), // Latin C + Cyrillic аша
        )
    }

    @Test
    fun inferLangCodeRoutesCyrillicEstonianAndAsciiLatinDeterministically() {
        assertEquals(BinaryLexicon.LANG_RU, PersonalDictionary.inferLangCode("Алёна"))
        assertEquals(BinaryLexicon.LANG_RU, PersonalDictionary.inferLangCode("Дмитрий"))
        assertEquals(BinaryLexicon.LANG_ET, PersonalDictionary.inferLangCode("Tõnismägi"))
        assertEquals(BinaryLexicon.LANG_ET, PersonalDictionary.inferLangCode("Õismäe"))
        assertEquals(BinaryLexicon.LANG_ET, PersonalDictionary.inferLangCode("šokolaad"))
        assertEquals(BinaryLexicon.LANG_EN, PersonalDictionary.inferLangCode("Padriku"))
        assertEquals(BinaryLexicon.LANG_EN, PersonalDictionary.inferLangCode("Antigravity"))
    }

    @Test
    fun alphabeticalSortingAndFoldedSearchAreDeterministic() {
        val dict = PersonalDictionary()
        dict.addOrUpdateWord("Дмитрий")
        dict.addOrUpdateWord("Алёна")
        dict.addOrUpdateWord("Алена")
        dict.addOrUpdateWord("Tõnismägi")
        dict.addOrUpdateWord("Padriku")
        dict.addOrUpdateWord("Õismäe")
        dict.addOrUpdateWord("aitah")

        val all = dict.allLearnedWords()
        assertEquals(
            listOf("aitah", "Õismäe", "Padriku", "Tõnismägi", "Алена", "Алёна", "Дмитрий"),
            all.map { it.display },
        )

        assertEquals(listOf("Tõnismägi"), PersonalDictionary.filterWords(all, "tonis").map { it.display })
        assertEquals(listOf("Tõnismägi"), PersonalDictionary.filterWords(all, "TÕNIS").map { it.display })
        assertEquals(listOf("Алена", "Алёна"), PersonalDictionary.filterWords(all, "ален").map { it.display })
        assertEquals(listOf("Õismäe"), PersonalDictionary.filterWords(all, "ois").map { it.display })
        assertEquals(all, PersonalDictionary.filterWords(all, "   "))
        assertTrue(PersonalDictionary.filterWords(all, "nonexistent").isEmpty())
    }

    @Test
    fun addAndEditDeduplicateAcrossLatinBucketsAndPurgeGhosts() {
        val dict = PersonalDictionary()
        // Pre-existing ASCII word learned under LANG_ET (possible from Estonian sentence context)
        dict.learnWord("kalamaja", BinaryLexicon.LANG_ET, increment = 6)
        dict.recordBigram("elan", "kalamaja", BinaryLexicon.LANG_ET)

        // Adding "Kalamaja" deduplicates across EN/ET and preserves accumulated count
        val updated = dict.addOrUpdateWord("Kalamaja")
        assertNotNull(updated)
        assertEquals("Kalamaja", updated?.display)
        assertEquals(BinaryLexicon.LANG_EN, updated?.langCode)
        assertEquals(6, updated?.count)
        assertEquals(1, dict.totalLearnedWords())

        // Casing-only edit retargets bigram display without losing bigram history
        dict.learnWord("padriku", BinaryLexicon.LANG_EN, increment = 5)
        dict.recordBigram("on", "padriku", BinaryLexicon.LANG_EN)
        val cased = dict.updateWord("padriku", BinaryLexicon.LANG_EN, "Padriku")
        assertNotNull(cased)
        assertEquals("Padriku", cased?.display)
        assertEquals(5, cased?.count)
        assertEquals(listOf("Padriku" to 1), dict.nextWordsAfter("on", BinaryLexicon.LANG_EN))

        // Cross-bucket edit ("tonismagi" EN -> "Tõnismägi" ET) purges old bigrams and preserves count
        dict.learnWord("tonismagi", BinaryLexicon.LANG_EN, increment = 4)
        dict.recordBigram("near", "tonismagi", BinaryLexicon.LANG_EN)
        dict.recordBigram("tonismagi", "street", BinaryLexicon.LANG_EN)
        val moved = dict.updateWord("tonismagi", BinaryLexicon.LANG_EN, "Tõnismägi")
        assertNotNull(moved)
        assertEquals(BinaryLexicon.LANG_ET, moved?.langCode)
        assertEquals(4, moved?.count)
        assertFalse(dict.isWhitelisted("tonismagi", BinaryLexicon.LANG_EN))
        assertTrue(dict.isWhitelisted("Tõnismägi", BinaryLexicon.LANG_ET))
        assertTrue(dict.nextWordsAfter("near", BinaryLexicon.LANG_EN).isEmpty())
        assertTrue(dict.nextWordsAfter("tonismagi", BinaryLexicon.LANG_EN).isEmpty())
    }

    @Test
    fun removePurgesBigramsAndUndoRestoresCount() {
        val dict = PersonalDictionary()
        dict.learnWord("привкт", BinaryLexicon.LANG_RU, increment = 8)
        dict.recordBigram("ну", "привкт", BinaryLexicon.LANG_RU)
        dict.recordBigram("привкт", "друг", BinaryLexicon.LANG_RU)

        val removed = dict.removeWord("привкт", BinaryLexicon.LANG_RU)
        assertNotNull(removed)
        assertEquals(8, removed?.count)
        assertEquals(0, dict.totalLearnedWords())
        assertTrue(dict.nextWordsAfter("ну", BinaryLexicon.LANG_RU).isEmpty())
        assertTrue(dict.nextWordsAfter("привкт", BinaryLexicon.LANG_RU).isEmpty())

        // Undo restores the word with its original count (including typing-learned trailing connector words)
        assertTrue(dict.restoreWord(removed!!))
        assertEquals(1, dict.totalLearnedWords())
        assertEquals(8, dict.findWord("привкт", BinaryLexicon.LANG_RU)?.count)
        assertFalse(dict.restoreWord(removed)) // idempotent when already present

        dict.learnWord("test'", BinaryLexicon.LANG_EN, increment = 3)
        val removedConnector = dict.removeWord("test'", BinaryLexicon.LANG_EN)
        assertNotNull(removedConnector)
        assertTrue(dict.restoreWord(removedConnector!!))
        assertEquals("test'", dict.findWord("test'", BinaryLexicon.LANG_EN)?.display)
    }

    @Test
    fun exactMatchBeatsHigherCountLongerPrefixesAndEstonianLearnPromotesToEt() {
        val dict = PersonalDictionary()
        dict.learnWord("Skype", BinaryLexicon.LANG_EN, increment = 10)
        dict.learnWord("Skyline", BinaryLexicon.LANG_EN, increment = 8)
        dict.learnWord("Skywalker", BinaryLexicon.LANG_EN, increment = 6)
        dict.addOrUpdateWord("Sky")

        val matches = dict.matchingPrefixWords("sky", BinaryLexicon.LANG_EN, maxResults = 3)
        assertEquals("Sky", matches.first().display)

        // Estonian diacritic word learned via «…» on EN layout promotes to LANG_ET with folded key
        dict.learnWord("sõõr", BinaryLexicon.LANG_EN, increment = 2)
        val stored = dict.findWord("sõõr", BinaryLexicon.LANG_ET)
        assertNotNull(stored)
        assertEquals("soor", stored?.normalizedKey)
        assertEquals(listOf("sõõr"), PersonalDictionary.filterWords(dict.allLearnedWords(), "soor").map { it.display })
    }

    @Test
    fun clearAllGenerationGuardBlocksStaleQueuedPersistAndNotifiesListeners() {
        val backingMap = mutableMapOf<String, Any?>()
        val fakePrefs = fakeSharedPreferences(backingMap)
        val queuedIo = ArrayDeque<Runnable>()
        val dict = PersonalDictionary(
            backingPrefs = fakePrefs,
            persistRunner = { queuedIo.addLast(it) },
        )

        val events = mutableListOf<PersonalDictionary.ChangeSource>()
        val listener: (PersonalDictionary.ChangeSource) -> Unit = { events.add(it) }
        dict.addListener(listener)

        dict.learnWord("Padriku", BinaryLexicon.LANG_EN)
        dict.addOrUpdateWord("Алёна")
        assertEquals(1, queuedIo.size) // coalesced persist task

        // User taps Clear all BEFORE the queued background persist runs
        dict.clearAll()
        assertEquals(0, dict.totalLearnedWords())
        assertEquals(
            listOf(
                PersonalDictionary.ChangeSource.TYPING,
                PersonalDictionary.ChangeSource.EDITOR,
                PersonalDictionary.ChangeSource.EDITOR,
            ),
            events,
        )

        // Now run the stale queued persist task: it must capture the empty state / not resurrect old words
        while (queuedIo.isNotEmpty()) {
            queuedIo.removeFirst().run()
        }
        val reloaded = PersonalDictionary(backingPrefs = fakePrefs)
        assertEquals(0, reloaded.totalLearnedWords())

        dict.removeListener(listener)
        dict.addOrUpdateWord("Tõnismägi")
        assertEquals(3, events.size)
    }

    @Test
    fun legacyStagingKeyIsPurgedOnLoadAndBigramRejectsWhitespaceAndDigits() {
        val backingMap = mutableMapOf<String, Any?>(
            "learned_words_v1" to """[{"w":"Padriku","l":0,"c":3}]""",
            "staging_words_v1" to """[{"w":"тебк","l":1}]""",
            "personal_bigrams_v1" to """[{"l":0,"p":"in","n":"two words","c":2},{"l":0,"p":"in","n":"5","c":1},{"l":0,"p":"in","n":"Tallinn","c":2}]""",
        )
        val fakePrefs = fakeSharedPreferences(backingMap)
        val dict = PersonalDictionary(
            backingPrefs = fakePrefs,
            persistRunner = { it.run() },
        )

        assertFalse("Legacy staging_words_v1 must be removed on load", backingMap.containsKey("staging_words_v1"))
        assertTrue(dict.isWhitelisted("Padriku", BinaryLexicon.LANG_EN))
        assertFalse(dict.isWhitelisted("тебк", BinaryLexicon.LANG_RU))
        assertEquals(listOf("Tallinn" to 2), dict.nextWordsAfter("in", BinaryLexicon.LANG_EN))

        // Bigrams reject whitespace and digits in either position
        dict.recordBigram("two words", "hello", BinaryLexicon.LANG_EN)
        dict.recordBigram("hello", "two words", BinaryLexicon.LANG_EN)
        dict.recordBigram("123", "hello", BinaryLexicon.LANG_EN)
        dict.recordBigram("hello", "123", BinaryLexicon.LANG_EN)
        assertTrue(dict.nextWordsAfter("two words", BinaryLexicon.LANG_EN).isEmpty())
        assertTrue(dict.nextWordsAfter("hello", BinaryLexicon.LANG_EN).isEmpty())
        assertTrue(dict.nextWordsAfter("123", BinaryLexicon.LANG_EN).isEmpty())
    }

    private fun fakeSharedPreferences(backingMap: MutableMap<String, Any?>): SharedPreferences =
        object : SharedPreferences {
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
            override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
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
                listener: SharedPreferences.OnSharedPreferenceChangeListener?,
            ) = Unit
            override fun unregisterOnSharedPreferenceChangeListener(
                listener: SharedPreferences.OnSharedPreferenceChangeListener?,
            ) = Unit
        }
}
