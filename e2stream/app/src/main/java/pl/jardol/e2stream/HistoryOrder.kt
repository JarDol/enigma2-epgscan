package pl.jardol.e2stream

internal object HistoryOrder {
    fun display(
        history: List<Pair<String, String>>,
        current: Pair<String, String>?,
        pip: List<Pair<String, String>>,
    ): List<Pair<String, String>> {
        val rows = LinkedHashMap<String, Pair<String, String>>()
        history.forEach { (ref, name) -> rows.putIfAbsent(OpenWebif.key(ref), ref to name) }
        current?.let { (ref, name) -> rows.putIfAbsent(OpenWebif.key(ref), ref to name) }
        pip.forEach { (ref, name) -> rows.putIfAbsent(OpenWebif.key(ref), ref to name) }

        val currentKey = current?.first?.let(OpenWebif::key)
        val pipKeys = pip.mapTo(HashSet()) { OpenWebif.key(it.first) }
        val previous = rows.values.filter { (ref, _) ->
            OpenWebif.key(ref) != currentKey && OpenWebif.key(ref) !in pipKeys
        }.asReversed()
        val currentRow = currentKey?.let(rows::get)?.let(::listOf).orEmpty()
        val pipRows = pip.mapNotNull { (ref, _) -> rows[OpenWebif.key(ref)] }
            .distinctBy { OpenWebif.key(it.first) }
            .filter { OpenWebif.key(it.first) != currentKey }
        return previous + currentRow + pipRows
    }

    fun append(history: List<Pair<String, String>>, ref: String, name: String, max: Int): List<Pair<String, String>> {
        if (ref.isBlank() || history.any { OpenWebif.key(it.first) == OpenWebif.key(ref) }) return history
        return history.take((max - 1).coerceAtLeast(0)) + listOf(ref to name).take(max.coerceAtLeast(0))
    }

    fun selectedIndex(refs: List<String>, selectedRef: String?): Int {
        if (selectedRef == null) return 0
        val key = OpenWebif.key(selectedRef)
        return refs.indexOfFirst { OpenWebif.key(it) == key }.coerceAtLeast(0)
    }
}
