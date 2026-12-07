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
}
