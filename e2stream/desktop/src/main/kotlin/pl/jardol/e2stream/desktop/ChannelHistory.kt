package pl.jardol.e2stream.desktop

import org.json.JSONArray
import org.json.JSONObject

/** Kanał z historii oglądania (ze swoim bukietem — wybór przełącza na ten bukiet). */
internal data class HistoryEntry(val ref: String, val name: String, val bouquet: String)

internal fun historyProgramme(event: EpgEvent?): String? =
    event?.takeIf { it.title.isNotBlank() }?.let { "${EpgTime.range(it.begin, it.end)}  ·  ${it.title}" }

internal data class PlaybackBadge(val pipNumber: Int? = null, val recording: Boolean = false) {
    val text: String get() = "${if (recording) "● " else ""}${pipNumber?.let { "PiP $it" } ?: "B"}"
}

internal fun channelPlaybackBadge(buffered: Boolean, pipNumber: Int?, recording: Boolean = false): PlaybackBadge? =
    if (buffered || pipNumber != null) PlaybackBadge(pipNumber, recording) else null

internal enum class ChannelPipAction { ADD, CLOSE }

internal fun channelPipAction(enabled: Boolean, current: Boolean, inPip: Boolean): ChannelPipAction? = when {
    inPip -> ChannelPipAction.CLOSE
    enabled && !current -> ChannelPipAction.ADD
    else -> null
}

internal fun updateHistoryProgrammes(pick: QuickPick?, tag: String, programmes: List<String?>): QuickPick? =
    if (pick?.tag == tag) pick.copy(details = programmes) else pick

/** Historia oglądanych kanałów ze wszystkich bukietów: najnowszy pierwszy, bez powtórzeń, do [LIMIT]. */
internal object ChannelHistory {
    const val LIMIT = 50
    val LIMITS = listOf(5, 10, 15, 20, 30, 40, 50)

    fun parse(json: String): List<HistoryEntry> = runCatching {
        val array = JSONArray(json)
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val ref = item.optString("ref").takeIf(String::isNotBlank) ?: return@mapNotNull null
            HistoryEntry(ref, item.optString("name").ifBlank { ref }, item.optString("bouquet"))
        }
    }.getOrDefault(emptyList())

    fun encode(entries: List<HistoryEntry>): String = JSONArray().apply {
        entries.forEach { put(JSONObject().put("ref", it.ref).put("name", it.name).put("bouquet", it.bouquet)) }
    }.toString()

    /** Kanał na początek historii (ten sam kanał przeniesiony, nie zdublowany). */
    fun push(json: String, entry: HistoryEntry, limit: Int = LIMIT): String {
        val key = serviceKey(entry.ref)
        val rest = parse(json).filterNot { serviceKey(it.ref) == key }
        return encode((listOf(entry) + rest).take(limit.coerceIn(1, LIMIT)))
    }

    fun addPip(json: String, entry: HistoryEntry, limit: Int = LIMIT): String {
        val key = serviceKey(entry.ref)
        val entries = parse(json)
        val index = entries.indexOfFirst { serviceKey(it.ref) == key }
        return if (index >= 0) {
            encode(entries.mapIndexed { i, previous -> if (i == index) entry else previous }.take(limit.coerceIn(1, LIMIT)))
        } else {
            encode(entries.take((limit.coerceIn(1, LIMIT) - 1).coerceAtLeast(0)) + entry)
        }
    }

    fun ordered(entries: List<HistoryEntry>, buffered: Set<String>, pip: Set<String>): List<HistoryEntry> =
        entries.sortedBy { entry ->
            val key = serviceKey(entry.ref)
            when {
                key in pip -> 1
                key in buffered -> 0
                else -> 2
            }
        }

    fun orderedAroundCurrent(entries: List<HistoryEntry>, current: String?, pip: Map<String, Int>): List<HistoryEntry> {
        val currentKey = current?.let(::serviceKey)
        val unique = entries.distinctBy { serviceKey(it.ref) }
        val previous = unique.filter { serviceKey(it.ref) != currentKey && serviceKey(it.ref) !in pip }.asReversed()
        val selected = unique.firstOrNull { serviceKey(it.ref) == currentKey }
        val pipRows = unique.filter { serviceKey(it.ref) != currentKey && serviceKey(it.ref) in pip }
            .sortedBy { pip[serviceKey(it.ref)] }
        return previous + listOfNotNull(selected) + pipRows
    }

    fun selectedIndex(entries: List<HistoryEntry>, selected: String?, current: String?): Int {
        val key = (selected ?: current)?.let(::serviceKey)
        return entries.indexOfFirst { serviceKey(it.ref) == key }.coerceAtLeast(0)
    }
}
