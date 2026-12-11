package pl.jardol.e2stream.desktop

internal enum class ListInputAction(val label: String, val key: VirtualRemoteKey?) {
    NONE("Bez akcji", null),
    UP("W górę", VirtualRemoteKey.UP),
    DOWN("W dół", VirtualRemoteKey.DOWN),
    PREVIOUS("Poprzedni bukiet / sekcja", VirtualRemoteKey.LEFT),
    NEXT("Następny bukiet / sekcja", VirtualRemoteKey.RIGHT),
    PAGE_UP("Strona w górę", VirtualRemoteKey.CHANNEL_UP),
    PAGE_DOWN("Strona w dół", VirtualRemoteKey.CHANNEL_DOWN),
    EVENT("Opis audycji", VirtualRemoteKey.INFO),
    EPG("EPG kanału", VirtualRemoteKey.GUIDE),
    PIP("Dodaj do PiP", null),
    WATCH("Odtwórz", VirtualRemoteKey.OK),
    CLOSE("Zamknij", VirtualRemoteKey.BACK),
}

internal object ListInputMap {
    val fixed = setOf(
        VirtualRemoteKey.OK, VirtualRemoteKey.BACK, VirtualRemoteKey.HOME, VirtualRemoteKey.POWER,
        VirtualRemoteKey.VOLUME_UP, VirtualRemoteKey.VOLUME_DOWN, VirtualRemoteKey.MUTE, VirtualRemoteKey.ACTIVATE,
    ) +
        VirtualRemoteKey.entries.filter { it.ordinal in VirtualRemoteKey.DIGIT_0.ordinal..VirtualRemoteKey.DIGIT_9.ordinal }

    fun parse(encoded: String): Map<VirtualRemoteKey, ListInputAction> = buildMap {
        encoded.split(',').forEach { part ->
            val pair = part.split('=')
            if (pair.size == 2) {
                val key = VirtualRemoteKey.entries.firstOrNull { it.name == pair[0] && it !in fixed }
                val action = ListInputAction.entries.firstOrNull { it.name == pair[1] }
                if (key != null && action != null) put(key, action)
            }
        }
    }

    fun encode(map: Map<VirtualRemoteKey, ListInputAction>): String =
        map.entries.sortedBy { it.key.ordinal }.joinToString(",") { "${it.key.name}=${it.value.name}" }
}
