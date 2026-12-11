package pl.jardol.e2stream.desktop

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VisibleBackgroundsTest {
    @Test
    fun onlyUnprotectedOrphanOrBlockedBuffersAreDropped() {
        val visible = setOf("A")
        val blocked = setOf("A")
        assertTrue(canDropBackground("A", visible, blocked, null, false, 0))
        assertTrue(canDropBackground("B", visible, blocked, null, false, 0))
        assertFalse(canDropBackground("A", visible, emptySet(), null, false, 0))
        assertFalse(canDropBackground("B", visible, blocked, "B", false, 0))
        assertFalse(canDropBackground("B", visible, blocked, null, true, 0))
        assertFalse(canDropBackground("B", visible, blocked, null, false, 1))
    }
}
