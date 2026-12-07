package pl.jardol.e2stream

/**
 * Kolejność bukietów i numeracja kanałów: numer bukietu wynika z kolejności w konfiguracji
 * (ukryte też mają numer), numer kanału = numer bukietu × zakres (100 albo 1000) + pozycja w bukiecie.
 * Bukiety wirtualne (nagrania, historia) da się przestawiać, ale nie mają numerów.
 */
object ChannelNumbering {
    const val AUTO = "auto"
    const val RANGE_100 = "100"
    const val RANGE_1000 = "1000"
    const val DECODER = "decoder"
    val MODES = listOf(AUTO, RANGE_100, RANGE_1000, DECODER)

    /** Najdłuższy wpisywany numer. */
    const val MAX_DIGITS = 5

    val VIRTUAL = listOf(REC_BOUQUET, REC_LOCAL_BOUQUET, HIST_BOUQUET)

    fun isVirtual(ref: String) = ref in VIRTUAL

    /**
     * Elementy w zapisanej kolejności. Nowe (nieobecne w zapisie) zostają za swoim poprzednikiem
     * z kolejności naturalnej — nowy bukiet z dekodera nie trafia za „Historię”.
     */
    fun <T> ordered(items: List<T>, order: List<String>, ref: (T) -> String): List<T> {
        if (order.isEmpty()) return items
        val rank = HashMap<String, Int>()
        order.forEachIndexed { i, r -> rank.putIfAbsent(r, i) }
        val out = items.filter { ref(it) in rank }.sortedBy { rank.getValue(ref(it)) }.toMutableList()
        var prev: T? = null
        for (item in items) {
            if (ref(item) !in rank) {
                val at = prev?.let { p -> out.indexOf(p) + 1 } ?: 0
                out.add(at, item)
            }
            prev = item
        }
        return out
    }

    fun orderedRefs(decoder: List<String>, order: List<String>): List<String> =
        ordered(decoder.filter { !isVirtual(it) }.distinct() + VIRTUAL, order) { it }

    /** Numery bukietów z dekodera (od 1) w skonfigurowanej kolejności. */
    fun bouquetNumbers(orderedRefs: List<String>): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        for (r in orderedRefs) if (!isVirtual(r) && r !in out) out[r] = out.size + 1
        return out
    }

    /** Zakres numerów na bukiet; 0 — numery z dekodera. */
    fun step(mode: String, counts: Collection<Int>): Int = when (mode) {
        RANGE_100 -> 100
        RANGE_1000 -> 1000
        DECODER -> 0
        else -> if (counts.any { it > 99 }) 1000 else 100
    }

    /** Numer kanału na pozycji [pos] (od 1); 0 — poza zakresem. */
    fun number(bouquetNo: Int, pos: Int, step: Int): Int =
        if (step > 0 && bouquetNo > 0 && pos in 1 until step) bouquetNo * step + pos else 0

    /** Numer → (numer bukietu, pozycja od 1). */
    fun lookup(n: Int, step: Int): Pair<Int, Int>? {
        if (step <= 0 || n <= 0) return null
        val b = n / step
        val pos = n % step
        return if (b > 0 && pos > 0) b to pos else null
    }

    fun label(c: Channel) = if (c.num > 0) c.num.toString() else ""

    fun title(c: Channel) = label(c).let { if (it.isEmpty()) c.name else "$it   ${c.name}" }

    fun step(p: Prefs): Int {
        val known = p.knownBouquets
        val visible = known.filterNot { it in p.hiddenBouquets }.ifEmpty { known }
        val refs = visible.toSet()
        return step(p.channelNumbering, p.bouquetCounts.filterKeys { it in refs }.values)
    }

    fun bouquetNumber(p: Prefs, ref: String): Int = bouquetNumbers(orderedRefs(p.knownBouquets, p.bouquetOrder))[ref] ?: 0

    /** Bukiet o numerze [no] (z dekodera, także ukryty). */
    fun bouquetRef(p: Prefs, no: Int): String? =
        bouquetNumbers(orderedRefs(p.knownBouquets, p.bouquetOrder)).entries.firstOrNull { it.value == no }?.key

    /** Nadaje numery kanałom bukietu (w miejscu) i zapamiętuje liczbę kanałów do trybu automatycznego. */
    fun apply(p: Prefs, bouquetRef: String, list: List<Channel>): List<Channel> {
        if (isVirtual(bouquetRef)) return list
        if (p.bouquetCounts[bouquetRef] != list.size) p.setBouquetCount(bouquetRef, list.size)
        val step = step(p)
        if (step == 0) { list.forEach { it.num = it.decoderNum }; return list }
        val no = bouquetNumber(p, bouquetRef)
        list.forEachIndexed { i, c -> c.num = number(no, i + 1, step) }
        return list
    }
}
