package dev.vibecoder.lexiskeyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateStoreTest {

    private class MemoryStorage(initial: String? = null) : TemplateStore.Storage {
        var json: String? = initial
        var writeCount: Int = 0

        override fun read(): String? = json

        override fun write(json: String) {
            this.json = json
            writeCount++
        }
    }

    @Test
    fun addsNewestOnTopPreservesWhitespaceUpdatesInPlaceAndPersistsAcrossReload() {
        val backing = MemoryStorage()
        val store = TemplateStore(storage = backing)

        assertNull(store.addTemplate(""))
        assertNull(store.addTemplate("   \n\t  "))
        assertTrue(store.entries.isEmpty())

        val first = store.addTemplate("Padriku tee 16/3 - 3, Tallinn, 11912")
        assertNotNull(first)
        assertEquals("", first!!.title)
        val second = store.addTemplate("\nBest regards,\nDmitri ", rawTitle = "  Signature \n EN  ")
        assertNotNull(second)
        assertEquals("Signature EN", second!!.title)

        // Newest template sits at index 0; intentional leading newline & trailing space stay intact
        assertEquals(
            listOf("\nBest regards,\nDmitri ", "Padriku tee 16/3 - 3, Tallinn, 11912"),
            store.entries.map { it.text },
        )
        assertEquals(listOf("Signature EN", ""), store.entries.map { it.title })

        // Editing in place (body or title-only) preserves slot order and id, and rejects blank body edits
        assertFalse(store.updateTemplate(first.id, "   ", rawTitle = "Home"))
        assertTrue(store.updateTemplate(first.id, "Padriku tee 16/3 - 3, Tallinn, 11912, Estonia", rawTitle = "Home"))
        assertEquals(
            listOf("\nBest regards,\nDmitri ", "Padriku tee 16/3 - 3, Tallinn, 11912, Estonia"),
            store.entries.map { it.text },
        )
        assertEquals(listOf("Signature EN", "Home"), store.entries.map { it.title })
        assertEquals(listOf(second.id, first.id), store.entries.map { it.id })

        // Legacy JSON entries without "title" load backward-compatibly with empty title
        val legacy = MemoryStorage("""[{"id":7,"text":"EE902200221022847460"}]""")
        val migrated = TemplateStore(storage = legacy)
        assertEquals(listOf(TemplateEntry(id = 7L, text = "EE902200221022847460", title = "")), migrated.entries)

        // Separate process/instance reading the same storage restores exact order, titles, ids, and nextId
        val reloaded = TemplateStore(storage = backing)
        assertEquals(store.entries, reloaded.entries)
        val third = reloaded.addTemplate("third@example.com")
        assertNotNull(third)
        assertTrue(third!!.id > second.id)
    }

    @Test
    fun supportsDragMoveDeleteAndSnackbarUndoRestoreAtExactSlot() {
        val backing = MemoryStorage()
        val store = TemplateStore(storage = backing)

        val a = store.addTemplate("A")!!
        val b = store.addTemplate("B")!!
        val c = store.addTemplate("C")!!
        val d = store.addTemplate("D")!!
        // Current order: [D, C, B, A]
        assertEquals(listOf("D", "C", "B", "A"), store.entries.map { it.text })

        // Dragging "D" (0) down to index 2 -> [C, B, D, A]
        assertTrue(store.moveTemplate(0, 2))
        assertEquals(listOf("C", "B", "D", "A"), store.entries.map { it.text })

        // Dragging "A" (3) up to index 0 -> [A, C, B, D]
        assertTrue(store.moveTemplate(3, 0))
        assertEquals(listOf("A", "C", "B", "D"), store.entries.map { it.text })

        // Invalid / no-op moves return false without mutating
        val writesBefore = backing.writeCount
        assertFalse(store.moveTemplate(1, 1))
        assertFalse(store.moveTemplate(-1, 2))
        assertFalse(store.moveTemplate(0, 9))
        assertEquals(writesBefore, backing.writeCount)

        // Delete "C" (at index 1) and restore via Undo back to index 1
        val removed = store.removeTemplate(c.id)
        assertNotNull(removed)
        assertEquals(c, removed!!.first)
        assertEquals(1, removed.second)
        assertEquals(listOf("A", "B", "D"), store.entries.map { it.text })

        assertTrue(store.restoreTemplate(removed.first, removed.second))
        assertEquals(listOf("A", "C", "B", "D"), store.entries.map { it.text })
        // Duplicate restore is ignored safely
        assertFalse(store.restoreTemplate(removed.first, removed.second))
        assertEquals(listOf(a.id, c.id, b.id, d.id), store.entries.map { it.id })
    }

    @Test
    fun enforcesCapacityWithoutSilentEvictionCapsLengthAndAttachesAfterDirectBootUnlock() {
        val backing = MemoryStorage()
        val cappedStore = TemplateStore(storage = backing, maxTemplates = 3, maxTemplateChars = 10)

        assertNotNull(cappedStore.addTemplate("1111111111EXTRA"))
        assertEquals("1111111111", cappedStore.entries.single().text)
        assertNotNull(cappedStore.addTemplate("two"))
        assertNotNull(cappedStore.addTemplate("three"))
        assertFalse(cappedStore.canAddMore)

        // Adding past maxTemplates refuses instead of silently evicting user's saved template
        assertNull(cappedStore.addTemplate("four"))
        assertEquals(listOf("three", "two", "1111111111"), cappedStore.entries.map { it.text })

        // Direct Boot: starts unattached (empty) before first unlock, then attaches seamlessly on unlock
        val directBootStore = TemplateStore(storage = null, maxTemplates = 3, maxTemplateChars = 10)
        assertTrue(directBootStore.entries.isEmpty())
        assertTrue(directBootStore.attachStorage(backing))
        assertFalse(directBootStore.attachStorage(backing))
        assertEquals(listOf("three", "two", "1111111111"), directBootStore.entries.map { it.text })

        // Truncation never leaves an unpaired trailing high surrogate when an emoji straddles maxChars
        assertEquals("123456789", TemplateStore.capLength("123456789\uD83D\uDE80", maxChars = 10))
        assertEquals("12345678\uD83D\uDE80", TemplateStore.capLength("12345678\uD83D\uDE80X", maxChars = 10))

        // Corrupted storage payload degrades gracefully without crashing
        val corrupted = MemoryStorage("not-valid-json{{{")
        val recovered = TemplateStore(storage = corrupted)
        assertTrue(recovered.entries.isEmpty())
        assertNotNull(recovered.addTemplate("clean"))
        assertEquals(listOf("clean"), recovered.entries.map { it.text })
    }

    @Test
    fun variableHeightFingerDragSwapPreservesContinuousScreenPositionWithoutOscillation() {
        // Item 1 = short 1-line (56 px), Item 2 = tall 3-line (120 px), Item 3 = medium 2-line (80 px)
        val heights = mapOf(1L to 56, 2L to 120, 3L to 80)
        val gap = 4f
        val hyst = 4f
        var order = mutableListOf(1L, 2L, 3L)

        fun layoutTopOf(id: Long): Float {
            var y = 0f
            for (cur in order) {
                if (cur == id) return y
                y += heights.getValue(cur) + gap
            }
            return y
        }

        // Dragging short item 1 downward by +68 px: step over tall item 2 is 124 px, threshold = 62 + 4 = 66 px
        val beforeScreenTop = layoutTopOf(1L) + 68f
        val down = TemplateStore.resolveDragSteps(order, 1L, 68f, heights, gap, hyst)
        assertEquals(listOf(0 to 1), down.moves)
        for ((from, to) in down.moves) {
            order.add(to, order.removeAt(from))
        }
        assertEquals(listOf(2L, 1L, 3L), order)
        val afterScreenTop = layoutTopOf(1L) + down.newOffsetY
        assertEquals("Visual card top under finger must not jump on swap", beforeScreenTop, afterScreenTop, 0.001f)

        // Holding finger stationary on next frame must NOT bounce back across tall item 2
        val steady = TemplateStore.resolveDragSteps(order, 1L, down.newOffsetY, heights, gap, hyst)
        assertTrue("Stationary finger after swap must not oscillate back", steady.moves.isEmpty())

        // Reversing finger upward past the hysteresis band (-12 px -> -68 px < -66 px) recovers original order
        val up = TemplateStore.resolveDragSteps(order, 1L, down.newOffsetY - 12f, heights, gap, hyst)
        assertEquals(listOf(1 to 0), up.moves)
    }
}
