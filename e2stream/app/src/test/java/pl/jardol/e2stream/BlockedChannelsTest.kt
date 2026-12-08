package pl.jardol.e2stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockedChannelsTest {
    @Test
    fun blockingIsCaseInsensitiveAndKeepsTheOriginalBouquet() {
        val original = BlockedChannel("1:0:1:ABC:", "News", "bouquet:one", "One")
        val changed = BlockedChannel("1:0:1:abc", "News HD", "bouquet:two", "Two")
        val blocked = BlockedChannels.block(emptyList(), original)

        assertTrue(BlockedChannels.contains(blocked, changed.ref))
        assertEquals(listOf(original), BlockedChannels.block(blocked, changed))
        assertEquals(emptyList<BlockedChannel>(), BlockedChannels.unblock(blocked, changed.ref))
    }

    @Test
    fun blockingEligibilityRequiresEncryptionOrAProlongedCurrentPlaybackIssue() {
        val since = 10_000L
        assertTrue(BlockedChannels.canBlock(true, true, 0, since))
        assertFalse(BlockedChannels.canBlock(false, true, 0, since))
        assertFalse(BlockedChannels.canBlock(true, false, since, since + BlockedChannels.PLAYBACK_ISSUE_MS - 1))
        assertTrue(BlockedChannels.canBlock(true, false, since, since + BlockedChannels.PLAYBACK_ISSUE_MS))
        assertFalse(BlockedChannels.canBlock(true, false, 0, since + 60_000))
    }

    @Test
    fun fallbackPrefersPreviousChannelThenHistorySkippingBlockedOnes() {
        val blocked = setOf("1:0:1:B", "1:0:1:C")
        val refs = BlockedChannels.fallbackRefs(
            previousRef = "1:0:1:a:",
            historyRefs = listOf("1:0:1:X:", "1:0:1:A", "1:0:1:c:", "1:0:1:D:"),
            blockedRef = "1:0:1:x",
        ) { ref -> OpenWebif.key(ref) in blocked.map(OpenWebif::key) }

        assertEquals(listOf("1:0:1:a:", "1:0:1:D:"), refs)
    }

    @Test
    fun fallbackUsesHistoryWhenPreviousChannelIsBlockedOrMissing() {
        assertEquals(listOf("1:0:1:D:"),
            BlockedChannels.fallbackRefs("1:0:1:B:", listOf("1:0:1:B:", "1:0:1:D:"), "1:0:1:X:") { it == "1:0:1:B:" })
        assertEquals(emptyList<String>(),
            BlockedChannels.fallbackRefs(null, listOf("1:0:1:X:"), "1:0:1:x") { false })
    }
}
