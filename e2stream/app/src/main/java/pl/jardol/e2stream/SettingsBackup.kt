package pl.jardol.e2stream

import android.content.Context
import org.json.JSONObject

/** Wartości ustawień użytkownika, włącznie z tymi pozostawionymi jako domyślne. */
internal object SettingsBackup {
    fun audioData(context: Context): JSONObject {
        val data = JSONObject()
        for ((key, value) in context.getSharedPreferences("e2stream", Context.MODE_PRIVATE).all) {
            if (SyncManager.isAudio(key) && value is String) data.put(key, JSONObject().put("v", value).put("t", 0))
        }
        return data
    }

    fun values(p: Prefs): Map<String, Any> = mapOf(
        "host" to p.host, "httpPort" to p.httpPort, "streamPort" to p.streamPort,
        "user" to p.user, "pass" to p.pass, "blockOnDisconnect" to p.blockOnDisconnect,
        "appLanguage" to p.appLanguage, "discoverySubnet" to p.discoverySubnet,
        "pluginPort" to p.pluginPort, "pluginToken" to p.pluginToken,
        "ftpUser" to p.ftpUser, "ftpPass" to p.ftpPass, "ftpDir" to p.ftpDir,
        "channelSync" to p.channelSync, "deviceName" to p.deviceName,
        "engine" to p.engine, "vlcDeint" to p.vlcDeint, "vlcHw" to p.vlcHw,
        "vlcHwMode" to p.vlcHwMode, "vlcChroma" to p.vlcChroma, "tunneling" to p.tunneling,
        "dropRestart" to p.dropRestart, "fastStart" to p.fastStart, "keepFrame" to p.keepFrame,
        "avShiftMs" to p.avShiftMs, "watchdog" to p.watchdog,
        "stallSec" to p.stallSec, "bufferMs" to p.bufferMs, "rebufferMs" to p.rebufferMs,
        "cushionSlow" to p.cushionSlow, "afrMode" to p.afrMode, "audioLang" to p.audioLang,
        "preferAc3" to p.preferAc3, "tsWriteBatchBytes" to p.tsWriteBatchBytes, "tsMin" to p.tsMin, "tsStepSec" to p.tsStepSec,
        "tsStepSecLong" to p.tsStepSecLong, "tsStepUdSec" to p.tsStepUdSec, "tsStepUdLongMin" to p.tsStepUdLongMin, "tsBackLive" to p.tsBackLive, "tsDelay" to p.tsDelay,
        "tsInternalOk" to p.tsInternalOk, "tsDir" to p.tsDir, "tsStorageName" to p.tsStorageName,
        "storageDir" to p.storageDir, "storageDirAuto" to p.storageDirAuto,
        "recMaxHours" to p.recMaxHours, "recMaxPct" to p.recMaxPct, "recInternalOk" to p.recInternalOk,
        "bufPlay" to p.bufPlay, "bgCount" to p.bgCount, "bgBufMin" to p.bgBufMin,
        "bgFullMsg" to p.bgFullMsg, "bgStatusMsg" to p.bgStatusMsg,
        "bgReplaceMsg" to p.bgReplaceMsg, "bgProtectAll" to p.bgProtectAll, "bgProtectEvent" to p.bgProtectEvent,
        "pipEnabled" to p.pipEnabled, "pipFrameMs" to p.pipFrameMs, "pipPos" to p.pipPos,
        "uiListFont" to p.uiListFont, "uiListIcon" to p.uiListIcon, "uiEpgFont" to p.uiEpgFont,
        "uiBannerFont" to p.uiBannerFont, "uiBannerIcon" to p.uiBannerIcon,
        "epgDaily" to p.epgDaily, "epgFetch" to p.epgFetch, "epgHour" to p.epgHour, "epgDays" to p.epgDays,
        "epgUpdateMode" to p.epgUpdateMode, "eitStream" to p.eitStream, "eitReplace" to p.eitReplace,
        "eitOnly" to p.eitOnly, "picons" to p.picons,
        "missingPiconLogo" to p.missingPiconLogo, "piconDir" to p.piconDir,
        "hiddenBouquets" to p.hiddenBouquets, "bouquetOrder" to p.bouquetOrder.joinToString("\n"),
        "historySectionsHidden" to p.historySectionsHidden, "historySectionsOrder" to p.historySectionsOrder.joinToString("\n"), "historyLimit" to p.historyLimit,
        "channelNumbering" to p.channelNumbering, "quickMenuOrder" to p.quickMenuOrder.joinToString(","),
        "quickMenuVisible" to p.quickMenuVisible, "keyMap" to p.keyMap, "listKeyMap" to p.listKeyMap,
        "keyMapNoBanner" to p.keyMapNoBanner, "keyMapBanner" to p.keyMapBanner,
        "resumeLast" to p.resumeLast, "startBouquet" to p.startBouquet,
        "startChannel" to p.startChannel, "startChannelName" to p.startChannelName,
        "wakeForZap" to p.wakeForZap, "wakeZapMonitorSeconds" to p.wakeZapMonitorSeconds,
        "wakeOverlayPosition" to p.wakeOverlayPosition,
        "zapHistoryDays" to p.zapHistoryDays,
        "invertUpDown" to p.invertUpDown, "okLongMs" to p.okLongMs, "bannerSec" to p.bannerSec, "tsBannerSec" to p.tsBannerSec,
        "messageBar" to p.messageBar, "messageBarSec" to p.messageBarSec,
        "channelListSec" to p.channelListSec, "epgEventSec" to p.actionDialogSec,
        "confirmDialogSec" to p.confirmDialogSec, "epgChannelSec" to p.epgChannelSec,
        "epgMultiSec" to p.epgMultiSec, "infoDialogSec" to p.infoDialogSec,
        "hideInfoDialogs" to p.hideInfoDialogs, "pin" to p.pin, "pinMin" to p.pinMin,
        "autoUpdate" to p.autoUpdate, "updateMode" to p.updateMode, "sleepHours" to p.sleepHours,
        "sleepDeviceOnIdle" to p.sleepDeviceOnIdle, "sleepMethod" to p.sleepMethod, "updateChannel" to p.updateChannel,
        "showStats" to p.showStats, "cleanTs" to p.cleanTs, "saveTs" to p.saveTs,
        "tsRingMb" to p.tsRingMb, "logFtp" to p.logFtp, "tsFtp" to p.tsFtp,
    )
}
