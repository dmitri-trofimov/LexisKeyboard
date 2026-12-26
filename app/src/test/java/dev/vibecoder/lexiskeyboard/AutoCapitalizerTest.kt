package dev.vibecoder.lexiskeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoCapitalizerTest {

    @Test
    fun effectiveCapsModeRespectsTextFlagsAndSuppressesTechnicalVariations() {
        val sentences = AutoCapitalizer.TYPE_CLASS_TEXT or AutoCapitalizer.TYPE_TEXT_FLAG_CAP_SENTENCES
        val words = AutoCapitalizer.TYPE_CLASS_TEXT or AutoCapitalizer.TYPE_TEXT_FLAG_CAP_WORDS
        val chars = AutoCapitalizer.TYPE_CLASS_TEXT or AutoCapitalizer.TYPE_TEXT_FLAG_CAP_CHARACTERS

        assertEquals(AutoCapitalizer.TYPE_TEXT_FLAG_CAP_SENTENCES, AutoCapitalizer.effectiveCapsMode(sentences))
        assertEquals(AutoCapitalizer.TYPE_TEXT_FLAG_CAP_WORDS, AutoCapitalizer.effectiveCapsMode(words))
        assertEquals(AutoCapitalizer.TYPE_TEXT_FLAG_CAP_CHARACTERS, AutoCapitalizer.effectiveCapsMode(chars))

        // Plain text field without explicit cap flags stays manual (Gboard behavior)
        assertEquals(0, AutoCapitalizer.effectiveCapsMode(AutoCapitalizer.TYPE_CLASS_TEXT))
        assertEquals(0, AutoCapitalizer.effectiveCapsMode(0))
        assertEquals(0, AutoCapitalizer.effectiveCapsMode(KeyboardState.TYPE_CLASS_NUMBER))
        assertEquals(0, AutoCapitalizer.effectiveCapsMode(KeyboardState.TYPE_CLASS_PHONE))

        // Sensitive / technical variations suppress auto-caps even if cap flags are present
        val suppressedVariations = listOf(
            AutoCapitalizer.TYPE_TEXT_VARIATION_URI,
            AutoCapitalizer.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            AutoCapitalizer.TYPE_TEXT_VARIATION_PASSWORD,
            AutoCapitalizer.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            AutoCapitalizer.TYPE_TEXT_VARIATION_FILTER,
            AutoCapitalizer.TYPE_TEXT_VARIATION_PHONETIC,
            AutoCapitalizer.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            AutoCapitalizer.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        )
        for (variation in suppressedVariations) {
            assertEquals(
                "Variation 0x${variation.toString(16)} must suppress auto-caps",
                0,
                AutoCapitalizer.effectiveCapsMode(sentences or variation),
            )
        }
    }

    @Test
    fun sentenceModeCapitalizesAtFieldStartNewlinesAndTerminatorsWithSpace() {
        val mode = AutoCapitalizer.TYPE_TEXT_FLAG_CAP_SENTENCES

        // Field start and whitespace-only prefixes
        assertTrue(AutoCapitalizer.shouldCapitalize("", mode))
        assertTrue(AutoCapitalizer.shouldCapitalize("   ", mode))
        assertTrue(AutoCapitalizer.shouldCapitalize("(", mode))
        assertTrue(AutoCapitalizer.shouldCapitalize("«", mode))

        // Newlines
        assertTrue(AutoCapitalizer.shouldCapitalize("Hello\n", mode))
        assertTrue(AutoCapitalizer.shouldCapitalize("Привет.\n", mode))
        assertTrue(AutoCapitalizer.shouldCapitalize("Привет\n   ", mode))
        assertTrue(AutoCapitalizer.shouldCapitalize("Привет\n«", mode))

        // Standard sentence terminators (. ! ? …) followed by one or more spaces
        assertTrue(AutoCapitalizer.shouldCapitalize("Hello. ", mode))
        assertTrue(AutoCapitalizer.shouldCapitalize("Hello.   ", mode))
        assertTrue(AutoCapitalizer.shouldCapitalize("Привет! ", mode))
        assertTrue(AutoCapitalizer.shouldCapitalize("Как дела? ", mode))
        assertTrue(AutoCapitalizer.shouldCapitalize("Ну… ", mode))
        assertTrue(AutoCapitalizer.shouldCapitalize("Подожди... ", mode))

        // Closing/opening quotes and brackets around sentence boundaries
        assertTrue(AutoCapitalizer.shouldCapitalize("Он сказал «привет!» ", mode))
        assertTrue(AutoCapitalizer.shouldCapitalize("(Готово!) ", mode))
        assertTrue(AutoCapitalizer.shouldCapitalize("He said \"hi.\" ", mode))
        assertTrue(AutoCapitalizer.shouldCapitalize("Привет. «", mode))
        assertTrue(AutoCapitalizer.shouldCapitalize("Привет. (", mode))
    }

    @Test
    fun sentenceModeDoesNotCapitalizeMidWordOrWithoutSpaceAfterTerminator() {
        val mode = AutoCapitalizer.TYPE_TEXT_FLAG_CAP_SENTENCES

        assertFalse(AutoCapitalizer.shouldCapitalize("H", mode))
        assertFalse(AutoCapitalizer.shouldCapitalize("Hello ", mode))
        assertFalse(AutoCapitalizer.shouldCapitalize("Hello.", mode))
        assertFalse(AutoCapitalizer.shouldCapitalize("google.", mode))
        assertFalse(AutoCapitalizer.shouldCapitalize("Привет!", mode))
        assertFalse(AutoCapitalizer.shouldCapitalize("Как?", mode))
        assertFalse(AutoCapitalizer.shouldCapitalize("Ну…", mode))
        assertFalse(AutoCapitalizer.shouldCapitalize("Hello, ", mode))
        assertFalse(AutoCapitalizer.shouldCapitalize("Hello: ", mode))
        assertFalse(AutoCapitalizer.shouldCapitalize("don'", mode))
        assertFalse(AutoCapitalizer.shouldCapitalize("hello\"", mode))
        assertFalse(AutoCapitalizer.shouldCapitalize("Он сказал: «", mode))
        assertFalse(AutoCapitalizer.shouldCapitalize(") ", mode))
    }

    @Test
    fun wordAndCharacterModesFollowAndroidSemantics() {
        val words = AutoCapitalizer.TYPE_TEXT_FLAG_CAP_WORDS
        assertTrue(AutoCapitalizer.shouldCapitalize("", words))
        assertTrue(AutoCapitalizer.shouldCapitalize("John ", words))
        assertTrue(AutoCapitalizer.shouldCapitalize("John (", words))
        assertTrue(AutoCapitalizer.shouldCapitalize("John\n", words))
        assertFalse(AutoCapitalizer.shouldCapitalize("John", words))
        assertFalse(AutoCapitalizer.shouldCapitalize("John.", words))

        val chars = AutoCapitalizer.TYPE_TEXT_FLAG_CAP_CHARACTERS
        assertTrue(AutoCapitalizer.shouldCapitalize("", chars))
        assertTrue(AutoCapitalizer.shouldCapitalize("A", chars))
        assertTrue(AutoCapitalizer.shouldCapitalize("AB12", chars))
    }

    @Test
    fun truncatedWhitespaceOnlyPrefixReturnsIndeterminate() {
        val mode = AutoCapitalizer.TYPE_TEXT_FLAG_CAP_SENTENCES
        assertEquals(
            AutoCapitalizer.Evaluation.INDETERMINATE,
            AutoCapitalizer.evaluate("   ", mode, isPrefixTruncated = true),
        )
        assertEquals(
            AutoCapitalizer.Evaluation.INDETERMINATE,
            AutoCapitalizer.evaluate("(((", mode, isPrefixTruncated = true),
        )
        // Terminators inside a truncated slice still resolve cleanly
        assertEquals(
            AutoCapitalizer.Evaluation.CAPITALIZE,
            AutoCapitalizer.evaluate("long text. ", mode, isPrefixTruncated = true),
        )
    }

    @Test
    fun boundaryCommitDetectorMatchesWhitespaceNewlinesAndOpeningPunctuation() {
        assertTrue(AutoCapitalizer.mayTriggerBoundaryAfterCommit(" "))
        assertTrue(AutoCapitalizer.mayTriggerBoundaryAfterCommit("\n"))
        assertTrue(AutoCapitalizer.mayTriggerBoundaryAfterCommit("("))
        assertTrue(AutoCapitalizer.mayTriggerBoundaryAfterCommit("«"))
        assertFalse(AutoCapitalizer.mayTriggerBoundaryAfterCommit(""))
        assertFalse(AutoCapitalizer.mayTriggerBoundaryAfterCommit("a"))
        assertFalse(AutoCapitalizer.mayTriggerBoundaryAfterCommit("."))
        assertFalse(AutoCapitalizer.mayTriggerBoundaryAfterCommit(","))
    }
}
