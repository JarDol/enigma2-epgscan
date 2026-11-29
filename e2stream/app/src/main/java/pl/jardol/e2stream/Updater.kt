package pl.jardol.e2stream

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Aktualizacja z GitHub Releases (JarDol/enigma2-epgscan, wydania e2stream-X.Y.Z). Metody sieciowe poza wątkiem UI. */
object Updater {

    private const val API = "https://api.github.com/repos/JarDol/enigma2-epgscan/releases?per_page=50"

    data class Info(val version: String, val url: String, val name: String, val prerelease: Boolean)
    internal data class Asset(val name: String, val url: String)
    internal data class Release(val tag: String, val prerelease: Boolean, val draft: Boolean, val assets: List<Asset>)
    enum class Variant(val suffix: String) {
        EXO("exo"), VLC32("vlc32"), VLC64("vlc64"), UNIVERSAL("");

        companion object {
            fun installed(): Variant = when (BuildConfig.APK_VARIANT) {
                "exo" -> EXO
                "vlc32" -> VLC32
                "vlc64" -> VLC64
                else -> UNIVERSAL
            }

            fun vlcForAbis(abis: List<String>): Variant? = abis.firstNotNullOfOrNull {
                when (it) {
                    "arm64-v8a" -> VLC64
                    "armeabi-v7a" -> VLC32
                    else -> null
                }
            }
        }
    }

    fun releases(channel: String = "stable", variant: Variant = Variant.installed()): List<Info> {
        val c = URL(API).openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 10000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "E2Stream")
        try {
            if (c.responseCode != 200) throw IOException("GitHub HTTP ${c.responseCode}")
            return parseReleases(c.inputStream.bufferedReader().use { it.readText() }, channel, variant)
        } finally {
            c.disconnect()
        }
    }

    /**
     * Najwyższa wersja, której Release ma plik e2stream-<wersja>.apk.
     * Puste / zapasowe Release'y (bez pasującego pliku) są pomijane.
     */
    fun latest(channel: String = "stable"): Info? = releases(channel).firstOrNull()

    internal fun parseReleases(json: String, channel: String, variant: Variant = Variant.installed()): List<Info> {
        val arr = JSONArray(json)
        val releases = ArrayList<Release>()
        for (r in 0 until arr.length()) {
            val js = arr.optJSONObject(r) ?: continue
            val assets = js.optJSONArray("assets") ?: continue
            val parsedAssets = ArrayList<Asset>()
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                parsedAssets += Asset(asset.optString("name"), asset.optString("browser_download_url"))
            }
            releases += Release(
                js.optString("tag_name"),
                js.optBoolean("prerelease"),
                js.optBoolean("draft"),
                parsedAssets,
            )
        }
        return selectReleases(releases, channel, variant)
    }

    internal fun selectReleases(releases: List<Release>, channel: String, variant: Variant = Variant.UNIVERSAL): List<Info> {
        return releases.mapNotNull { release ->
            if (release.draft || (release.prerelease && channel != "beta") || !release.tag.startsWith("e2stream-")) return@mapNotNull null
            val version = release.tag.removePrefix("e2stream-").removePrefix("v")
            val suffix = if (variant == Variant.UNIVERSAL) "" else "-${variant.suffix}"
            val apk = release.assets.firstOrNull { it.name == "e2stream-$version$suffix.apk" && it.url.isNotBlank() }
                ?: return@mapNotNull null
            Info(version, apk.url, apk.name, release.prerelease)
        }.distinctBy { it.version }.sortedWith { a, b -> compareVersions(b.version, a.version) }
    }

    /** Porównanie wersji semver, także prerelease w formacie X.Y.Z-beta.N. */
    fun newer(a: String, b: String): Boolean = compareVersions(a, b) > 0

    private fun compareVersions(a: String, b: String): Int {
        fun parts(value: String): Pair<List<Int>, List<String>?> {
            val split = value.removePrefix("v").split('-', limit = 2)
            val numbers = split[0].split('.').map { it.toIntOrNull() ?: 0 }
            val pre = split.getOrNull(1)?.split('.')
            return numbers to pre
        }
        val (aNumbers, aPre) = parts(a)
        val (bNumbers, bPre) = parts(b)
        for (i in 0 until maxOf(aNumbers.size, bNumbers.size)) {
            val diff = aNumbers.getOrElse(i) { 0 }.compareTo(bNumbers.getOrElse(i) { 0 })
            if (diff != 0) return diff
        }
        if (aPre == null || bPre == null) return when {
            aPre == null && bPre == null -> 0
            aPre == null -> 1
            else -> -1
        }
        for (i in 0 until maxOf(aPre.size, bPre.size)) {
            if (i >= aPre.size) return -1
            if (i >= bPre.size) return 1
            val left = aPre[i]
            val right = bPre[i]
            val leftNum = left.toIntOrNull()
            val rightNum = right.toIntOrNull()
            val diff = when {
                leftNum != null && rightNum != null -> leftNum.compareTo(rightNum)
                leftNum != null -> -1
                rightNum != null -> 1
                else -> left.compareTo(right)
            }
            if (diff != 0) return diff
        }
        return 0
    }

    /** Pobranie z ponowieniem: tuż po wydaniu plik na GitHubie bywa jeszcze niegotowy — do 3 prób co ~10 s. */
    fun download(ctx: Context, info: Info, progress: (Int?) -> Unit): File {
        var last: IOException? = null
        for (i in 1..3) {
            progress(null)
            try { return downloadOnce(ctx, info, progress) } catch (e: IOException) {
                last = e
                AppLog.i("aktualizacja: próba $i z 3 nieudana (${e.message})" + if (i < 3) " — ponawiam za 10 s" else "")
                progress(null)
                if (i < 3) Thread.sleep(10_000)
            }
        }
        throw last ?: IOException("Pobieranie nieudane")
    }

    private fun downloadOnce(ctx: Context, info: Info, progress: (Int?) -> Unit): File {
        // poprzednie pobrane APK (~100 MB każdy) nie zostają w pamięci podręcznej
        for (d in listOfNotNull(ctx.externalCacheDir, ctx.cacheDir).distinct())
            d.listFiles { f -> f.name.startsWith("e2stream-") && (f.name.endsWith(".apk") || f.name.endsWith(".apk.part")) }?.forEach { it.delete() }
        val dir = ctx.externalCacheDir ?: ctx.cacheDir
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Nie można utworzyć katalogu pobierania")
        val out = File(dir, info.name)
        val temp = File(dir, "${info.name}.part")
        temp.delete()
        var url = URL(info.url)
        var c: HttpURLConnection
        var hops = 0
        while (true) {
            c = url.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 8000
            c.readTimeout = 20000
            c.setRequestProperty("User-Agent", "E2Stream")
            val code = c.responseCode
            if (code in 300..399 && hops < 5) {
                val loc = c.getHeaderField("Location") ?: throw IOException("Brak przekierowania")
                c.disconnect()
                url = URL(url, loc)
                hops++
                continue
            }
            if (code != 200) {
                c.disconnect()
                throw IOException("HTTP $code")
            }
            break
        }
        try {
            val total = c.getHeaderField("Content-Length")?.toLongOrNull() ?: c.contentLength.toLong()
            var sum = 0L
            c.inputStream.use { input ->
                temp.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        sum += n
                        if (total > 0) {
                            val pct = (sum * 100 / total).toInt()
                            if (pct != lastPct) { lastPct = pct; progress(pct) }
                        }
                    }
                }
            }
            if (sum == 0L) throw IOException("Pobrany plik jest pusty")
            if (total > 0 && sum != total) throw IOException("Niekompletne pobranie APK: $sum z $total bajtów")
            val archive = ctx.packageManager.getPackageArchiveInfo(temp.absolutePath, 0)
                ?: throw IOException("Pobrany plik nie jest poprawnym APK")
            if (archive.packageName != ctx.packageName) throw IOException("Nieprawidłowy pakiet APK: ${archive.packageName}")
            if (archive.versionName != info.version) throw IOException("Nieprawidłowa wersja APK: ${archive.versionName}, oczekiwano ${info.version}")
            if (out.exists() && !out.delete()) throw IOException("Nie można zastąpić poprzedniego pliku APK")
            if (!temp.renameTo(out)) throw IOException("Nie można przygotować pliku APK do instalacji")
            AppLog.i("aktualizacja: APK zweryfikowany package=${archive.packageName} version=${archive.versionName} bytes=$sum")
        } finally {
            c.disconnect()
        }
        return out
    }

    /** Uruchamia instalator. Zwraca false, gdy trzeba najpierw zezwolić na instalację z nieznanych źródeł. */
    fun install(ctx: Context, apk: File): Boolean {
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            try {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) { }
            return false
        }
        val uri = if (Build.VERSION.SDK_INT >= 24) {
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        } else {
            Uri.fromFile(apk)
        }
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
        return true
    }
}
