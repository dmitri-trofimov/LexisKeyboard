package dev.vibecoder.androidkeyboard

import org.junit.Assert.assertEquals
import org.junit.Test

class InputControllerTest {

    @Test
    fun computeDeleteLengthHandlesAsciiCyrillicAndSurrogatePairs() {
        assertEquals(0, InputController.computeDeleteLength(null))
        assertEquals(0, InputController.computeDeleteLength(""))
        assertEquals(1, InputController.computeDeleteLength("hello"))
        assertEquals(1, InputController.computeDeleteLength("приветё"))
        // Single surrogate-pair emoji (2 UTF-16 code units)
        assertEquals(2, InputController.computeDeleteLength("hi 😀"))
        // ZWJ family emoji cluster deleted as one unit
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        assertEquals(family.length, InputController.computeDeleteLength("ok $family"))
    }
}
