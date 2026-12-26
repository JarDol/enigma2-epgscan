package pl.jardol.e2stream

import java.util.Locale
import java.util.MissingResourceException

internal object AudioTrackLabels {
    private val languageAliases by lazy {
        buildMap {
            for (code in Locale.getISOLanguages()) {
                val locale = Locale(code)
                put(code.lowercase(Locale.ROOT), code)
                try {
                    put(locale.isO3Language.lowercase(Locale.ROOT), code)
                } catch (_: MissingResourceException) {
                }
                locale.getDisplayLanguage(Locale.ENGLISH)
                    .takeIf { it.isNotBlank() }
                    ?.lowercase(Locale.ROOT)
                    ?.let { put(it, code) }
                locale.getDisplayLanguage(Locale("pl"))
                    .takeIf { it.isNotBlank() }
                    ?.lowercase(Locale.ROOT)
                    ?.let { putIfAbsent(it, code) }
            }
            put("ger", "de"); put("fre", "fr"); put("cze", "cs"); put("slo", "sk"); put("dut", "nl")
        }
    }

    fun languageCode(value: String?): String {
        val language = value.orEmpty().trim().lowercase(Locale.ROOT)
            .substringBefore(',').substringBefore('-').substringBefore('_')
        return languageAliases[language] ?: language.takeIf { it.isNotBlank() } ?: "?"
    }

    fun preferredLanguages(value: String): List<String> =
        value.split(",").map { languageCode(it) }.filter { it != "?" }.distinct()

    fun preferredVlcLanguages(value: String): List<String> =
        preferredLanguages(value).map { code ->
            try {
                Locale(code).isO3Language.lowercase(Locale.ROOT)
            } catch (_: MissingResourceException) {
                code
            }
        }.distinct()

    fun label(language: String?, codec: String?, channels: Int): String = buildList {
        add(languageCode(language))
        codecName(codec)?.let(::add)
        if (channels > 0) add("${channels}ch")
    }.joinToString(" ")

    private val bracketLanguage = Regex("""\[([^\[\]]+)]\s*$""")
    private val genericName = Regex("""^(ścieżka|sciezka|track|audio|dźwięk)\s*\d*$""", RegexOption.IGNORE_CASE)
    private val original = setOf("ory", "qaa", "org", "original", "oryginalna", "oryginalny", "oryginał")

    fun languageFromDescription(description: String): String? =
        bracketLanguage.find(description)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }

    fun displayLanguageCode(language: String?, description: String): String {
        val code = languageCode(language)
        return if (code != "?") code else languageCode(languageFromDescription(description)
            ?: languageAliases[description.trim().lowercase(Locale.ROOT)])
    }

    fun displayLabel(
        language: String?, codec: String?, channels: Int, description: String?,
        locale: Locale, originalLabel: String, unknownLabel: String, audioDescription: String,
        describesVideo: Boolean = false,
        descriptionLabel: (String) -> String = { it },
    ): String {
        val code = displayLanguageCode(language, description.orEmpty())
        val languageName = when {
            code == "?" -> null
            code in original -> originalLabel
            else -> Locale(code).getDisplayLanguage(locale).takeIf { it.isNotBlank() }
                ?.replaceFirstChar { it.titlecase(locale) }
        }
        val extra = description.orEmpty().replace(bracketLanguage, "").trim().trimEnd('-', '–', ' ').trim()
            .takeIf { it.isNotBlank() && !genericName.matches(it) && languageCode(it) != code }
            ?.let(descriptionLabel)
        return buildList {
            languageName?.let(::add)
            if (extra != null && extra != languageName) add(extra) else if (describesVideo) add(audioDescription)
            listOfNotNull(codecName(codec), if (channels > 0) "${channels}ch" else null)
                .takeIf { it.isNotEmpty() }?.joinToString(" ")?.let(::add)
        }.ifEmpty { listOf(unknownLabel) }.joinToString("  •  ")
    }

    fun codecName(codec: String?): String? {
        val value = codec.orEmpty().lowercase(Locale.ROOT).replace("-", "").trim()
        return when (value) {
            "audio/ac3", "ac3", "a52" -> "AC3"
            "audio/eac3", "audio/eac3joc", "eac3", "ec3" -> "E-AC3"
            "audio/ac4", "ac4" -> "AC4"
            "audio/mpeg", "audio/mpeg-l1", "audio/mpeg-l2", "audio/mpegl1", "audio/mpegl2",
            "mpga", "mp2a", "mp2", "mp3" -> "MPEG"
            "audio/aac", "audio/mp4alatm", "aac", "mp4a", "latm" -> "AAC"
            "audio/vnd.dts", "audio/vnd.dts.hd", "audio/vnd.dts.uhd", "dts", "dtshd" -> "DTS"
            "audio/opus", "opus" -> "Opus"
            "audio/flac", "flac" -> "FLAC"
            else -> codec?.trim()?.takeIf { it.isNotBlank() }?.substringAfter('/')?.uppercase(Locale.ROOT)
        }
    }

    /** Powtarzające się etykiety w menu dostają numer: „Angielski (1)”, „Angielski (2)”. */
    fun numberDuplicates(labels: List<String>): List<String> {
        val total = labels.groupingBy { it }.eachCount()
        val seen = HashMap<String, Int>()
        return labels.map { label ->
            if ((total[label] ?: 0) < 2) label
            else {
                val n = (seen[label] ?: 0) + 1
                seen[label] = n
                val parts = label.split("  •  ")
                (listOf("${parts.first()} ($n)") + parts.drop(1)).joinToString("  •  ")
            }
        }
    }
}
