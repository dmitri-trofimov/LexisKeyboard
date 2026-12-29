package dev.vibecoder.lexiskeyboard

import java.io.File
import java.io.FileInputStream
import java.nio.channels.FileChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

class PredictionEngineTest {

    companion object {
        private lateinit var ruLex: BinaryLexicon
        private lateinit var enLex: BinaryLexicon
        private lateinit var etLex: BinaryLexicon
        private lateinit var ruLm: QuantizedMiniLm
        private lateinit var enLm: QuantizedMiniLm
        private lateinit var etLm: QuantizedMiniLm

        private fun resolveAssetFile(name: String): File {
            val candidates = listOf(
                File("src/main/assets/$name"),
                File("app/src/main/assets/$name"),
            )
            return candidates.firstOrNull { it.exists() }
                ?: error("Missing compiled language asset: $name (searched ${candidates.map { it.absolutePath }})")
        }

        private fun mapFile(file: File) = FileInputStream(file).channel.use { ch ->
            ch.map(FileChannel.MapMode.READ_ONLY, 0L, ch.size())
        }

        @JvmStatic
        @BeforeClass
        fun loadCompiledAssets() {
            ruLex = BinaryLexicon(mapFile(resolveAssetFile("lexicon_ru.bin")))
            enLex = BinaryLexicon(mapFile(resolveAssetFile("lexicon_en.bin")))
            etLex = BinaryLexicon(mapFile(resolveAssetFile("lexicon_et.bin")))
            ruLm = QuantizedMiniLm(mapFile(resolveAssetFile("minilm_ru.bin")))
            enLm = QuantizedMiniLm(mapFile(resolveAssetFile("minilm_en.bin")))
            etLm = QuantizedMiniLm(mapFile(resolveAssetFile("minilm_et.bin")))
        }
    }

    private fun newEngine(personal: PersonalDictionary = PersonalDictionary()): PredictionEngine =
        PredictionEngine(
            enLexicon = enLex,
            etLexicon = etLex,
            ruLexicon = ruLex,
            enMiniLm = enLm,
            etMiniLm = etLm,
            ruMiniLm = ruLm,
            personalDictionary = personal,
        )

    private fun tapsFor(engine: PredictionEngine, lang: Language, typed: String): List<SpatialTouchModel.TapSample> {
        val spatial = engine.spatialModelFor(lang)
        return typed.map { ch ->
            spatial.createTap(ch.toString())
                ?: SpatialTouchModel.TapSample(ch, -1f, -1f)
        }
    }

    @Test
    fun yandexStripNeverEchoesUnfinishedRawPrefixDuringNormalTyping() {
        val engine = newEngine()
        for (prefix in listOf("клав", "прив", "сообщ", "keyb", "mess")) {
            val lang = if (prefix[0] in 'а'..'я') Language.RU else Language.EN
            val eval = engine.evaluateComposing(
                language = lang,
                typedWord = prefix,
                taps = tapsFor(engine, lang, prefix),
                recentWords = emptyList(),
                autoCorrectEnabled = true,
                restoreRussianYoEnabled = true,
            )
            assertFalse("Expected completions for '$prefix'", eval.isEmpty)
            assertNull("Valid unfinished prefix '$prefix' must not force Space autocorrect", eval.autoCommitCandidate)
            for (slot in eval.slots) {
                assertFalse(
                    "Raw unfinished prefix '$prefix' must NEVER be echoed in suggestion slots (${eval.slots.map { it.text }})",
                    slot.text == prefix,
                )
            }
            if (eval.slots.size >= 2) {
                assertEquals("Primary best candidate must sit at center index 1", 1, eval.centerIndex)
            }
            if (prefix == "keyb") {
                assertTrue(
                    "Expected 'keyboard' at center for 'keyb', got ${eval.slots.map { it.text }}",
                    eval.slots[eval.centerIndex].text.equals("keyboard", ignoreCase = true),
                )
            }
        }
    }

    @Test
    fun recoversEarlyCharacterTyposWithoutFirstLetterLockIn() {
        val engine = newEngine()

        val cases = listOf(
            // Transposition right at positions 1-2 + unfinished tail
            "калвиату" to "клавиатура",
            // Missing 1st character altogether
            "лвиатур" to "клавиатура",
            // Early neighbor key substitution ('л' next to 'о') where naive prefix locks onto "слобода"
            "слобщен" to "сообщение",
            // First-character neighbor substitution ('о' next to 'р' on ЙЦУКЕН)
            "оаботает" to "работает",
            // Skipped vowel in first syllable + completion
            "прдложени" to "предложение",
        )

        for ((typo, expected) in cases) {
            val eval = engine.evaluateComposing(
                language = Language.RU,
                typedWord = typo,
                taps = tapsFor(engine, Language.RU, typo),
                recentWords = emptyList(),
                autoCorrectEnabled = true,
                restoreRussianYoEnabled = true,
            )
            val texts = eval.slots.map { it.text }
            assertTrue(
                "Expected '$expected' among suggestions for early-typo '$typo', got $texts",
                texts.any { it.equals(expected, ignoreCase = true) },
            )
            val primary = eval.slots.getOrNull(eval.centerIndex)?.text
            assertEquals(
                "Expected '$expected' as primary center suggestion for '$typo' (slots=$texts)",
                expected,
                primary,
            )
        }
    }

    @Test
    fun predictsContextualNextWordsWithTrigramsAndQuantizedMiniLm() {
        val engine = newEngine()

        val fairyTale = engine.predictNextWord(
            language = Language.RU,
            recentWords = listOf("жили", "были", "дед", "да"),
            capitalizeNext = false,
        )
        val fairySlots = fairyTale.slots.map { it.text }
        assertTrue(
            "Expected 'баба' after 'жили были дед да ', got $fairySlots",
            fairySlots.contains("баба"),
        )
        assertNull("Next-word prediction must never set autoCommitCandidate", fairyTale.autoCommitCandidate)

        val morning = engine.predictNextWord(
            language = Language.RU,
            recentWords = listOf("доброе"),
            capitalizeNext = false,
        )
        assertTrue(
            "Expected 'утро' after 'доброе ', got ${morning.slots.map { it.text }}",
            morning.slots.any { it.text == "утро" },
        )

        val enThanks = engine.predictNextWord(
            language = Language.EN,
            recentWords = listOf("thank"),
            capitalizeNext = false,
        )
        assertTrue(
            "Expected 'you' after 'thank ', got ${enThanks.slots.map { it.text }}",
            enThanks.slots.any { it.text.equals("you", ignoreCase = true) },
        )
    }

    @Test
    fun lazyEstonianRestoresDiacriticsAndTallinnPlacesWithoutHijackingEnglishHomographs() {
        val engine = newEngine()

        // 1. Unambiguous Estonian words & Tallinn districts restore diacritics + capitalization on EN layout
        val unambiguousCases = listOf(
            "aitah" to "aitäh",
            "sunnipaev" to "sünnipäev",
            "oismae" to "Õismäe",
            "ulemiste" to "Ülemiste",
        )
        for ((asciiTyped, expectedEt) in unambiguousCases) {
            val eval = engine.evaluateComposing(
                language = Language.EN,
                typedWord = asciiTyped,
                taps = tapsFor(engine, Language.EN, asciiTyped),
                recentWords = emptyList(),
                autoCorrectEnabled = true,
                restoreRussianYoEnabled = true,
            )
            assertNotNull(
                "Expected auto-commit diacritic restoration for '$asciiTyped' -> '$expectedEt' (slots=${eval.slots.map { it.text }})",
                eval.autoCommitCandidate,
            )
            assertEquals(expectedEt, eval.autoCommitCandidate?.text)
            assertEquals("«$asciiTyped»", eval.slots.first().text)
            assertTrue(eval.slots.first().isLiteralKeep)
        }

        // 2. EN/ET homograph 'too' vs 'töö' in English context MUST stay English 'too' (no forced 'töö'!)
        val enToo = engine.evaluateComposing(
            language = Language.EN,
            typedWord = "too",
            taps = tapsFor(engine, Language.EN, "too"),
            recentWords = listOf("That", "is"),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertNull(
            "English 'That is too' must NEVER hijack 'too' into Estonian 'töö' (auto=${enToo.autoCommitCandidate})",
            enToo.autoCommitCandidate,
        )

        // 3. Once the sentence context is clearly Estonian ("Ma olen "), 'tool' / next words prioritize Estonian!
        assertTrue(
            "Expected high Estonian context score for 'Ma olen'",
            engine.detectEstonianContextScore(listOf("Ma", "olen")) >= 0.65f,
        )
        val etTool = engine.evaluateComposing(
            language = Language.EN,
            typedWord = "tool",
            taps = tapsFor(engine, Language.EN, "tool"),
            recentWords = listOf("Ma", "olen"),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertTrue(
            "Expected Estonian 'tööl' in suggestions after 'Ma olen tool', got ${etTool.slots.map { it.text }}",
            etTool.slots.any { it.text == "tööl" },
        )
    }

    @Test
    fun russianYoRestoresUnambiguousWordsAndRespectsToggleAndAmbiguousTwins() {
        val engine = newEngine()

        // Unambiguous 'еще' -> 'ещё' when enabled
        val yoOn = engine.evaluateComposing(
            language = Language.RU,
            typedWord = "еще",
            taps = tapsFor(engine, Language.RU, "еще"),
            recentWords = emptyList(),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertEquals("ещё", yoOn.autoCommitCandidate?.text)
        assertEquals("«еще»", yoOn.slots[0].text)

        // Disabled toggle does not force 'ещё' on Space
        val yoOff = engine.evaluateComposing(
            language = Language.RU,
            typedWord = "еще",
            taps = tapsFor(engine, Language.RU, "еще"),
            recentWords = emptyList(),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = false,
        )
        assertNull(yoOff.autoCommitCandidate)

        // Ambiguous 'все' vs 'всё' at neutral start must NOT blindly overwrite 'все', while offering 'всё' in strip
        val vse = engine.evaluateComposing(
            language = Language.RU,
            typedWord = "все",
            taps = tapsFor(engine, Language.RU, "все"),
            recentWords = emptyList(),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertNull("Ambiguous 'все' without strong context must not force 'всё'", vse.autoCommitCandidate)
        assertTrue(
            "Expected 'всё' offered in suggestion strip for 'все', got ${vse.slots.map { it.text }}",
            vse.slots.any { it.text == "всё" },
        )
    }

    @Test
    fun extendedMorphologyColloquialSlangAndTechnicalWordsCompleteAndNeverCorrupt() {
        val engine = newEngine()

        // Prefix completions for previously missing words ('гидронасос', 'кукарекать', 'шпилить')
        val prefixExpectations = listOf(
            "гидронас" to "гидронасос",
            "кукарек" to "кукарекать",
            "шпили" to "шпилить",
        )
        for ((prefix, expected) in prefixExpectations) {
            val eval = engine.evaluateComposing(
                language = Language.RU,
                typedWord = prefix,
                taps = tapsFor(engine, Language.RU, prefix),
                recentWords = emptyList(),
                autoCorrectEnabled = true,
                restoreRussianYoEnabled = true,
            )
            val slotTexts = eval.slots.map { it.text }
            assertNull("Valid prefix '$prefix' must not force Space replacement", eval.autoCommitCandidate)
            assertTrue(
                "Expected '$expected' among completions for '$prefix', got $slotTexts",
                slotTexts.any { it.equals(expected, ignoreCase = true) },
            )
        }

        // Full words & inflected forms across Zaliznyak + Wiktionary/colloquial must be recognized and untouched
        val validForms = listOf(
            "гидронасос",
            "гидронасосом",
            "гидронасосами",
            "кукарекать",
            "кукарекаешь",
            "кукарекали",
            "шпилить",
            "шпилишь",
            "шпилят",
            "нейросеть",
            "электросамокат",
            "душнить",
            "кринж",
        )
        for (word in validForms) {
            assertTrue("Expected '$word' to be known in RU dictionary", engine.isKnownDictionaryWord(Language.RU, word))
            val eval = engine.evaluateComposing(
                language = Language.RU,
                typedWord = word,
                taps = tapsFor(engine, Language.RU, word),
                recentWords = emptyList(),
                autoCorrectEnabled = true,
                restoreRussianYoEnabled = true,
            )
            assertNull(
                "Valid word '$word' must never be overwritten on Space (got ${eval.autoCommitCandidate})",
                eval.autoCommitCandidate,
            )
        }
    }

    @Test
    fun productiveCompoundsAndSubwordContextualInflectionRankingWork() {
        val engine = newEngine()

        // Novel productive Russian compound ('нейро-' + 'клавиатура') completes & validates on the fly
        val novelPrefix = "нейроклавиату"
        val compEval = engine.evaluateComposing(
            language = Language.RU,
            typedWord = novelPrefix,
            taps = tapsFor(engine, Language.RU, novelPrefix),
            recentWords = emptyList(),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertTrue(
            "Expected synthesized compound 'нейроклавиатура' for '$novelPrefix', got ${compEval.slots.map { it.text }}",
            compEval.slots.any { it.text.equals("нейроклавиатура", ignoreCase = true) },
        )
        assertTrue(engine.isKnownDictionaryWord(Language.RU, "нейроклавиатура"))

        // Subword INT8 Mini-LM ranks instrumental '-ом' after 'нужно управлять' and 2nd-person '-ишь' after 'ты во что'
        val instrEval = engine.evaluateComposing(
            language = Language.RU,
            typedWord = "гидронасос",
            taps = tapsFor(engine, Language.RU, "гидронасос"),
            recentWords = listOf("нужно", "управлять"),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertTrue(
            "Expected instrumental 'гидронасосом' offered after 'нужно управлять гидронасос', got ${instrEval.slots.map { it.text }}",
            instrEval.slots.any { it.text == "гидронасосом" },
        )

        val secondPersonEval = engine.evaluateComposing(
            language = Language.RU,
            typedWord = "шпил",
            taps = tapsFor(engine, Language.RU, "шпил"),
            recentWords = listOf("ты", "во", "что"),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertTrue(
            "Expected 2nd-person 'шпилишь' offered after 'ты во что шпил', got ${secondPersonEval.slots.map { it.text }}",
            secondPersonEval.slots.any { it.text == "шпилишь" },
        )

        // Productive 2-stem Estonian compound ('sünnipäeva' + 'tort') is recognized as valid
        assertTrue(engine.isKnownDictionaryWord(Language.EN, "sünnipäevatort"))
    }

    @Test
    fun spatialPhonotacticOovGuardProtectsCenterTappedNeologismsWhileAllowingTranspositions() {
        val engine = newEngine()
        val rows = Layouts.buildRows(Language.RU, KeyboardPage.LETTERS, ShiftState.LOWER)
        val placed = LayoutEngine.computeKeys(rows, SpatialTouchModel.REF_WIDTH, density = 1f)
            .filter { it.spec.style == KeyStyle.CHARACTER && it.spec.label.length == 1 }
            .associateBy { it.spec.label[0].lowercaseChar() }

        fun exactCenterTaps(word: String): List<SpatialTouchModel.TapSample> =
            word.map { ch ->
                val pk = placed.getValue(ch.lowercaseChar())
                SpatialTouchModel.TapSample(ch, pk.drawRect.centerX, pk.drawRect.centerY)
            }

        // Deliberate center-tapped natural Russian-sounding neologism/surname 1 edit away from a real word
        // ('трафимов' / 'варенков' / 'солитон' — use coined 'молитон' near 'полигон'/'молитва' or 'крамиров')
        val coinedOov = "крамиров"
        if (!engine.isKnownDictionaryWord(Language.RU, coinedOov)) {
            val guardedEval = engine.evaluateComposing(
                language = Language.RU,
                typedWord = coinedOov,
                taps = exactCenterTaps(coinedOov),
                recentWords = emptyList(),
                autoCorrectEnabled = true,
                restoreRussianYoEnabled = true,
            )
            assertNull(
                "Deliberately center-tapped phonotactically valid OOV '$coinedOov' must not force Space replacement",
                guardedEval.autoCommitCandidate,
            )
        }

        // Fast two-thumb adjacent transposition ('привте' -> 'привет') must STILL auto-correct even with center taps
        val transEval = engine.evaluateComposing(
            language = Language.RU,
            typedWord = "привте",
            taps = exactCenterTaps("привте"),
            recentWords = emptyList(),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertEquals("привет", transEval.autoCommitCandidate?.text)
    }

    @Test
    fun truncatedBinaryAssetsFailFastAndPersonalEstonianWordsSuggestOnEnglishLayout() {
        // Truncated LEX1 / MLM1 buffers must fail in constructor, not lazily mid-typing
        val shortBuf = java.nio.ByteBuffer.allocate(16)
        assertTrue(runCatching { BinaryLexicon(shortBuf) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { QuantizedMiniLm(shortBuf) }.exceptionOrNull() is IllegalArgumentException)

        // Personal Estonian words learned under LANG_ET must surface during EN layout prefix typing
        val personal = PersonalDictionary(backingPrefs = null)
        personal.learnWord("Õunakook", BinaryLexicon.LANG_ET, increment = 4)
        val engine = newEngine(personal)
        val eval = engine.evaluateComposing(
            language = Language.EN,
            typedWord = "ounako",
            taps = tapsFor(engine, Language.EN, "ounako"),
            recentWords = emptyList(),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertTrue(
            "Expected learned Estonian personal word 'Õunakook' in slots, got ${eval.slots.map { it.text }}",
            eval.slots.any { it.text.equals("Õunakook", ignoreCase = true) },
        )
    }

    @Test
    fun personalDictionaryRestoresCapitalizationDiacriticsAndYoWhileRespectingExactCasing() {
        val personal = PersonalDictionary(backingPrefs = null)
        personal.addOrUpdateWord("Padriku")
        personal.addOrUpdateWord("Sky")
        personal.addOrUpdateWord("Tõnismägi")
        personal.addOrUpdateWord("Алёна")
        personal.addOrUpdateWord("вайбкодинг")
        val engine = newEngine(personal)

        // Lowercase "padriku" auto-restores to saved "Padriku" with «padriku» escape chip
        val padrikuEval = engine.evaluateComposing(
            language = Language.EN,
            typedWord = "padriku",
            taps = tapsFor(engine, Language.EN, "padriku"),
            recentWords = listOf("on"),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertEquals("Padriku", padrikuEval.autoCommitCandidate?.text)
        assertTrue(padrikuEval.slots.any { it.isLiteralKeep && it.text == "«padriku»" })

        // Saved proper noun "Sky" overrides bundled lowercase "sky" on Space
        val skyEval = engine.evaluateComposing(
            language = Language.EN,
            typedWord = "sky",
            taps = tapsFor(engine, Language.EN, "sky"),
            recentWords = listOf("ask"),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertEquals("Sky", skyEval.autoCommitCandidate?.text)

        // Exact typed surface ("Padriku"), ALL_CAPS ("PADRIKU"), and sentence-start InitialCap
        // of a lowercase personal word ("Вайбкодинг") stay whitelisted with zero forced auto-correct
        val exactEval = engine.evaluateComposing(
            language = Language.EN,
            typedWord = "Padriku",
            taps = tapsFor(engine, Language.EN, "Padriku"),
            recentWords = listOf("on"),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertNull(exactEval.autoCommitCandidate)
        assertFalse(exactEval.slots.any { it.text == "Padriku" })

        val capsEval = engine.evaluateComposing(
            language = Language.EN,
            typedWord = "PADRIKU",
            taps = tapsFor(engine, Language.EN, "PADRIKU"),
            recentWords = emptyList(),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertNull(capsEval.autoCommitCandidate)

        val sentenceCapEval = engine.evaluateComposing(
            language = Language.RU,
            typedWord = "Вайбкодинг",
            taps = tapsFor(engine, Language.RU, "вайбкодинг"),
            recentWords = emptyList(),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertNull(sentenceCapEval.autoCommitCandidate)

        // Personal Estonian diacritic word restores from ASCII on EN layout
        val etEval = engine.evaluateComposing(
            language = Language.EN,
            typedWord = "tonismagi",
            taps = tapsFor(engine, Language.EN, "tonismagi"),
            recentWords = emptyList(),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertEquals("Tõnismägi", etEval.autoCommitCandidate?.text)

        // Personal Russian 'ё' word restores when restoreRussianYoEnabled=true, suppressed when false
        val yoOn = engine.evaluateComposing(
            language = Language.RU,
            typedWord = "алена",
            taps = tapsFor(engine, Language.RU, "алена"),
            recentWords = listOf("привет"),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertEquals("Алёна", yoOn.autoCommitCandidate?.text)

        val yoOff = engine.evaluateComposing(
            language = Language.RU,
            typedWord = "алена",
            taps = tapsFor(engine, Language.RU, "алена"),
            recentWords = listOf("привет"),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = false,
        )
        assertNull(yoOff.autoCommitCandidate)
        assertTrue(yoOff.slots.any { it.text == "Алёна" })

        // Personal Estonian homograph ('Pärk') must NOT hijack English 'park' in English context,
        // but restores in Estonian context
        personal.addOrUpdateWord("Pärk")
        val enPark = engine.evaluateComposing(
            language = Language.EN,
            typedWord = "park",
            taps = tapsFor(engine, Language.EN, "park"),
            recentWords = listOf("in", "the"),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertNull("English 'park' must not be hijacked by personal ET homograph", enPark.autoCommitCandidate)

        val etPark = engine.evaluateComposing(
            language = Language.EN,
            typedWord = "park",
            taps = tapsFor(engine, Language.EN, "park"),
            recentWords = listOf("tere", "minu", "sõber"),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertEquals("Pärk", etPark.autoCommitCandidate?.text)
    }

    @Test
    fun oovComposingAndWordUnderCursorShowSmartQuickAddChipWithoutRawPrefixEcho() {
        val personal = PersonalDictionary(backingPrefs = null)
        val engine = newEngine(personal)

        // 1. Pure OOV word with 0 dictionary candidates returns single centered [«квазитроник»]
        val zeroCandOov = "квазитроник"
        assertFalse(engine.isKnownDictionaryWord(Language.RU, zeroCandOov))
        val zeroEval = engine.evaluateComposing(
            language = Language.RU,
            typedWord = zeroCandOov,
            taps = tapsFor(engine, Language.RU, zeroCandOov),
            recentWords = emptyList(),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
        )
        assertFalse("Zero-candidate OOV word must still offer «word» chip", zeroEval.isEmpty)
        assertNull(zeroEval.autoCommitCandidate)
        assertEquals(0, zeroEval.centerIndex)
        assertEquals(1, zeroEval.slots.size)
        assertEquals("«$zeroCandOov»", zeroEval.slots[0].text)
        assertEquals(zeroCandOov, zeroEval.slots[0].rawCommitText)
        assertTrue(zeroEval.slots[0].isLiteralKeep)

        // Incognito / locked learningAllowed=false suppresses «word» when shouldAutoCorrect=false
        // while keeping «word» literal escape when shouldAutoCorrect=true
        val zeroIncog = engine.evaluateComposing(
            language = Language.RU,
            typedWord = zeroCandOov,
            taps = tapsFor(engine, Language.RU, zeroCandOov),
            recentWords = emptyList(),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
            learningAllowed = false,
        )
        assertTrue(zeroIncog.isEmpty)

        val autoIncog = engine.evaluateComposing(
            language = Language.EN,
            typedWord = "aitah",
            taps = tapsFor(engine, Language.EN, "aitah"),
            recentWords = emptyList(),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
            learningAllowed = false,
        )
        assertEquals("aitäh", autoIncog.autoCommitCandidate?.text)
        assertEquals("«aitah»", autoIncog.slots[0].text)

        // 2. OOV word with fuzzy candidates (no 0-edit prefix completions) places «word» at slot 0
        // and keeps primary repair in center slot 1
        val fuzzyOov = "крамиров"
        assertFalse(engine.isKnownDictionaryWord(Language.RU, fuzzyOov))
        val fuzzyEval = engine.evaluateComposing(
            language = Language.RU,
            typedWord = fuzzyOov,
            taps = tapsFor(engine, Language.RU, fuzzyOov),
            recentWords = emptyList(),
            autoCorrectEnabled = false,
            restoreRussianYoEnabled = true,
        )
        assertNull(fuzzyEval.autoCommitCandidate)
        assertEquals("«$fuzzyOov»", fuzzyEval.slots[0].text)
        assertTrue(fuzzyEval.slots[0].isLiteralKeep)
        assertTrue("Expected fuzzy repair candidates alongside «$fuzzyOov»", fuzzyEval.slots.size >= 2)
        assertEquals(1, fuzzyEval.centerIndex)
        assertFalse(fuzzyEval.slots[1].isLiteralKeep)

        // 3. Word-under-cursor on unknown prefix token ("клави" while "клавиатура" exists) shows «клави»
        // whereas actively typing prefix "клави" never echoes «клави»
        assertFalse(engine.isKnownDictionaryWord(Language.RU, "клави"))
        val composingPrefix = engine.evaluateComposing(
            language = Language.RU,
            typedWord = "клави",
            taps = tapsFor(engine, Language.RU, "клави"),
            recentWords = emptyList(),
            autoCorrectEnabled = true,
            restoreRussianYoEnabled = true,
            isWordUnderCursor = false,
        )
        assertFalse(composingPrefix.slots.any { it.isLiteralKeep })
        assertTrue(composingPrefix.slots.any { it.text.startsWith("клавиатур", ignoreCase = true) })

        val cursorPrefix = engine.evaluateComposing(
            language = Language.RU,
            typedWord = "клави",
            taps = tapsFor(engine, Language.RU, "клави"),
            recentWords = emptyList(),
            autoCorrectEnabled = false,
            restoreRussianYoEnabled = true,
            suppressedAutocorrectWord = "клави",
            isWordUnderCursor = true,
        )
        assertNull(cursorPrefix.autoCommitCandidate)
        assertEquals("«клави»", cursorPrefix.slots[0].text)
        assertTrue(cursorPrefix.slots[0].isLiteralKeep)
        assertEquals(1, cursorPrefix.centerIndex)

        // Once saved in PersonalDictionary, «клави» disappears immediately
        personal.learnWord("клави", BinaryLexicon.LANG_RU)
        val savedCursorEval = engine.evaluateComposing(
            language = Language.RU,
            typedWord = "клави",
            taps = tapsFor(engine, Language.RU, "клави"),
            recentWords = emptyList(),
            autoCorrectEnabled = false,
            restoreRussianYoEnabled = true,
            suppressedAutocorrectWord = "клави",
            isWordUnderCursor = true,
        )
        assertFalse(savedCursorEval.slots.any { it.isLiteralKeep })
    }
}
