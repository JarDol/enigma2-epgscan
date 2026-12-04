package pl.jardol.e2stream

import android.view.KeyEvent

/** Akcje, które można przypisać klawiszom pilota. */
enum class Act(val labelRes: Int) {
    NONE(R.string.action_none),
    DEFAULT_OK(R.string.action_default_ok),
    CHANNEL_BANNER(R.string.action_banner),
    CHANNEL_LIST(R.string.action_channel_list),
    HISTORY_LIST(R.string.action_history_list),
    EPG_EVENT(R.string.action_event_epg),
    EPG_CHANNEL(R.string.action_channel_epg),
    MULTI_EPG(R.string.action_multi_epg),
    EPG_SEARCH(R.string.action_search),
    AUDIO(R.string.action_audio),
    STATS(R.string.action_stats),
    MENU(R.string.action_menu),
    SETTINGS(R.string.action_settings),
    RECALL(R.string.action_recall),
    CH_UP(R.string.action_channel_up),
    CH_DOWN(R.string.action_channel_down),
    TIMESHIFT(R.string.action_timeshift),
    TS_REWIND(R.string.action_rewind),
    TS_FORWARD(R.string.action_forward),
    TS_LIVE(R.string.action_live),
    RECORD(R.string.action_record),
    RECORDINGS(R.string.action_recordings),
    LOCAL_RECORDINGS(R.string.action_local_recordings),
    BUFFERED(R.string.action_buffered),
    ZAP_TIMERS(R.string.action_zap_timers),
    DECODER_TIMERS(R.string.action_decoder_timers),
    RESTART_CHANNEL(R.string.action_restart_channel),
    BOUQUET_NEXT(R.string.action_bouquet_next),
    BOUQUET_PREV(R.string.action_bouquet_prev),
    ENGINE(R.string.action_engine),
    TUNNELING(R.string.action_tunneling),
    BUFFER_PLAY(R.string.action_buffer_play),
    BG_BUFFER(R.string.action_bg_buffer),
    SEND_LOG(R.string.action_send_log),
    AV_SHIFT(R.string.setting_av_shift),
    PIP_1(R.string.action_pip_1),
    PIP_2(R.string.action_pip_2),
    PIP_3(R.string.action_pip_3),
}

enum class ListAct(val labelRes: Int) {
    NONE(R.string.action_none),
    UP(R.string.list_action_up),
    DOWN(R.string.list_action_down),
    BOUQUET_PREV(R.string.list_action_bouquet_prev),
    BOUQUET_NEXT(R.string.list_action_bouquet_next),
    PAGE_UP(R.string.list_action_page_up),
    PAGE_DOWN(R.string.list_action_page_down),
    EVENT(R.string.list_action_event),
    EPG(R.string.list_action_epg),
    PIP(R.string.list_action_pip),
    WATCH(R.string.list_action_watch),
    CLOSE(R.string.list_action_close),
}

object ListKeyMap {
    val defaults = linkedMapOf(
        KeyEvent.KEYCODE_DPAD_UP to ListAct.UP,
        KeyEvent.KEYCODE_DPAD_DOWN to ListAct.DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT to ListAct.BOUQUET_PREV,
        KeyEvent.KEYCODE_DPAD_RIGHT to ListAct.BOUQUET_NEXT,
        KeyEvent.KEYCODE_PAGE_UP to ListAct.PAGE_UP,
        KeyEvent.KEYCODE_PAGE_DOWN to ListAct.PAGE_DOWN,
        KeyEvent.KEYCODE_CHANNEL_UP to ListAct.PAGE_UP,
        KeyEvent.KEYCODE_CHANNEL_DOWN to ListAct.PAGE_DOWN,
        KeyEvent.KEYCODE_INFO to ListAct.EVENT,
        KeyEvent.KEYCODE_MENU to ListAct.EPG,
        KeyEvent.KEYCODE_GUIDE to ListAct.EPG,
        KeyMap.WHEEL_UP to ListAct.NONE,
        KeyMap.WHEEL_DOWN to ListAct.NONE,
    )

    fun parse(value: String): MutableMap<Int, ListAct> {
        val result = linkedMapOf<Int, ListAct>()
        for (part in value.split(",")) {
            val pair = part.split("=")
            if (pair.size != 2) continue
            val code = pair[0].trim().toIntOrNull() ?: continue
            if (code in KeyMap.fixed) continue
            val action = ListAct.values().firstOrNull { it.name == pair[1].trim() } ?: continue
            result[code] = action
        }
        return result
    }

    fun load(prefs: Prefs): MutableMap<Int, ListAct> =
        LinkedHashMap(defaults).apply { putAll(parse(prefs.listKeyMap)) }

    fun save(prefs: Prefs, map: Map<Int, ListAct>) {
        prefs.listKeyMap = map.entries.joinToString(",") { "${it.key}=${it.value.name}" }
    }
}

/** Mapowanie klawiszy w trybie oglądania (bez otwartej listy kanałów). */
object KeyMap {
    const val WHEEL_UP = -1
    const val WHEEL_DOWN = -2

    /** Klawisze, których nie można przemapować. */
    val fixed = setOf(
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME,
    ) + (KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) + (KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9)

    val defaults: Map<Int, Act> = linkedMapOf(
        KeyEvent.KEYCODE_DPAD_UP to Act.CH_UP,
        KeyEvent.KEYCODE_DPAD_DOWN to Act.CH_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT to Act.EPG_CHANNEL,
        KeyEvent.KEYCODE_DPAD_RIGHT to Act.MULTI_EPG,
        KeyEvent.KEYCODE_CHANNEL_UP to Act.CH_UP,
        KeyEvent.KEYCODE_CHANNEL_DOWN to Act.CH_DOWN,
        KeyEvent.KEYCODE_INFO to Act.EPG_EVENT,
        KeyEvent.KEYCODE_GUIDE to Act.MULTI_EPG,
        KeyEvent.KEYCODE_TV_DATA_SERVICE to Act.MULTI_EPG,
        KeyEvent.KEYCODE_SEARCH to Act.EPG_SEARCH,
        KeyEvent.KEYCODE_MENU to Act.MENU,
        KeyEvent.KEYCODE_SETTINGS to Act.SETTINGS,
        KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK to Act.AUDIO,
        KeyEvent.KEYCODE_LAST_CHANNEL to Act.RECALL,
        KeyEvent.KEYCODE_MEDIA_PREVIOUS to Act.RECALL,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to Act.TIMESHIFT,
        KeyEvent.KEYCODE_MEDIA_PAUSE to Act.TIMESHIFT,
        KeyEvent.KEYCODE_MEDIA_PLAY to Act.TIMESHIFT,
        KeyEvent.KEYCODE_MEDIA_REWIND to Act.TS_REWIND,
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD to Act.TS_FORWARD,
        KeyEvent.KEYCODE_MEDIA_STOP to Act.TS_LIVE,
        KeyEvent.KEYCODE_MEDIA_RECORD to Act.RECORD,
        WHEEL_UP to Act.NONE,
        WHEEL_DOWN to Act.NONE,
    )

    val navigation = linkedMapOf(
        KeyEvent.KEYCODE_DPAD_CENTER to R.string.key_ok,
        KeyEvent.KEYCODE_DPAD_LEFT to R.string.key_left,
        KeyEvent.KEYCODE_DPAD_RIGHT to R.string.key_right,
        KeyEvent.KEYCODE_DPAD_UP to R.string.key_up,
        KeyEvent.KEYCODE_DPAD_DOWN to R.string.key_down,
    )

    val navigationNoBannerDefaults = mapOf(
        KeyEvent.KEYCODE_DPAD_CENTER to Act.CHANNEL_BANNER,
        KeyEvent.KEYCODE_DPAD_LEFT to Act.EPG_CHANNEL,
        KeyEvent.KEYCODE_DPAD_RIGHT to Act.MULTI_EPG,
        KeyEvent.KEYCODE_DPAD_UP to Act.CHANNEL_LIST,
        KeyEvent.KEYCODE_DPAD_DOWN to Act.HISTORY_LIST,
    )

    val navigationBannerDefaults = mapOf(
        KeyEvent.KEYCODE_DPAD_CENTER to Act.EPG_EVENT,
        KeyEvent.KEYCODE_DPAD_LEFT to Act.EPG_CHANNEL,
        KeyEvent.KEYCODE_DPAD_RIGHT to Act.MULTI_EPG,
        KeyEvent.KEYCODE_DPAD_UP to Act.CHANNEL_LIST,
        KeyEvent.KEYCODE_DPAD_DOWN to Act.HISTORY_LIST,
    )

    fun navigationMap(defaults: Map<Int, Act>, overrides: String): MutableMap<Int, Act> {
        val result = LinkedHashMap(defaults)
        parse(overrides).forEach { (code, act) ->
            if (code in navigation && (act != Act.DEFAULT_OK || code == KeyEvent.KEYCODE_DPAD_CENTER)) {
                result[code] = act
            }
        }
        return result
    }

    fun parse(value: String): MutableMap<Int, Act> {
        val m = linkedMapOf<Int, Act>()
        for (part in value.split(",")) {
            val kv = part.split("=")
            if (kv.size != 2) continue
            val code = kv[0].trim().toIntOrNull() ?: continue
            val act = try { Act.valueOf(kv[1].trim()) } catch (_: IllegalArgumentException) { continue }
            m[code] = act
        }
        return m
    }

    fun encode(m: Map<Int, Act>): String =
        m.entries.joinToString(",") { "${it.key}=${it.value.name}" }

    fun load(prefs: Prefs): MutableMap<Int, Act> {
        val m = LinkedHashMap(defaults)
        m.putAll(parse(prefs.keyMap))
        return m
    }

    fun save(prefs: Prefs, m: Map<Int, Act>) {
        prefs.keyMap = encode(m)
    }

    fun keyName(code: Int): String = KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
}
