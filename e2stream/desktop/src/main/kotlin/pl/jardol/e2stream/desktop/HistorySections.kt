package pl.jardol.e2stream.desktop

internal object HistorySections {
    const val HISTORY = "e2stream:historia"
    val defaults = listOf(HISTORY, REC_BOUQUET, LOCAL_REC_BOUQUET)

    fun ordered(order: List<String>): List<String> =
        (order.filter { it in defaults }.distinct() + defaults.filterNot { it in order }).distinct()

    fun visible(order: List<String>, hidden: Set<String>): List<String> =
        ordered(order).filter { it == HISTORY || it !in hidden }

    fun next(order: List<String>, hidden: Set<String>, current: String, delta: Int): String {
        val sections = visible(order, hidden)
        val index = sections.indexOf(current).coerceAtLeast(0)
        return sections[(index + delta).mod(sections.size)]
    }

    fun label(ref: String): String = when (ref) {
        REC_BOUQUET -> "Nagrania"
        LOCAL_REC_BOUQUET -> "Nagrania lokalne"
        else -> "Historia kanałów"
    }
}
