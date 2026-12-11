package pl.jardol.e2stream.desktop

internal object BouquetOrder {
    fun arrange(bouquets: List<Bouquet>, order: List<String>): List<Bouquet> {
        if (order.isEmpty()) return bouquets
        val rank = order.distinct().withIndex().associate { it.value to it.index }
        val result = bouquets.filter { it.ref in rank }.sortedBy { rank.getValue(it.ref) }.toMutableList()
        var previous: Bouquet? = null
        for (bouquet in bouquets) {
            if (bouquet.ref !in rank) {
                val index = previous?.let { result.indexOf(it) + 1 } ?: 0
                result.add(index, bouquet)
            }

            previous = bouquet
        }
        return result
    }

    fun move(bouquets: List<Bouquet>, ref: String, delta: Int): List<String> {
        val result = bouquets.map { it.ref }.toMutableList()
        val from = result.indexOf(ref)
        if (from < 0) return result
        val to = (from + delta).coerceIn(0, result.lastIndex)
        if (from != to) result.add(to, result.removeAt(from))
        return result
    }
}

internal object ChannelNumbering {
    val modes = listOf("decoder", "auto", "100", "1000")

    fun step(mode: String, visibleCounts: Collection<Int>): Int = when (mode) {
        "100" -> 100
        "1000" -> 1000
        "auto" -> if (visibleCounts.any { it > 99 }) 1000 else 100
        else -> 0
    }

    fun apply(channels: List<Channel>, bouquetIndex: Int, step: Int): List<Channel> {
        if (step == 0) return channels
        return channels.mapIndexed { index, channel ->
            val position = index + 1
            channel.copy(number = if (bouquetIndex >= 0 && position < step) (bouquetIndex + 1) * step + position else 0)
        }
    }

    fun target(number: Int, step: Int): Pair<Int, Int>? {
        if (step <= 0 || number <= 0) return null
        val bouquet = number / step - 1
        val index = number % step - 1
        return if (bouquet >= 0 && index >= 0) bouquet to index else null
    }
}
