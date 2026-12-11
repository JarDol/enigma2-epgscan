package pl.jardol.e2stream.desktop

internal class PlaybackIssueTracker(private val thresholdMs: Long = 30_000) {
    private var lastFrames = 0L
    private var lastAdvance = 0L
    private var source: Any? = null

    fun reset(now: Long) {
        lastAdvance = now
        lastFrames = 0
        source = null
    }

    fun check(now: Long, player: Any?, frames: Long, paused: Boolean): Boolean {
        if (paused || player == null) {
            reset(now)
            return false
        }
        if (source !== player) {
            source = player
            lastFrames = frames
            if (frames > 0) lastAdvance = now
        } else if (frames != lastFrames) {
            lastFrames = frames
            lastAdvance = now
        }
        return now - lastAdvance >= thresholdMs
    }
}

internal class ScrambleTracker {
    private var hits = 0
    var scrambled = false
        private set

    fun check(packets: Long, encrypted: Long): Boolean {
        if (packets < 200) return scrambled
        val ratio = encrypted.toDouble() / packets
        if (ratio > 0.8) {
            if (++hits >= 2) scrambled = true
        } else if (ratio < 0.2) {
            hits = 0
            scrambled = false
        }
        return scrambled
    }
}

internal fun blockedFallback(
    previous: Channel?,
    history: List<HistoryEntry>,
    blocked: Set<String>,
    current: String,
    visible: Set<String>,
): Channel? =
    (listOfNotNull(previous) + history.map { Channel(0, it.name, it.ref) })
        .firstOrNull { serviceKey(it.ref) in visible && serviceKey(it.ref) !in blocked && serviceKey(it.ref) != serviceKey(current) }
