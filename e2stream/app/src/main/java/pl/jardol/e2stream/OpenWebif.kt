package pl.jardol.e2stream

import android.util.Base64
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Bouquet(val name: String, val ref: String)

data class EpgEvent(
    val id: Int,
    val begin: Long,
    val duration: Long,
    val title: String,
    val shortDesc: String,
    val longDesc: String,
    val sref: String,
    val sname: String,
) {
    val end: Long get() = begin + duration
}

data class DecoderTimer(
    val serviceRef: String,
    val channel: String,
    val title: String,
    val description: String,
    val begin: Long,
    val end: Long,
    val eventId: Int,
    val switchOnly: Boolean,
    val disabled: Boolean,
)

/** Referencja wirtualnego bukietu „Nagrania” (ukrywany jak zwykły bukiet). */
const val REC_BOUQUET = "e2stream:nagrania"
/** Bukiet „Nagrania lokalne” (nagrania z bufora timeshiftu na tym urządzeniu). */
const val REC_LOCAL_BOUQUET = "e2stream:nagrania-lokalne"
/** Bukiet „Historia” — ostatnio oglądane kanały (z ustawień aplikacji, nie z dekodera). */
const val HIST_BOUQUET = "e2stream:historia"

/** Nagranie (albo katalog) na dysku dekodera. */
class Recording(
    val path: String, val title: String, val desc: String, val service: String, val sref: String,
    val begin: Long, val lengthSec: Long, val size: Long, val isDir: Boolean,
)

class Channel(num: Int, val name: String, val ref: String) {
    /** Numer kanału (z dekodera albo z numeracji bukietów — [ChannelNumbering]); 0 — bez numeru. */
    @Volatile
    var num: Int = num
    /** Numer nadany przez dekoder. */
    val decoderNum: Int = num
    /** Pozycja z bukietu „Nagrania” (nie kanał). */
    var rec: Recording? = null
    @Volatile
    var now: String = ""
    @Volatile
    var nowBegin: Long = 0
    @Volatile
    var nowEnd: Long = 0
}

/** Minimalny klient API OpenWebif (OpenPLi). Wywoływać poza wątkiem UI. */
class OpenWebif(private val p: Prefs) {

    companion object {
        /** Klucz do porównywania referencji serwisów (różne formy końcówki ':'). */
        fun key(ref: String) = ref.trim().trimEnd(':').uppercase()

        /** SID z referencji 1:0:T:SID:... (hex). */
        fun sidOf(ref: String): Int? = ref.split(":").getOrNull(3)?.toIntOrNull(16)

        private val ENTITY = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);")
        private val NAMED = mapOf(
            "quot" to "\"", "amp" to "&", "lt" to "<", "gt" to ">", "apos" to "'", "nbsp" to " ",
            "ndash" to "–", "mdash" to "—", "hellip" to "…", "bdquo" to "„", "rdquo" to "”", "ldquo" to "“",
        )

        /** Dekoduje encje HTML (&quot; &amp; &#39; …), które OpenWebif zostawia w tekstach EPG. */
        fun unescape(t: String): String {
            if (!t.contains('&')) return t
            var out = t
            repeat(2) { // także podwójnie zakodowane (&amp;quot;)
                out = ENTITY.replace(out) { m ->
                    val e = m.groupValues[1]
                    when {
                        e.startsWith("#x") || e.startsWith("#X") -> e.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) }
                        e.startsWith("#") -> e.substring(1).toIntOrNull()?.let { String(Character.toChars(it)) }
                        else -> NAMED[e]
                    } ?: m.value
                }
            }
            return out
        }
    }

    fun authHeader(): String? {
        if (p.user.isBlank()) return null
        val raw = "${p.user}:${p.pass}".toByteArray(Charsets.UTF_8)
        return "Basic " + Base64.encodeToString(raw, Base64.NO_WRAP)
    }

    internal fun probe(): DecoderProbe.Result {
        val auth = authHeader()?.let { mapOf("Authorization" to it) } ?: emptyMap()
        val endpoints = mutableListOf(
            DecoderProbe.Endpoint("http://${p.host}:${p.httpPort}/api/about", auth),
        )
        if (p.pluginToken.isNotBlank()) {
            endpoints += DecoderProbe.Endpoint(
                "http://${p.host}:${p.pluginPort}/api/info",
                mapOf("X-E2S-Token" to p.pluginToken),
            )
        }
        return DecoderProbe.check(endpoints)
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun get(path: String): JSONObject {
        val c = URL("http://${p.host}:${p.httpPort}$path").openConnection() as HttpURLConnection
        c.connectTimeout = 5000
        c.readTimeout = 20000
        authHeader()?.let { c.setRequestProperty("Authorization", it) }
        try {
            val code = c.responseCode
            if (code != 200) {
                // treść błędu z OpenWebif (np. ślad wyjątku Pythona) — do logu
                val err = try { c.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } } catch (_: Exception) { null }
                val brief = err?.replace(Regex("<[^>]+>"), " ")?.replace(Regex("\\s+"), " ")?.trim()?.takeLast(300)
                throw IOException("HTTP $code" + (brief?.let { " — $it" } ?: ""))
            }
            val body = c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return JSONObject(body)
        } finally {
            c.disconnect()
        }
    }

    /** Bukiety TV. */
    private fun plugin(): PluginApi? = if (p.pluginOk) PluginApi(p) else null

    /** Bukiety dekodera w kolejności z konfiguracji. */
    fun bouquets(): List<Bouquet> {
        val all = decoderBouquets()
        if (all.isNotEmpty()) {
            val refs = all.map { it.ref }
            if (refs != p.knownBouquets) p.knownBouquets = refs
        }
        return ChannelNumbering.ordered(all, p.bouquetOrder) { it.ref }
    }

    private fun decoderBouquets(): List<Bouquet> {
        plugin()?.let { pa -> try { return pa.bouquets() } catch (e: Exception) { AppLog.i("EPG Scan: bukiety przez OpenWebif ($e)") } }
        val arr = get("/api/getservices").optJSONArray("services") ?: return emptyList()
        val out = ArrayList<Bouquet>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ref = o.optString("servicereference")
            if (ref.isEmpty()) continue
            out.add(Bouquet(unescape(o.optString("servicename", ref)).trim(), ref))
        }
        return out
    }

    /** Kanały bukietu (bez markerów i podkatalogów), ponumerowane według [ChannelNumbering]. */
    fun channels(b: Bouquet): List<Channel> = ChannelNumbering.apply(p, b.ref, decoderChannels(b))

    private fun decoderChannels(b: Bouquet): List<Channel> {
        plugin()?.let { pa -> try { return pa.channels(b) } catch (e: Exception) { AppLog.i("EPG Scan: kanały przez OpenWebif ($e)") } }
        val arr = get("/api/getservices?sRef=" + enc(b.ref)).optJSONArray("services")
            ?: return emptyList()
        val out = ArrayList<Channel>()
        var n = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ref = o.optString("servicereference")
            if (ref.isEmpty()) continue
            val flags = ref.split(":").getOrNull(1)?.toIntOrNull() ?: 0
            if ((flags and 64) != 0) continue // marker
            if ((flags and 1) != 0) continue  // katalog / podbukiet
            n++
            val pos = o.optInt("pos", 0)
            // usługa z alternatywami (flaga 128) — strumieniujemy pierwszą alternatywę
            val playRef = if ((flags and 128) != 0) resolveAlternative(ref) ?: ref else ref
            out.add(Channel(if (pos > 0) pos else n, unescape(o.optString("servicename", ref)).trim(), playRef))
        }
        return out
    }

    private fun resolveAlternative(ref: String): String? = try {
        val arr = get("/api/getservices?sRef=" + enc(ref)).optJSONArray("services")
        var r: String? = null
        if (arr != null) for (i in 0 until arr.length()) {
            val c = arr.optJSONObject(i)?.optString("servicereference") ?: continue
            val f = c.split(":").getOrNull(1)?.toIntOrNull() ?: 0
            if (c.isNotEmpty() && (f and (64 or 128 or 1)) == 0) { r = c; break }
        }
        r
    } catch (_: Exception) { null }

    /** Bieżące audycje dla całego bukietu: klucz(sref) -> tytuł. */
    /** Bieżące audycje bukietu: klucz(sref) -> (tytuł, początek, koniec) w sekundach. */
    fun epgNow(b: Bouquet): Map<String, Triple<String, Long, Long>> {
        val arr = get("/api/epgnow?bRef=" + enc(b.ref)).optJSONArray("events") ?: return emptyMap()
        val m = HashMap<String, Triple<String, Long, Long>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val t = o.str("title")
            val s = o.optString("sref")
            val beg = o.optLong("begin_timestamp")
            if (t.isNotBlank() && t != "None" && s.isNotBlank()) m[key(s)] = Triple(unescape(t), beg, beg + o.optLong("duration_sec"))
        }
        return m
    }

    /** Bieżąca audycja jednego kanału. */
    fun serviceNow(ref: String): String? {
        val arr = get("/api/epgservicenow?sRef=" + enc(ref)).optJSONArray("events") ?: return null
        val o = arr.optJSONObject(0) ?: return null
        return o.str("title").takeIf { it.isNotBlank() }?.let { unescape(it) }
    }

    private fun events(js: JSONObject): List<EpgEvent> {
        val arr = js.optJSONArray("events") ?: return emptyList()
        val out = ArrayList<EpgEvent>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val title = o.str("title")
            if (title.isBlank() || title == "None") continue
            out.add(
                EpgEvent(
                    id = o.optInt("id"),
                    begin = o.optLong("begin_timestamp"),
                    duration = o.optLong("duration_sec"),
                    title = unescape(title),
                    shortDesc = unescape(o.str("shortdesc").takeUnless { it == "None" } ?: ""),
                    longDesc = unescape(o.str("longdesc").takeUnless { it == "None" } ?: ""),
                    sref = o.optString("sref"),
                    sname = unescape(o.optString("sname")),
                )
            )
        }
        return out.sortedBy { it.begin }
    }

    /** Pełny program jednego kanału. */
    fun epgService(ref: String): List<EpgEvent> = events(get("/api/epgservice?sRef=" + enc(ref)))

    /** Wyszukiwanie w EPG po tytule. */
    fun epgSearch(q: String): List<EpgEvent> = events(get("/api/epgsearch?search=" + enc(q)))

    /**
     * Nagranie audycji na dekoderze (timer z EPG): najpierw po identyfikatorze audycji (z marginesami
     * z ustawień Enigmy2), a gdy OpenWebif tego nie przyjmie — z czasem i tytułem audycji.
     */
    fun timerAdd(ref: String, ev: EpgEvent): Pair<Boolean, String> {
        val first = try {
            val js = get("/api/timeraddbyeventid?sRef=" + enc(ref) + "&eventid=" + ev.id)
            js.optBoolean("result") to js.optString("message")
        } catch (e: Exception) {
            false to (e.message ?: e.toString())
        }
        if (first.first) return first
        AppLog.i("nagranie po identyfikatorze audycji nieudane (${first.second}) — z czasem i tytułem")
        val before = 120L
        val after = 300L
        val js = get("/api/timeradd?sRef=" + enc(ref) + "&begin=" + (ev.begin - before) + "&end=" + (ev.end + after) +
            "&name=" + enc(ev.title) + "&description=" + enc(ev.shortDesc.ifBlank { ev.longDesc }.take(200)) +
            "&eit=" + ev.id + "&disabled=0&justplay=0&afterevent=3")
        return js.optBoolean("result") to (js.optString("message") + " (margines 2 min przed, 5 min po)")
    }

    /** Timery nagrań i przełączeń zapisane bezpośrednio na dekoderze. */
    fun decoderTimers(): List<DecoderTimer> {
        val arr = get("/api/timerlist").optJSONArray("timers")
            ?: throw IOException("OpenWebif nie zwrócił listy timerów")
        val out = ArrayList<DecoderTimer>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ref = o.str("serviceref")
            val begin = o.optLong("begin")
            val end = o.optLong("end")
            if (ref.isBlank() || begin <= 0 || end <= begin) continue
            out += DecoderTimer(
                serviceRef = ref,
                channel = unescape(o.str("servicename")),
                title = unescape(o.str("name").ifBlank { o.str("description") }),
                description = unescape(o.str("description")),
                begin = begin,
                end = end,
                eventId = o.optInt("eit"),
                switchOnly = o.bool("justplay"),
                disabled = o.bool("disabled"),
            )
        }
        return out.sortedBy { it.begin }
    }

    /** Usuwa timer zapisany na dekoderze. */
    fun timerDelete(timer: DecoderTimer): Pair<Boolean, String> {
        val eit = if (timer.eventId > 0) "&eit=${timer.eventId}" else ""
        val js = get("/api/timerdelete?sRef=" + enc(timer.serviceRef) +
            "&begin=${timer.begin}&end=${timer.end}$eit")
        val message = js.optString("message").ifBlank { js.optString("error") }.ifBlank { "Brak potwierdzenia z dekodera" }
        return js.optBoolean("result") to message
    }

    /**
     * Nagrania z katalogu [dir] (puste = katalog domyślny dekodera): podkatalogi, potem pliki od najnowszych.
     * Zwraca bieżący katalog i listę.
     */
    fun movies(dir: String): Pair<String, List<Recording>> {
        val js = get("/api/movielist" + if (dir.isNotBlank()) "?dirname=" + enc(dir) else "")
        val cur = js.optString("directory").ifBlank { dir }
        val out = ArrayList<Recording>()
        js.optJSONArray("bookmarks")?.let { b ->
            for (i in 0 until b.length()) {
                val name = b.optString(i).trimEnd('/')
                if (name.isBlank()) continue
                out += Recording(cur.trimEnd('/') + "/" + name + "/", name, "", "", "", 0, 0, 0, true)
            }
        }
        val files = ArrayList<Recording>()
        js.optJSONArray("movies")?.let { m ->
            for (i in 0 until m.length()) {
                val o = m.optJSONObject(i) ?: continue
                val path = o.str("filename")
                if (path.isBlank()) continue
                val len = o.str("length")       // „m:ss” albo „h:mm:ss”
                val parts = len.split(":").mapNotNull { it.trim().toLongOrNull() }
                val lenSec = when (parts.size) { 3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]; 2 -> parts[0] * 60 + parts[1]; else -> 0 }
                val ext = o.str("descriptionExtended")
                val sd = o.str("description")
                files += Recording(
                    path = path,
                    title = unescape(o.str("eventname").ifBlank { path.substringAfterLast('/').substringBeforeLast('.') }),
                    desc = unescape(listOf(sd, ext).filter { it.isNotBlank() }.distinct().joinToString("\n")),
                    service = unescape(o.str("servicename")),
                    sref = o.str("serviceref"),
                    begin = o.optLong("recordingtime"),
                    lengthSec = lenSec,
                    size = o.optLong("filesize"),
                    isDir = false,
                )
            }
        }
        files.sortByDescending { it.begin }
        return cur to (out + files)
    }

    /** Usuwa nagranie z dysku dekodera na podstawie referencji usługi z listy nagrań. */
    fun movieDelete(serviceRef: String): Pair<Boolean, String> {
        val js = get("/api/moviedelete?sRef=" + enc(serviceRef))
        val message = js.optString("message").ifBlank { js.optString("error") }.ifBlank { "Brak potwierdzenia z dekodera" }
        return js.optBoolean("result") to message
    }

    /** Odtwarzanie pliku nagrania przez serwer OpenWebif (z przewijaniem — zakresy HTTP). */
    fun fileUrl(path: String): String = "http://${p.host}:${p.httpPort}/file?file=" + enc(path)

    fun streamUrl(c: Channel): String =
        "http://${p.host}:${p.streamPort}/" + c.ref.replace(" ", "%20")
}

/** Tekst z JSON bez „null” / „None” (OpenWebif zwraca null dla kanałów bez EPG). */
internal fun org.json.JSONObject.str(k: String): String {
    if (isNull(k)) return ""
    val v = optString(k)
    return if (v == "null" || v == "None") "" else v
}

internal fun org.json.JSONObject.bool(k: String): Boolean = when (val value = opt(k)) {
    is Boolean -> value
    is Number -> value.toInt() != 0
    is String -> value == "1" || value.equals("true", ignoreCase = true)
    else -> false
}
