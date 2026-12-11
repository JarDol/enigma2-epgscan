package pl.jardol.e2stream.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BlockedChannelsTest {
    @Test
    fun issueNeedsThirtySecondsWithoutFramesAndIgnoresPause() {
        val tracker = PlaybackIssueTracker()
        val player = Any()
        tracker.reset(1)
        assertFalse(tracker.check(29_999, player, 0, false))
        assertTrue(tracker.check(30_001, player, 0, false))
        assertFalse(tracker.check(30_002, player, 1, false))
        assertFalse(tracker.check(100_000, player, 1, true))
        assertFalse(tracker.check(100_001, player, 1, false))
    }

    @Test
    fun fallbackExcludesBlockedAndCurrentChannels() {
        val entries = listOf(HistoryEntry("a", "A", "b"), HistoryEntry("c", "C", "b"))
        assertEquals("c", blockedFallback(Channel(0, "A", "a"), entries, setOf("A", "B"), "b", setOf("A", "C"))?.ref)
        assertEquals(null, blockedFallback(null, entries, setOf("A", "C"), "b", setOf("A", "C")))
        assertEquals(null, blockedFallback(null, entries, emptySet(), "b", setOf("B")))
    }

    @Test
    fun playerRestartsWithoutFramesDoNotResetProblemTimer() {
        val tracker = PlaybackIssueTracker()
        tracker.reset(1)
        assertFalse(tracker.check(1_000, Any(), 0, false))
        assertFalse(tracker.check(20_000, Any(), 0, false))
        assertTrue(tracker.check(30_001, Any(), 0, false))
    }

    @Test
    fun scrambleRequiresTwoSubstantialSamplesAndClearsOnDecodedData() {
        val tracker = ScrambleTracker()
        assertFalse(tracker.check(199, 199))
        assertFalse(tracker.check(200, 180))
        assertFalse(tracker.check(200, 160))
        assertTrue(tracker.check(200, 180))
        assertTrue(tracker.check(10, 0))
        assertFalse(tracker.check(200, 39))
        assertFalse(tracker.check(200, 180))
        assertFalse(tracker.check(200, 0))
        assertFalse(tracker.check(200, 180))
    }
}
