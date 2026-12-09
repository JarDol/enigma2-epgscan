package pl.jardol.e2stream

internal object HistorySections {
    val DEFAULT_ORDER = listOf(HIST_BOUQUET, REC_BOUQUET, REC_LOCAL_BOUQUET)
    private val allowed = DEFAULT_ORDER.toSet()

    fun ordered(order: List<String>): List<String> =
        (order.filter { it in allowed }.distinct() + DEFAULT_ORDER.filter { it !in order }).distinct()

    fun visible(order: List<String>, hidden: Set<String>): List<String> =
        ordered(order).filter { it == HIST_BOUQUET || it !in hidden }

    fun next(visible: List<String>, current: String, step: Int): String? {
        if (visible.isEmpty()) return null
        val index = visible.indexOf(current).takeIf { it >= 0 } ?: 0
        return visible[(index + step % visible.size + visible.size) % visible.size]
    }

    fun canHideLastTvBouquet(entries: List<Bouquet>, hidden: Set<String>, ref: String): Boolean {
        if (ref in ChannelNumbering.VIRTUAL) return true
        return entries.count { it.ref !in ChannelNumbering.VIRTUAL && it.ref !in hidden && it.ref != ref } > 0
    }
}
