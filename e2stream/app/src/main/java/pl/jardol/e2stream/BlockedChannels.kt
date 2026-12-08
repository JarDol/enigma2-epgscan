package pl.jardol.e2stream

internal data class BlockedChannel(
    val ref: String,
    val name: String,
    val bouquetRef: String,
    val bouquetName: String,
)

internal object BlockedChannels {
    const val PLAYBACK_ISSUE_MS = 30_000L

    fun contains(channels: List<BlockedChannel>, ref: String): Boolean {
        val key = OpenWebif.key(ref)
        return key.isNotBlank() && channels.any { OpenWebif.key(it.ref) == key }
    }

    fun block(channels: List<BlockedChannel>, channel: BlockedChannel): List<BlockedChannel> {
        if (channel.ref.isBlank()) return channels
        return if (contains(channels, channel.ref)) channels
        else channels + channel.copy(ref = channel.ref.trim())
    }

    fun unblock(channels: List<BlockedChannel>, ref: String): List<BlockedChannel> {
        val key = OpenWebif.key(ref)
        if (key.isBlank()) return channels
        return channels.filterNot { OpenWebif.key(it.ref) == key }
    }

    /** Kanały do automatycznego przełączenia po blokadzie: najpierw poprzedni, potem historia; bez zablokowanych i powtórzeń. */
    fun fallbackRefs(
        previousRef: String?,
        historyRefs: List<String>,
        blockedRef: String,
        isBlocked: (String) -> Boolean,
    ): List<String> {
        val seen = mutableSetOf(OpenWebif.key(blockedRef))
        return (listOfNotNull(previousRef) + historyRefs).filter { ref ->
            val key = OpenWebif.key(ref)
            key.isNotBlank() && !isBlocked(ref) && seen.add(key)
        }
    }

    fun canBlock(
        isCurrentChannel: Boolean,
        encrypted: Boolean,
        playbackIssueSinceMs: Long,
        nowMs: Long,
    ): Boolean = isCurrentChannel && (encrypted ||
        (playbackIssueSinceMs > 0 && nowMs - playbackIssueSinceMs >= PLAYBACK_ISSUE_MS))
}
