package pl.jardol.e2stream.desktop

import pl.jardol.e2stream.desktop.LocalRecordings.RecordingExtract
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberDialogState
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.window.Window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.AWTEvent
import java.awt.EventQueue
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.awt.Toolkit
import java.awt.event.AWTEventListener
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.Window as AwtWindow
import java.net.URI
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities

private const val REPOSITORY_URL = "https://github.com/JarDol/enigma2-epgscan"
private const val REC_PREFIX = "rec:"
private const val REC_UP = ".."
private val testTimeFormat = DateTimeFormatter.ofPattern("HH:mm:ss")

private fun appVersion(): String = System.getProperty("jpackage.app-version") ?: "wersja deweloperska"

fun main() {
    // libVLC zwraca napisy w UTF-8; bez tego JNA czyta je jako cp1250 („ĹšcieĹĽka” zamiast „Ścieżka”).
    System.setProperty("jna.encoding", "UTF-8")
    val remoteDiagnostics = RemoteDiagnostics.fromEnvironment()
    val instance = SingleInstance.startOrSignal() ?: return
    val startConfig = runCatching { DesktopConfig.load() }.getOrNull()
    startConfig?.let { AppLog.setDirectory(AppLog.dirFor(it)) }
    AppLog.i("E2Stream ${appVersion()} uruchomiony; Java ${System.getProperty("java.version")}, ${System.getProperty("os.name")}")
    application {
        // Ekran startowy z etapami, dopóki VLC (biblioteki i wtyczki) ładuje się w tle — okno do oglądania od razu reaguje.
        var vlcReady by remember { mutableStateOf(false) }
        val startStages = remember { mutableStateListOf<StartStage>() }
        LaunchedEffect(Unit) {
            val started = System.nanoTime()
            fun begin(label: String): Int { startStages += StartStage(label); return startStages.lastIndex }
            suspend fun <T> stage(label: String, work: () -> T, done: (T) -> String? = { null }): T? {
                val index = begin(label)
                val t0 = System.nanoTime()
                val result = withContext(Dispatchers.IO) { runCatching(work) }
                val ms = (System.nanoTime() - t0) / 1_000_000
                startStages[index] = result.fold(
                    { StartStage(label, StageState.DONE, ms, done(it)) },
                    { StartStage(label, StageState.FAILED, ms, it.message) },
                )
                AppLog.i("start: $label — ${if (result.isSuccess) "$ms ms" else "błąd: ${result.exceptionOrNull()?.message}"}")
                return result.getOrNull()
            }
            startStages += StartStage(
                "Ustawienia",
                if (startConfig != null) StageState.DONE else StageState.FAILED,
                detail = if (startConfig != null) null else "domyślne",
            )
            VlcRuntime.preferInternal = startConfig?.vlcInternal ?: true
            val libs = stage("Biblioteki VLC", { VlcRuntime.ensureLoaded() }) { loaded ->
                loaded.source.label + if (loaded.fallback) " (wewnętrzny niedostępny)" else ""
            }
            if (libs != null) {
                stage("Wtyczki VLC (po instalacji pierwszy start trwa dłużej)", { VlcRuntime.factory(); VlcRuntime.version }) { it }
            }
            begin("Okno odtwarzacza")
            if (startStages.any { it.state == StageState.FAILED }) delay(2500)
            AppLog.i("start: ekran startowy ${(System.nanoTime() - started) / 1_000_000} ms")
            vlcReady = true
        }
        if (!vlcReady) {
            SplashWindow(startStages, onClose = ::exitApplication)
        } else {
        val startWindowMode = remember { startConfig?.windowMode ?: WindowMode.MAXIMIZED }
        val mainWindowState = rememberWindowState(
            placement = if (startWindowMode == WindowMode.WINDOW) WindowPlacement.Floating else WindowPlacement.Maximized,
        )
        Window(
            onCloseRequest = ::exitApplication,
            title = "E2Stream",
            state = mainWindowState,
        ) {
        val colorScheme = appColorScheme(isSystemInDarkTheme())
        MaterialTheme(colorScheme = colorScheme) {
            val desktopWindow = this.window
            var settingsWindow by remember { mutableStateOf<AwtWindow?>(null) }
            val loadedConfig = remember { runCatching { DesktopConfig.load() } }
            var config by remember { mutableStateOf(loadedConfig.getOrDefault(DesktopConfig())) }
            val navigation = remember { DesktopNavigation() }
            val navigator = remember { SettingsNavigator() }
            val inputMode = remember { InputModeTracker() }
            var status by remember {
                mutableStateOf(
                    loadedConfig.exceptionOrNull()?.let { "Nie udało się odczytać ustawień: ${it.message}" }
                        ?: "Podłącz aplikację do dekodera Enigma2: Menu → Ustawienia → Dekoder Enigma2.",
                )
            }
            var busy by remember { mutableStateOf(false) }
            var catalog by remember { mutableStateOf<DecoderCatalog?>(null) }
            val bouquetCounts = remember { mutableMapOf<String, Int>() }
            var visibleMembers by remember { mutableStateOf<Set<String>?>(null) }
            var visibleMemberBouquets by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
            var membershipGeneration by remember { mutableIntStateOf(0) }
            var selectedBouquet by remember { mutableStateOf<Bouquet?>(null) }
            var bouquetLoadGeneration by remember { mutableIntStateOf(0) }
            var playbackRequestGeneration by remember { mutableIntStateOf(0) }
            var channels by remember { mutableStateOf<List<Channel>>(emptyList()) }
            var nowEvents by remember { mutableStateOf<Map<String, NowEvent>>(emptyMap()) }
            var epgError by remember { mutableStateOf<String?>(null) }
            var pluginStatus by remember { mutableStateOf("nie sprawdzono") }
            var showChannelList by remember { mutableStateOf(false) }
            var historySection by remember { mutableStateOf<String?>(null) }
            var historyChannels by remember { mutableStateOf<List<Channel>>(emptyList()) }
            var historyEvents by remember { mutableStateOf<Map<String, NowEvent>>(emptyMap()) }
            var historySubtitles by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
            var historyEntriesByKey by remember { mutableStateOf<Map<String, HistoryEntry>>(emptyMap()) }
            var historyNumbers by remember { mutableStateOf<Map<Pair<String, String>, Int>>(emptyMap()) }
            var historyLoadGeneration by remember { mutableIntStateOf(0) }
            var onHistoryPlay by remember { mutableStateOf<((Channel) -> Unit)?>(null) }
            var showMenu by navigation::showMenu
            var channelListSelected by remember { mutableIntStateOf(0) }
            var captureButton by remember { mutableStateOf<VirtualRemoteKey?>(null) }
            var captureActivation by remember { mutableStateOf(false) }
            val captureActivationInput = remember { AtomicBoolean(false) }
            val activationBindings = remember { AtomicReference<Set<Set<String>>>(emptySet()) }
            val activationTracker = remember { ActivationKeyTracker() }
            var hidDiagnostic by remember { mutableStateOf("Oczekiwanie na uruchomienie odbiornika HID.") }
            var lircState by remember { mutableStateOf("wyłączony") }
            var piconsBusy by remember { mutableStateOf(false) }
            var piconStatus by remember { mutableStateOf("") }
            var piconVersion by remember { mutableIntStateOf(0) }
            var epgRefresh by remember { mutableIntStateOf(0) }
            var logUploadStatus by remember { mutableStateOf("") }
            val hidDiagnosticDispatcher = remember {
                LatestValueDispatcher<String>(
                    dispatch = { action -> EventQueue.invokeLater(action) },
                    onValue = { hidDiagnostic = it },
                )
            }
            val suppressBrowserKeys = remember { AtomicBoolean(false) }
            val globalPowerKeys = remember { AtomicReference<Set<String>>(emptySet()) }
            val globalActivateKeys = remember { AtomicReference<Set<String>>(emptySet()) }
            val configuredHidDevices = remember { AtomicReference<Set<String>>(emptySet()) }
            val activateAnyKey = remember { AtomicBoolean(true) }
            fun activatesFromBackground(id: String): Boolean =
                UniversalRemoteMap.activatesFromBackground(
                    id, globalActivateKeys.get(), activateAnyKey.get(), configuredHidDevices.get(),
                )
            val powerDialogOpen = remember { AtomicBoolean(false) }
            var showExitConfirmation by remember { mutableStateOf(false) }
            val bindings = remember { RemoteKeyMap.defaults + RemoteKeyMap.parse(config.remoteBindings) }
            var universalBindings by remember {
                mutableStateOf<Map<VirtualRemoteKey, Set<String>>>(
                    UniversalRemoteMap.parse(config.universalRemoteBindings),
                )
            }
            var vlcSession by remember { mutableStateOf<VlcSession?>(null) }
            var playingChannel by remember { mutableStateOf<Channel?>(null) }
            var previousChannel by remember { mutableStateOf<Channel?>(null) }
            var blockedTrial by remember { mutableStateOf<String?>(null) }
            var playbackIssueRef by remember { mutableStateOf<String?>(null) }
            var scrambledRef by remember { mutableStateOf<String?>(null) }
            fun blockedKeys(): Set<String> = ChannelHistory.parse(config.blockedChannels).mapTo(mutableSetOf()) { serviceKey(it.ref) }
            fun isBlocked(ref: String): Boolean = serviceKey(ref) in blockedKeys()
            // Kanały, po których przełączają Kanał +/−; lista kanałów może w tym czasie pokazywać inny bukiet lub nagrania.
            var playList by remember { mutableStateOf<List<Channel>>(emptyList()) }
            var playBouquetRef by remember { mutableStateOf<String?>(null) }
            var recDir by remember { mutableStateOf("") }
            var recStack by remember { mutableStateOf<List<String>>(emptyList()) }
            var recRows by remember { mutableStateOf<Map<String, Recording>>(emptyMap()) }
            var playingRecording by remember { mutableStateOf<Recording?>(null) }
            var tsRecoveryChannel by remember { mutableStateOf<Channel?>(null) }
            /** Spis audycji odtwarzanego nagrania lokalnego (przytrzymane OK — lista, skok). */
            var recordingProgrammes by remember { mutableStateOf<List<RecProgramme>>(emptyList()) }
            val recPositions = remember { RecordingPositions() }
            var timeshift by remember { mutableStateOf<TimeshiftSession?>(null) }
            var activeRecordings by remember { mutableStateOf<Map<String, ActiveRecording>>(emptyMap()) }
            val backgroundBuffers = remember {
                BackgroundBuffers<BackgroundTimeshift> { background ->
                    val active = activeRecordings[serviceKey(background.channel.ref)]?.takeIf { it.session === background.session }
                    protectedBackground(background.pip != null, background.session.buffer.isRecording,
                        active?.kind, config.bgProtectAll, config.bgProtectEvent)
                }
            }
            var pipWindows by remember { mutableStateOf<List<BackgroundTimeshift>>(emptyList()) }
            val screenAwake = remember { WindowsDisplayAwake() }
            fun bufferedChannelKeys(): Set<String> = buildSet {
                backgroundBuffers.snapshot().forEach { add(it.first) }
                if (timeshift != null && playingRecording == null) {
                    playingChannel?.let { add(serviceKey(it.ref)) }
                }
            }
            fun pipChannelNumbers(): Map<String, Int> =
                pipWindows.mapIndexed { index, background -> serviceKey(background.channel.ref) to index + 1 }.toMap()
            var pipPicking by remember { mutableStateOf(false) }
            var quickPick by remember { mutableStateOf<QuickPick?>(null) }
            var tsPendingTarget by remember { mutableStateOf<Long?>(null) }
            var tsPendingGeneration by remember { mutableIntStateOf(0) }
            var recPendingTarget by remember { mutableStateOf<Long?>(null) }
            var recPendingGeneration by remember { mutableIntStateOf(0) }
            var seekPreviewPlayer by remember { mutableStateOf<VlcSession?>(null) }
            var seekPreviewReady by remember { mutableStateOf(false) }
            var seekPreviewLabel by remember { mutableStateOf("") }
            var seekMainPlayer by remember { mutableStateOf<VlcSession?>(null) }
            var seekMainWasPaused by remember { mutableStateOf(false) }
            var playbackBarVisible by remember { mutableStateOf(false) }
            var playbackBarGeneration by remember { mutableIntStateOf(0) }
            var playbackTick by remember { mutableIntStateOf(0) }
            val finishedHandler = remember { AtomicReference<(() -> Unit)?>(null) }
            var bannerVisible by remember { mutableStateOf(false) }
            var bannerGeneration by remember { mutableIntStateOf(0) }
            var pinUnlockedUntil by remember { mutableLongStateOf(0L) }
            var testEvents by remember { mutableStateOf<List<RemoteTestEvent>>(emptyList()) }
            var lastTestBackAt by remember { mutableLongStateOf(0L) }
            val scope = rememberCoroutineScope()
            val audioChoices = remember { AudioChoices() }
            val epgRepo = remember { EpgRepository() }
            var epgSyncBusy by remember { mutableStateOf(false) }
            var epgSyncStatus by remember { mutableStateOf("") }
            var epgStartupDone by remember { mutableStateOf(false) }
            var volumeOsdGeneration by remember { mutableIntStateOf(0) }
            var volumeOsdVisible by remember { mutableStateOf(false) }
            val volumeKeyIds = remember { AtomicReference<Set<String>>(emptySet()) }
            val volumeHidCommands = remember { AtomicReference<Set<Int>>(emptySet()) }
            val systemKeysMode = remember { AtomicReference("remote") }
            var recordingStarts by remember { mutableIntStateOf(0) }
            val recordingStartMutex = remember { kotlinx.coroutines.sync.Mutex() }
            val captureActive = remember { AtomicBoolean(false) }
            fun openMenu() = navigation.openMenu(
                DesktopMenuItem.visible(config.menuOrder, config.menuHidden)
                    .filter { it != DesktopMenuItem.RECORD || (timeshift != null && playingRecording == null) }
                    .filter { it != DesktopMenuItem.STOP_RECORDING || activeRecordings.isNotEmpty() }
                    .filter { it != DesktopMenuItem.PIP || config.pipEnabled }
                    .filter { it != DesktopMenuItem.HISTORY || config.history.length > 2 },
            )
            LaunchedEffect(config.appLanguage) { AppLanguage.apply(config.appLanguage) }
            var lastVirtualKey by remember { mutableStateOf<VirtualRemoteKey?>(null) }
            var lastVirtualKeyAt by remember { mutableLongStateOf(0L) }
            SideEffect {
                suppressBrowserKeys.set(
                    captureButton != null || universalBindings.values.any { keys -> keys.any { it.startsWith("H:") } },
                )
                globalPowerKeys.set(if (captureButton == null) universalBindings[VirtualRemoteKey.POWER].orEmpty() else emptySet())
                globalActivateKeys.set(if (captureButton == null) universalBindings[VirtualRemoteKey.ACTIVATE].orEmpty() else emptySet())
                configuredHidDevices.set(UniversalRemoteMap.configuredHidDevices(universalBindings))
                activateAnyKey.set(captureButton == null && config.activateAnyRemoteKey)
                captureActive.set(captureButton != null)
                captureActivationInput.set(captureActivation)
                systemKeysMode.set(config.systemKeys)
                volumeKeyIds.set(
                    if (!config.volumeKeysApp) emptySet()
                    else listOf(VirtualRemoteKey.VOLUME_UP, VirtualRemoteKey.VOLUME_DOWN, VirtualRemoteKey.MUTE)
                        .flatMap { universalBindings[it].orEmpty() }.filter { it.startsWith("K:") }.toSet(),
                )
                volumeHidCommands.set(
                    if (!config.volumeKeysApp) emptySet()
                    else mapOf(VirtualRemoteKey.MUTE to 8, VirtualRemoteKey.VOLUME_DOWN to 9, VirtualRemoteKey.VOLUME_UP to 10)
                        .filterKeys { key -> universalBindings[key].orEmpty().any { it.startsWith("H:") } }
                        .values.toSet(),
                )
            }
            LaunchedEffect(config.activationKeys) {
                try {
                    activationBindings.set(ActivationKeys.parse(config.activationKeys))
                } catch (e: IllegalArgumentException) {
                    activationBindings.set(emptySet())
                    status = "Nieprawidłowa konfiguracja aktywacji okna: ${e.message}"
                } catch (e: org.json.JSONException) {
                    activationBindings.set(emptySet())
                    status = "Nieprawidłowa konfiguracja aktywacji okna: ${e.message}"
                }
            }

            DisposableEffect(vlcSession != null) {
                val keepDisplayAwake = vlcSession != null
                try {
                    screenAwake.setAwake(keepDisplayAwake)
                } catch (e: java.io.IOException) {
                    val message = "Nie udało się zapobiec wygaszeniu ekranu: ${e.message}"
                    AppLog.i(message)
                    status = message
                }
                onDispose {
                    if (keepDisplayAwake) {
                        try {
                            screenAwake.setAwake(false)
                        } catch (e: java.io.IOException) {
                            AppLog.i("Nie udało się przywrócić wygaszania ekranu: ${e.message}")
                        }
                    }
                }
            }

            fun recordTest(source: String, physical: String, key: VirtualRemoteKey?) {
                val event = RemoteTestEvent(
                    time = LocalTime.now().format(testTimeFormat),
                    source = source,
                    physical = physical,
                    mapped = key?.label ?: "nieprzypisany",
                )
                testEvents = (listOf(event) + testEvents).take(40)
            }

            fun isRemoteTestOpen(): Boolean =
                navigator.screen == SettingsScreen.REMOTE_TEST && navigator.editor == null && captureButton == null

            val requestPower = {
                if (powerDialogOpen.compareAndSet(false, true)) {
                    SwingUtilities.invokeLater {
                        var confirmationShown = false
                        try {
                            if (isRemoteTestOpen()) recordTest("Power (globalnie)", "przechwycony", VirtualRemoteKey.POWER)
                            val focused = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusedWindow
                            val appWasActive = isForegroundApplication() && belongsToApplication(focused, desktopWindow)
                            remoteDiagnostics.log { "power=request active=$appWasActive" }
                            if (appWasActive) {
                                captureButton = null
                                showExitConfirmation = true
                                confirmationShown = true
                            } else {
                                val target = settingsWindow?.takeIf { it.isShowing } ?: desktopWindow
                                val activated = activateWindow(target)
                                remoteDiagnostics.log { "power=activate success=$activated" }
                                if (!activated) {
                                    status = "Nie udało się przełączyć na okno E2Stream."
                                }
                            }
                        } finally {
                            if (!confirmationShown) powerDialogOpen.set(false)
                        }
                    }
                }
            }
            /** Klawisz „Aktywuj okno”: gdy E2Stream jest w tle — przywołanie okna odtwarzacza na wierzch. */
            val requestActivate = {
                SwingUtilities.invokeLater {
                    if (isRemoteTestOpen()) recordTest("Aktywuj okno (globalnie)", "przechwycony", VirtualRemoteKey.ACTIVATE)
                    val focused = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusedWindow
                    val appActive = isForegroundApplication() && belongsToApplication(focused, desktopWindow)
                    remoteDiagnostics.log { "activate=request active=$appActive" }
                    if (!appActive && !activateWindow(desktopWindow)) status = "Nie udało się przełączyć na okno E2Stream."
                }
            }
            fun cancelExitConfirmation() {
                showExitConfirmation = false
                powerDialogOpen.set(false)
            }
            fun handleExitConfirmation(key: VirtualRemoteKey?) {
                when (exitConfirmationAction(key)) {
                    ExitConfirmationAction.CONFIRM -> exitApplication()
                    ExitConfirmationAction.CANCEL -> cancelExitConfirmation()
                    ExitConfirmationAction.IGNORE -> Unit
                }
            }
            val currentRequestPower = rememberUpdatedState(requestPower)
            DisposableEffect(instance) {
                instance.onPowerRequest { currentRequestPower.value() }
                onDispose { instance.close() }
            }

            DisposableEffect(Unit) {
                val listener = AWTEventListener { event ->
                    if (event is MouseEvent) when (event.id) {
                        MouseEvent.MOUSE_MOVED, MouseEvent.MOUSE_DRAGGED ->
                            inputMode.onMouseMoved(event.xOnScreen, event.yOnScreen)
                        MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_WHEEL -> inputMode.onMouseButton()
                    }
                }
                val toolkit = Toolkit.getDefaultToolkit()
                toolkit.addAWTEventListener(
                    listener,
                    AWTEvent.MOUSE_EVENT_MASK or AWTEvent.MOUSE_MOTION_EVENT_MASK or AWTEvent.MOUSE_WHEEL_EVENT_MASK,
                )
                onDispose { toolkit.removeAWTEventListener(listener) }
            }

            LaunchedEffect(selectedBouquet, config.host, config.httpPort, config.username, config.password, epgRefresh) {
                val bouquet = selectedBouquet
                epgError = null
                if (bouquet == null || isRecordingsBouquet(bouquet.ref)) return@LaunchedEffect
                val client = DecoderClient(config)
                while (true) {
                    try {
                        nowEvents = withContext(Dispatchers.IO) { client.loadNow(bouquet) }
                        epgError = null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        nowEvents = emptyMap()
                        epgError = "Nie udało się pobrać EPG: ${e.message ?: "nieznany błąd"}"
                    }
                    delay(60_000)
                }
            }

            LaunchedEffect(playingChannel?.ref, bannerGeneration) {
                if (playingChannel == null) {
                    bannerVisible = false
                    return@LaunchedEffect
                }
                bannerVisible = true
                delay(config.bannerSec * 1000L)
                bannerVisible = false
            }

            LaunchedEffect(showChannelList, channelListSelected, selectedBouquet, config.channelListSec) {
                if (showChannelList && config.channelListSec > 0) {
                    delay(config.channelListSec * 1000L)
                    pipPicking = false
                    showChannelList = false
                }
            }

            LaunchedEffect(captureButton) {
                if (captureButton != null) {
                    delay(10_000)
                    captureButton = null
                    status = "Nie naciśnięto klawisza — przypisywanie anulowane."
                }
            }
            LaunchedEffect(captureActivation) {
                if (captureActivation) {
                    delay(10_000)
                    captureActivation = false
                    captureActivationInput.set(false)
                    activationTracker.resetCapture()
                    status = "Nie naciśnięto przycisku — przypisywanie anulowane."
                }
            }

            /** Rutynowa informacja — tylko do logu, bez paska komunikatu pod obrazem. */
            fun logInfo(message: String) {
                scope.launch(Dispatchers.IO) { AppLog.i(message) }
            }

            fun saveConfig(updated: DesktopConfig, message: String? = null) {
                config = updated
                runCatching { updated.save() }
                    .onSuccess { if (message != null) status = message }
                    .onFailure { status = "Nie udało się zapisać ustawień: ${it.message}" }
            }

            val fullscreen = remember { BorderlessFullscreen(desktopWindow) }
            var windowMode by remember { mutableStateOf(startWindowMode) }
            var lastWindowedMode by remember {
                mutableStateOf(if (startWindowMode == WindowMode.WINDOW) WindowMode.WINDOW else WindowMode.MAXIMIZED)
            }
            fun applyWindowMode(mode: WindowMode) {
                when (mode) {
                    WindowMode.WINDOW, WindowMode.MAXIMIZED -> {
                        fullscreen.exit()
                        val placement = if (mode == WindowMode.WINDOW) WindowPlacement.Floating else WindowPlacement.Maximized
                        mainWindowState.placement = placement
                        desktopWindow.extendedState = if (mode == WindowMode.WINDOW) Frame.NORMAL else Frame.MAXIMIZED_BOTH
                    }
                    WindowMode.FULLSCREEN -> {
                        if (fullscreen.isActive) return
                        desktopWindow.extendedState = Frame.NORMAL
                        mainWindowState.placement = WindowPlacement.Floating
                        runCatching { fullscreen.enter() }
                            .onFailure { status = "Nie udało się włączyć pełnego ekranu: ${it.message}" }
                    }
                }
            }
            fun setWindowMode(mode: WindowMode) {
                if (mode != WindowMode.FULLSCREEN) lastWindowedMode = mode
                windowMode = mode
                applyWindowMode(mode)
                if (config.windowMode != mode) saveConfig(config.copy(windowMode = mode))
            }
            fun toggleFullscreen() {
                setWindowMode(if (windowMode == WindowMode.FULLSCREEN) lastWindowedMode else WindowMode.FULLSCREEN)
            }
            LaunchedEffect(Unit) {
                if (startWindowMode == WindowMode.FULLSCREEN) {
                    while (!desktopWindow.isShowing) delay(50)
                    delay(200)
                    applyWindowMode(WindowMode.FULLSCREEN)
                }
            }
            // Maksymalizacja/przywrócenie z paska tytułu lub Win+strzałki aktualizuje bieżący tryb.
            LaunchedEffect(mainWindowState.placement) {
                if (windowMode == WindowMode.FULLSCREEN) return@LaunchedEffect
                val mode = if (mainWindowState.placement == WindowPlacement.Maximized) WindowMode.MAXIMIZED else WindowMode.WINDOW
                if (mode != windowMode) {
                    windowMode = mode
                    lastWindowedMode = mode
                    if (config.windowMode != mode) saveConfig(config.copy(windowMode = mode))
                }
            }

            LaunchedEffect(config.remoteTrace) {
                remoteDiagnostics.enabled = config.remoteTrace || System.getenv("E2STREAM_HID_TRACE") == "1"
            }
            LaunchedEffect(config.logDir) {
                AppLog.setDirectory(AppLog.dirFor(config))
            }
            LaunchedEffect(status) { withContext(Dispatchers.IO) { AppLog.i(status) } }
            LaunchedEffect(epgError) { epgError?.let { withContext(Dispatchers.IO) { AppLog.i(it) } } }

            suspend fun uploadLog(manual: Boolean) {
                val current = config
                val result = runCatching {
                    withContext(Dispatchers.IO) { DecoderUpload.send(current, DecoderUpload.logName(), AppLog.snapshot()) }
                }
                result.onSuccess { where ->
                    logUploadStatus = "wysłano: $where"
                    if (manual) status = "✓ Log wysłany na dekoder\n${where.substringAfterLast('/').substringBefore(" (")}"
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    AppLog.markDirty()
                    logUploadStatus = "błąd: ${error.message}"
                    if (manual) status = "✗ Nie udało się wysłać logu\n${error.message}"
                }
            }

            LaunchedEffect(config.logFtp, config.host) {
                if (!config.logFtp || config.host.isBlank()) return@LaunchedEffect
                while (true) {
                    delay(120_000)
                    if (AppLog.takeDirty()) uploadLog(manual = false)
                }
            }

            fun visibleBouquets(): List<Bouquet> {
                val all = BouquetOrder.arrange(catalog?.bouquets.orEmpty(), config.bouquetOrder)
                return all.filter { it.ref !in config.hiddenBouquets }.ifEmpty { all }
            }

            /** Bukiety listy kanałów: widoczne bukiety TV i wirtualny bukiet „Nagrania”. */
            fun listBouquets(): List<Bouquet> {
                val tv = visibleBouquets()
                if (catalog == null) return tv
                return BouquetOrder.arrange(tv + listOfNotNull(
                    RECORDINGS_BOUQUET.takeIf { REC_BOUQUET !in config.hiddenBouquets },
                    LOCAL_RECORDINGS_BOUQUET.takeIf { LOCAL_REC_BOUQUET !in config.hiddenBouquets },
                ), config.bouquetOrder)
            }

            fun displayedChannels(): List<Channel> =
                if (historySection == HistorySections.HISTORY) historyChannels else channels

            fun displayedNowEvents(): Map<String, NowEvent> =
                if (historySection == HistorySections.HISTORY) historyEvents else nowEvents

            suspend fun numberingStep(current: DesktopConfig, currentCatalog: DecoderCatalog): Int {
                if (current.channelNumbering != "auto") return ChannelNumbering.step(current.channelNumbering, emptyList())
                val visible = currentCatalog.bouquets.filterNot { it.ref in current.hiddenBouquets }.ifEmpty { currentCatalog.bouquets }
                val missing = visible.filterNot { it.ref in bouquetCounts }
                if (missing.isNotEmpty()) {
                    val counts = withContext(Dispatchers.IO) {
                        kotlinx.coroutines.coroutineScope {
                            val limit = Semaphore(4)
                            missing.map { bouquet ->
                                async {
                                    limit.withPermit {
                                        bouquet.ref to DecoderClient(current).loadChannels(bouquet, currentCatalog.usesPlugin).size
                                    }
                                }
                            }.awaitAll()
                        }
                    }
                    if (catalog !== currentCatalog || config.host != current.host ||
                        config.hiddenBouquets != current.hiddenBouquets || config.channelNumbering != current.channelNumbering ||
                        config.bouquetOrder != current.bouquetOrder
                    ) throw CancellationException("Dekoder lub ustawienia numeracji zostały zmienione")
                    bouquetCounts.putAll(counts)
                }
                return ChannelNumbering.step(current.channelNumbering, visible.mapNotNull { bouquetCounts[it.ref] })
            }

            suspend fun numberedChannels(
                loaded: List<Channel>,
                bouquet: Bouquet,
                current: DesktopConfig,
                currentCatalog: DecoderCatalog,
            ): List<Channel> {
                val ordered = BouquetOrder.arrange(currentCatalog.bouquets, current.bouquetOrder)
                return ChannelNumbering.apply(loaded, ordered.indexOfFirst { it.ref == bouquet.ref }, numberingStep(current, currentCatalog))
            }

            // EIT ze strumienia: tunel do VLC (bez timeshiftu) i wersja danych do odświeżenia paska.
            var streamTap by remember { mutableStateOf<StreamTap?>(null) }
            var eitVersion by remember { mutableIntStateOf(0) }
            var eitJob by remember { mutableStateOf<Job?>(null) }
            val closingBuffers = remember { java.util.Collections.synchronizedSet(mutableSetOf<Thread>()) }

            fun pauseForSeekPreview() {
                if (!config.seekPreview || seekMainPlayer != null) return
                val player = vlcSession ?: return
                seekMainPlayer = player
                seekMainWasPaused = player.isPaused
                if (!seekMainWasPaused) player.pause()
            }

            fun finishSeekPreview(restore: Boolean = true) {
                val player = seekMainPlayer
                seekMainPlayer = null
                if (restore && player != null && player === vlcSession && !seekMainWasPaused && player.isPaused) {
                    player.resume()
                }
            }

            fun closeBuffer(session: TimeshiftSession) {
                val closer = Thread({
                    try {
                        runCatching { session.close() }.onFailure { AppLog.i("timeshift: błąd zamykania (${it.message})") }
                    } finally {
                        closingBuffers.remove(Thread.currentThread())
                    }
                }, "timeshift-zamknij").apply { isDaemon = true }
                closingBuffers.add(closer)
                try {
                    closer.start()
                } catch (e: Exception) {
                    closingBuffers.remove(closer)
                    throw e
                }
            }

            fun backgroundLimit(): Int {
                val occupied = backgroundBuffers.snapshot().count { it.second.pip != null || it.second.session.buffer.isRecording }
                return minOf(3, maxOf(config.bgCount + pipWindows.size, occupied))
            }

            fun closePipPlayer(background: BackgroundTimeshift) {
                val player = background.pip ?: return
                background.pip = null
                pipWindows = pipWindows.filterNot { it === background }
                runCatching { player.close() }.onFailure { AppLog.i("PiP: błąd zamykania VLC (${it.message})") }
            }

            fun closeBackground(background: BackgroundTimeshift) {
                closePipPlayer(background)
                closeBuffer(background.session)
            }

            fun dropOrphanBuffers() {
                val members = visibleMembers ?: return
                val blocked = blockedKeys()
                backgroundBuffers.snapshot().forEach { (key, background) ->
                    if (canDropBackground(
                            key, members, blocked, playingChannel?.let { serviceKey(it.ref) },
                            key in activeRecordings || background.session.buffer.isRecording, recordingStarts,
                        )
                    ) {
                        backgroundBuffers.take(key)?.let(::closeBackground)
                    }
                }
            }

            fun refreshVisibleMembers() {
                val currentCatalog = catalog ?: return
                val current = config
                val generation = ++membershipGeneration
                visibleMembers = null
                val bouquets = currentCatalog.bouquets.filterNot { it.ref in current.hiddenBouquets }.ifEmpty { currentCatalog.bouquets }
                scope.launch {
                    try {
                        val indexed = withContext(Dispatchers.IO) {
                            kotlinx.coroutines.coroutineScope {
                                val limit = Semaphore(4)
                                bouquets.map { bouquet ->
                                    async {
                                        limit.withPermit {
                                            bouquet.ref to DecoderClient(current).loadChannels(bouquet, currentCatalog.usesPlugin)
                                                .map { serviceKey(it.ref) }
                                        }
                                    }
                                }.awaitAll()
                            }
                        }
                        if (generation == membershipGeneration && catalog === currentCatalog &&
                            config.hiddenBouquets == current.hiddenBouquets && config.host == current.host
                        ) {
                            val associations = linkedMapOf<String, String>()
                            indexed.forEach { (bouquet, channels) -> channels.forEach { associations.putIfAbsent(it, bouquet) } }
                            val keys = associations.keys.toSet()
                            visibleMemberBouquets = associations
                            visibleMembers = keys
                            if (playBouquetRef in current.hiddenBouquets) {
                                val currentChannel = playingChannel
                                val retained = ChannelHistory.parse(config.history).map { Channel(0, it.name, it.ref) }
                                    .filter { serviceKey(it.ref) in keys }
                                playList = (listOfNotNull(currentChannel) + retained).distinctBy { serviceKey(it.ref) }
                            }
                            dropOrphanBuffers()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (generation == membershipGeneration) {
                            status = "Nie udało się sprawdzić kanałów widocznych bukietów: ${e.message ?: "błąd połączenia"}."
                            AppLog.i(status)
                        }
                    }
                }
            }

            fun evictBackground(background: BackgroundTimeshift) {
                if (config.bgReplaceMsg) status = "Zamknięto bufor ${background.channel.name}" +
                    if (background.session.buffer.isRecording) " — nagranie zostanie zapisane." else "."
                closeBackground(background)
            }

            fun closeTimeshift(preserveRecording: Boolean = false): Boolean {
                val ts = timeshift
                val channel = playingChannel
                val active = channel?.let { activeRecordings[serviceKey(it.ref)] }
                val keep = preserveRecording && ts != null && channel != null && ts.buffer.isRecording && active?.kind != "do-zmiany-kanalu"
                if (keep && !backgroundBuffers.canPark(BackgroundTimeshift(channel!!, ts!!))) {
                    status = "Brak wolnego bufora: zamknij okno PiP lub zakończ inne nagranie."
                    return false
                }
                finishSeekPreview()
                streamTap?.let { tap ->
                    streamTap = null
                    scope.launch(Dispatchers.IO) { runCatching { tap.close() } }
                }
                timeshift = null
                tsPendingTarget = null
                if (keep) {
                    val retained = backgroundBuffers.snapshot().count { it.second.pip != null || it.second.session.buffer.isRecording }
                    val limit = minOf(3, maxOf(backgroundLimit(), retained + 1))
                    backgroundBuffers.park(serviceKey(channel!!.ref), BackgroundTimeshift(channel, ts!!), limit).forEach(::closeBackground)
                } else ts?.let(::closeBuffer)
                val removed = if (preserveRecording) backgroundBuffers.trim(backgroundLimit()) else backgroundBuffers.drain()
                removed.forEach(::closeBackground)
                return true
            }

            LaunchedEffect(Unit) {
                while (true) {
                    delay(2_000)
                    backgroundBuffers.trim(backgroundLimit()).forEach(::evictBackground)
                    for ((key, background) in backgroundBuffers.snapshot()) {
                        val failure = background.session.buffer.failed
                        val lowSpace = withContext(Dispatchers.IO) {
                            background.session.buffer.dir.usableSpace < TimeshiftBuffer.RESERVE + 100_000_000L
                        }
                        if (failure != null || (lowSpace && !background.session.buffer.isRecording)) {
                            if (backgroundBuffers.snapshot().any { it.first == key && it.second === background }) {
                                backgroundBuffers.take(key)
                                closeBackground(background)
                                val reason = failure ?: "mało wolnego miejsca"
                                status = "Zamknięto bufor ${background.channel.name}: $reason."
                                AppLog.i("bufor w tle: ${background.channel.name} zamknięty ($reason)")
                            }
                        }
                    }
                }
            }

            fun saveRecordingPosition() {
                val recording = playingRecording ?: return
                val session = vlcSession ?: return
                val position = session.time()
                if (position > 0) recPositions.save(recording.path, position, session.length())
            }

            fun showPlaybackBar() {
                playbackBarGeneration++
                playbackTick++
            }

            var audioApplyJob by remember { mutableStateOf<Job?>(null) }
            val subtitleChoices = remember { mutableMapOf<String, Int>() }
            var subtitleApplyJob by remember { mutableStateOf<Job?>(null) }
            /**
             * Zapamiętana dla kanału ścieżka dźwięku, a bez niej — pierwsza w preferowanym języku (jak w Androidzie);
             * ścieżki pojawiają się chwilę po starcie, więc kilka prób.
             */
            fun applySavedAudio() {
                val channel = playingChannel ?: return
                if (playingRecording != null) return
                val saved = audioChoices.get(config.host, channel.ref)
                val preferred = AudioTrackLabels.preferredLanguages(config.audioLang)
                if (saved.isBlank() && preferred.isEmpty()) return
                audioApplyJob?.cancel()
                audioApplyJob = scope.launch {
                    repeat(12) { attempt ->
                        val session = vlcSession ?: return@launch
                        if (playingChannel?.ref != channel.ref) return@launch
                        val tracks = session.audioTracks()
                        val savedId = savedAudioId(saved)
                        // Dopasowanie po języku dopiero, gdy właściwy PID się nie pojawił.
                        val match = if (saved.isNotBlank()) {
                            tracks.firstOrNull { it.id == savedId }
                                ?: if (attempt >= 3) matchAudioChoice(tracks, saved) else null
                        } else if (attempt >= 2 && tracks.isNotEmpty()) {
                            val current = tracks.firstOrNull { it.id == session.selectedAudioTrack() }
                            if (current != null && AudioTrackLabels.languageCode(current.language) in preferred) return@launch
                            preferredAudioTrack(tracks, preferred) ?: return@launch
                        } else null
                        if (match != null) {
                            if (session.selectedAudioTrack() != match.id) {
                                session.selectAudioTrack(match.id)
                                AppLog.i("audio: ${channel.name} → ${match.name}")
                            }
                            return@launch
                        }
                        delay(250)
                    }
                }
            }

            fun applySelectedSubtitle() {
                subtitleApplyJob?.cancel()
                val channel = playingChannel ?: return
                if (playingRecording != null) return
                val key = serviceKey(channel.ref)
                val selected = subtitleChoices[key] ?: return
                subtitleApplyJob = scope.launch {
                    repeat(20) {
                        val session = vlcSession ?: return@launch
                        if (playingRecording != null || playingChannel?.let { serviceKey(it.ref) } != key ||
                            subtitleChoices[key] != selected
                        ) return@launch
                        if (selected == -1 || session.subtitleTracks().any { it.id == selected }) {
                            if (session.selectedSubtitleTrack() != selected && !session.selectSubtitleTrack(selected)) {
                                AppLog.i("napisy: VLC nie przełączył ścieżki $selected dla ${channel.name}")
                            }
                            return@launch
                        }
                        delay(250)
                    }
                    AppLog.i("napisy: ścieżka $selected nie jest dostępna dla ${channel.name}")
                }
            }

            fun sessionOrNew(): VlcSession {
                VlcRuntime.preferInternal = config.vlcInternal
                val session = vlcSession ?: VlcSession { status = it }.also { vlcSession = it }
                session.onFinished = { finishedHandler.get()?.invoke() }
                session.onPlaying = { applySavedAudio(); applySelectedSubtitle() }
                session.setVideoScale(config.videoScaleMode)
                session.setAudioLevel(config.appVolume, config.appMuted)
                return session
            }

            /** Nowa wersja EIT teraz/następne; krótka zwłoka, bo „teraz” i „następne” przychodzą osobno. */
            fun onStreamEit(channel: Channel, now: EitEvent?, next: EitEvent?) {
                if (playingChannel?.ref != channel.ref) return
                eitJob?.cancel()
                eitJob = scope.launch {
                    delay(800)
                    if (playingChannel?.ref != channel.ref) return@launch
                    val events = listOfNotNull(now, next)
                    val persist = config.eitReplace
                    val (changes, current) = withContext(Dispatchers.IO) {
                        val changes = epgRepo.applyEit(channel.ref, channel.name, events, persist)
                        changes to epgRepo.nowNext(channel.ref).first
                    }
                    if (playingChannel?.ref != channel.ref) return@launch
                    for ((old, new) in changes) {
                        logInfo(
                            "EIT: ${channel.name} – " + if (old == null) "nowa audycja ${new.title} ${EpgTime.range(new.begin, new.end)}"
                            else "zmiana: ${old.title} ${EpgTime.range(old.begin, old.end)} → ${new.title} ${EpgTime.range(new.begin, new.end)}",
                        )
                    }
                    current?.let { event ->
                        nowEvents = nowEvents + (serviceKey(channel.ref) to NowEvent(event.title, event.begin, event.end))
                    }
                    eitVersion++
                }
            }

            // Pasek kanału: bieżąca i następna audycja z EPG aplikacji (z EIT), jak w Androidzie.
            var bannerNowNext by remember { mutableStateOf<Pair<NowEvent?, NowEvent?>>(null to null) }
            LaunchedEffect(playingChannel?.ref, bannerGeneration, eitVersion, epgRefresh) {
                val channel = playingChannel
                if (channel == null) {
                    bannerNowNext = null to null
                    return@LaunchedEffect
                }
                val current = config
                fun EpgEvent.asNow() = NowEvent(title, begin, end)
                val local = withContext(Dispatchers.IO) { epgRepo.nowNext(channel.ref) }
                bannerNowNext = local.first?.asNow() to local.second?.asNow()
                if (local.first != null && local.second != null) return@LaunchedEffect
                // Brak w zapisanym EPG — EPG kanału z dekodera (w tle).
                val loaded = withContext(Dispatchers.IO) {
                    runCatching { epgRepo.load(DecoderClient(current), channel.ref) }.getOrNull()
                } ?: return@LaunchedEffect
                if (playingChannel?.ref != channel.ref) return@LaunchedEffect
                val nowS = System.currentTimeMillis() / 1000
                val cur = loaded.firstOrNull { it.begin <= nowS && nowS < it.end }
                val next = loaded.firstOrNull { it.begin >= (cur?.end ?: nowS) }
                bannerNowNext = cur?.asNow() to next?.asNow()
            }

            fun startChannel(channel: Channel, keepOldForPip: Boolean = false, tryBlocked: Boolean = false, onStarted: (() -> Unit)? = null) {
                playbackRequestGeneration++
                val key = serviceKey(channel.ref)
                val continuingTrial = blockedTrial == key && playingChannel?.let { serviceKey(it.ref) } == key
                if (isBlocked(channel.ref) && !tryBlocked && !continuingTrial) {
                    status = "Kanał ${channel.name} jest zablokowany."
                    return
                }
                if (!continuingTrial) blockedTrial = null
                val oldTs = timeshift
                val oldPlaying = playingChannel
                if (oldTs != null && oldPlaying != null && serviceKey(oldPlaying.ref) != serviceKey(channel.ref) &&
                    oldTs.buffer.isRecording &&
                    !backgroundBuffers.canPark(BackgroundTimeshift(oldPlaying, oldTs), removedKey = serviceKey(channel.ref))
                ) {
                    if (activeRecordings[serviceKey(oldPlaying.ref)]?.kind == "do-zmiany-kanalu") {
                        status = "Kończenie nagrania przed zmianą kanału."
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { oldTs.buffer.stopRecording("zmiana kanału") }
                                if (timeshift === oldTs && playingChannel?.ref == oldPlaying.ref) {
                                    startChannel(channel, keepOldForPip, tryBlocked, onStarted)
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                status = "Nie można zakończyć nagrania przed zmianą kanału: ${e.message}"
                                AppLog.i(status)
                            }
                        }
                    } else {
                        status = "Brak wolnego bufora: zamknij okno PiP lub zakończ inne nagranie."
                    }
                    return
                }
                saveRecordingPosition()
                finishSeekPreview()
                playingRecording = null
                recPendingTarget = null
                val client = DecoderClient(config)
                val auth = TimeshiftSession.basicAuth(config)
                val changedDecoder = listOfNotNull(playingChannel?.let { old -> timeshift?.let { BackgroundTimeshift(old, it) } }) +
                    backgroundBuffers.snapshot().map { it.second }
                if (changedDecoder.any { it.session.sourceUrl != client.streamUrl(it.channel) || it.session.authorization != auth }) {
                    logInfo("timeshift: zmieniono dekoder — zamykam poprzednie bufory i zapisuję trwające nagrania")
                    closeTimeshift()
                }
                streamTap?.let { tap ->
                    streamTap = null
                    scope.launch(Dispatchers.IO) { runCatching { tap.close() } }
                }
                val old = timeshift
                val oldChannel = playingChannel
                val targetKey = serviceKey(channel.ref)
                val same = old?.takeIf { oldChannel != null && serviceKey(oldChannel.ref) == targetKey }
                val cached = if (same == null) backgroundBuffers.take(targetKey) else null
                cached?.let(::closePipPlayer)
                val resumed = same ?: cached?.session
                timeshift = null
                tsPendingTarget = null
                if (old != null && old !== same) {
                    if (oldChannel != null && activeRecordings[serviceKey(oldChannel.ref)]?.kind == "do-zmiany-kanalu") {
                        scope.launch(Dispatchers.IO) { old.buffer.stopRecording("zmiana kanału") }
                    }
                    if (oldChannel != null && config.tsMin > 0 && (config.bgCount > 0 || keepOldForPip || old.buffer.isRecording) && old.buffer.failed == null) {
                        old.buffer.maxMin = if (config.bgBufMin < 0) config.tsMin else minOf(config.bgBufMin, config.tsMin)
                        val retained = backgroundBuffers.snapshot().count { it.second.pip != null || it.second.session.buffer.isRecording }
                        val required = retained + if (old.buffer.isRecording || keepOldForPip) 1 else 0
                        val limit = minOf(3, maxOf(backgroundLimit() + if (keepOldForPip) 1 else 0, required))
                        backgroundBuffers.park(serviceKey(oldChannel.ref), BackgroundTimeshift(oldChannel, old), limit)
                            .forEach(::evictBackground)
                    } else closeBuffer(old)
                }
                try {
                    val session = sessionOrNew()
                    val url = client.streamUrl(channel)
                    val sid = serviceSid(channel.ref)
                    val eit = if (!config.eitStream || sid <= 0) null else EitReader(sid) { now, next ->
                        EventQueue.invokeLater { onStreamEit(channel, now, next) }
                    }
                    // PAT/PMT jak na Androidzie: zapamiętany PMT kanału (wspólny z telewizorami) wstawiany, gdy dekoder go nie przyśle.
                    fun fixer(waitForPcr: Boolean) = TsStreamFixer(
                        sid = sid,
                        cachedPmt = { PmtStore.pmtOrBuilt(sid) },
                        onPmt = { section -> if (sid > 0 && PmtStore.putPmt(sid, section)) AppLog.i("TS: zapamiętano PMT kanału ${channel.name}") },
                        waitForPcr = waitForPcr,
                    )
                    val ts = resumed?.takeIf { it.buffer.failed == null && config.tsMin > 0 }?.also {
                        it.buffer.maxMin = config.tsMin
                    } ?: if (config.tsMin <= 0) null else runCatching {
                        TimeshiftSession(
                            TimeshiftBuffer(TimeshiftBuffer.dirFor(config), config.tsMin, writeBatchBytes = config.tsWriteBatch),
                            url,
                            TimeshiftSession.basicAuth(config),
                            eit?.let { reader -> reader::feed },
                            fixer(waitForPcr = true),
                        )
                    }.onFailure { AppLog.i("timeshift: nie udało się uruchomić (${it.message})") }.getOrNull()
                    timeshift = ts
                    if (resumed != null && resumed !== ts) closeBuffer(resumed)
                    val tap = if (ts != null) null else runCatching {
                        StreamTap(url, TimeshiftSession.basicAuth(config), eit?.let { reader -> reader::feed }) { fixer(waitForPcr = false) }
                    }.onFailure { AppLog.i("strumień: tunel nie działa (${it.message})") }.getOrNull()
                    streamTap = tap
                    session.resetFallbacks()
                    session.uhdHint = Regex("""(?i)\b(4k|uhd)\b""").containsMatchIn(channel.name)
                    session.startLabel = "kanał ${channel.name}"
                    session.play(ts?.liveUrl() ?: tap?.url ?: url, config)
                    if (eit != null && resumed == null) scope.launch {
                        delay(15_000)
                        if (playingChannel?.ref == channel.ref && eit.eitPackets == 0L) {
                            logInfo("EIT: dekoder nie wysyła EIT w strumieniu (Enigma2: Include EIT in http streams wyłączone?)")
                        }
                    }
                    val current = playingChannel
                    if (current != null && current.ref != channel.ref) previousChannel = current
                    playingChannel = channel
                    if (!isRecordingsBouquet(selectedBouquet?.ref) && selectedBouquet?.ref !in config.hiddenBouquets &&
                        channels.any { serviceKey(it.ref) == serviceKey(channel.ref) }
                    ) {
                        playList = channels
                        playBouquetRef = selectedBouquet?.ref
                    }
                    captureButton = null
                    logInfo("Otwieranie strumienia: ${channel.name}")
                    saveConfig(
                        config.copy(
                            lastBouquetRef = selectedBouquet?.ref?.takeIf { !isRecordingsBouquet(it) } ?: config.lastBouquetRef,
                            lastChannelRef = channel.ref,
                            history = ChannelHistory.push(
                                config.history,
                                HistoryEntry(channel.ref, channel.name, selectedBouquet?.ref?.takeIf { !isRecordingsBouquet(it) } ?: config.lastBouquetRef),
                                config.historyLimit,
                            ),
                        ),
                    )
                    if (tryBlocked) blockedTrial = key
                    dropOrphanBuffers()
                    onStarted?.invoke()
                } catch (e: Exception) {
                    if (resumed != null && resumed !== timeshift) closeBuffer(resumed)
                    closeTimeshift(preserveRecording = true)
                    status = e.message ?: "Nie udało się uruchomić VLC."
                }
            }

            fun closePip(background: BackgroundTimeshift) {
                closePipPlayer(background)
                backgroundBuffers.trim(backgroundLimit()).forEach(::closeBackground)
            }

            fun addPipChannel(channel: Channel, position: Int? = null, bouquetRef: String? = null) {
                if (isBlocked(channel.ref)) {
                    status = "Kanał ${channel.name} jest zablokowany — nie można dodać go do PiP."
                    return
                }
                if (!config.pipEnabled || config.tsMin <= 0 || (timeshift == null && playingRecording == null)) {
                    status = "PiP wymaga włączonego timeshiftu i odtwarzania."
                    return
                }
                val key = serviceKey(channel.ref)
                if (playingChannel?.let { serviceKey(it.ref) } == key) {
                    status = "Ten kanał jest już na głównym ekranie."
                    return
                }
                if (pipWindows.size >= 3) {
                    status = "Wszystkie okna PiP są zajęte."
                    return
                }
                var background = backgroundBuffers.snapshot().firstOrNull { it.first == key }?.second
                if (background?.pip != null) {
                    status = "Kanał jest już w PiP."
                    return
                }
                val created = background == null
                if (created) {
                    if (backgroundBuffers.snapshot().size >= 3) {
                        val victim = backgroundBuffers.oldestUnprotected()
                        if (victim == null) {
                            status = "Brak wolnego bufora: pozostałe kanały nagrywają się lub są w PiP."
                            return
                        }
                        backgroundBuffers.take(victim.first)?.let(::evictBackground)
                    }
                    try {
                        val sid = serviceSid(channel.ref)
                        val fixer = TsStreamFixer(
                            sid = sid,
                            cachedPmt = { PmtStore.pmtOrBuilt(sid) },
                            onPmt = { section -> if (sid > 0) PmtStore.putPmt(sid, section) },
                            waitForPcr = true,
                        )
                        val length = if (config.bgBufMin < 0 || config.bgCount == 0) config.tsMin else minOf(config.bgBufMin, config.tsMin)
                        background = BackgroundTimeshift(
                            channel,
                            TimeshiftSession(
                                TimeshiftBuffer(TimeshiftBuffer.dirFor(config), length, writeBatchBytes = config.tsWriteBatch),
                                DecoderClient(config).streamUrl(channel),
                                TimeshiftSession.basicAuth(config),
                                fixer = fixer,
                            ),
                        )
                    } catch (e: Exception) {
                        status = "Nie można utworzyć bufora PiP: ${e.message}"
                        return
                    }
                }
                val target = background ?: return
                var player: VlcSession? = null
                try {
                    lateinit var createdPlayer: VlcSession
                    createdPlayer = VlcSession(audioEnabled = false, keyFramesOnly = true) { error ->
                        if (target.pip === createdPlayer) {
                            status = "PiP ${channel.name}: $error Ponawiam."
                        }
                    }
                    player = createdPlayer
                    createdPlayer.frames.frameLimit = 480 to 270
                    target.pip = createdPlayer
                    pipWindows = pipWindows.toMutableList().apply {
                        add((position ?: size).coerceIn(0, size), target)
                    }
                    if (created) backgroundBuffers.park(key, target, backgroundLimit()).forEach(::closeBackground)
                    createdPlayer.startLabel = "PiP ${channel.name}"
                    val previousEntry = ChannelHistory.parse(config.history).firstOrNull { serviceKey(it.ref) == key }
                    val bouquet = bouquetRef?.takeIf { it.isNotBlank() && !isRecordingsBouquet(it) }
                        ?: if (created) selectedBouquet?.ref?.takeIf { !isRecordingsBouquet(it) } else previousEntry?.bouquet
                    saveConfig(config.copy(history = ChannelHistory.addPip(
                        config.history,
                        HistoryEntry(channel.ref, channel.name, bouquet ?: previousEntry?.bouquet ?: config.lastBouquetRef),
                        config.historyLimit,
                    )))
                } catch (e: Exception) {
                    if (target.pip != null) closePipPlayer(target) else player?.close()
                    if (created) {
                        backgroundBuffers.take(key)
                        closeBuffer(target.session)
                    }
                    status = "Nie można uruchomić PiP: ${e.message}"
                }
            }

            LaunchedEffect(pipWindows, config.pipFrameMs) {
                pipWindows.forEach { background ->
                    val player = background.pip ?: return@forEach
                    launch {
                        while (background.pip === player) {
                            try {
                                player.frames.displayIntervalMs = config.pipFrameMs.toLong()
                                val before = player.frames.count.get()
                                player.play(
                                    background.session.secondaryUrlAt(monotonicMs() - 2_000),
                                    config.copy(vlcRender = "cpu", vlcHwMode = "off", vlcFullRes = false, keepLastFrame = true),
                                )
                                var lastFrame = before
                                while (background.pip === player) {
                                    delay(maxOf(10_000L, config.pipFrameMs.toLong() * 3))
                                    val current = player.frames.count.get()
                                    if (current == lastFrame) {
                                        status = "PiP ${background.channel.name}: brak klatki, ponawiam."
                                        break
                                    }
                                    lastFrame = current
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                status = "PiP ${background.channel.name}: ${e.message}"
                                closePip(background)
                                break
                            }
                            delay(1_000)
                        }
                    }
                }
            }

            fun swapPip(background: BackgroundTimeshift) {
                val previous = playingChannel
                if (previous == null || playingRecording != null) {
                    status = "Zamiana PiP jest dostępna podczas oglądania kanału."
                    return
                }
                if (isBlocked(previous.ref)) {
                    status = "Odblokuj bieżący kanał przed zamianą PiP."
                    return
                }
                val position = pipWindows.indexOf(background)
                if (position < 0) return
                startChannel(background.channel, keepOldForPip = true) {
                    addPipChannel(previous, position)
                }
            }

            fun selectChannel(channel: Channel) {
                tsRecoveryChannel = null
                val pip = pipWindows.firstOrNull { serviceKey(it.channel.ref) == serviceKey(channel.ref) }
                if (pip != null && playingChannel != null && playingRecording == null) swapPip(pip)
                else startChannel(channel)
            }

            val localRecordingServer = remember { LocalRecordingServer { LocalRecordings.root(config) } }
            DisposableEffect(Unit) { onDispose { localRecordingServer.close() } }

            fun playRecording(recording: Recording) {
                playbackRequestGeneration++
                blockedTrial = null
                if (!closeTimeshift(preserveRecording = true)) return
                saveRecordingPosition()
                finishSeekPreview()
                recPendingTarget = null
                try {
                    val session = sessionOrNew()
                    val start = recPositions.get(recording.path)
                    val url = if (recording.path.startsWith(LOCAL_PREFIX)) localRecordingServer.url(recording)
                    else DecoderClient(config).recordingUrl(recording.path)
                    recordingProgrammes = LocalRecordings.dirOf(config, recording)
                        ?.let { dir -> runCatching { programmesFrom(LocalRecordings.readInfo(dir)) }.getOrNull() }
                        .orEmpty()
                    session.startLabel = "nagranie"
                    session.play(url, config, start, recording = true)
                    playingChannel?.let { previousChannel = it }
                    playingChannel = null
                    playingRecording = recording
                    bannerVisible = false
                    showPlaybackBar()
                    status = "Nagranie: ${recording.title}" +
                        if (start > 0) " — wznowienie od ${formatDuration(start)}" else ""
                } catch (e: Exception) {
                    status = e.message ?: "Nie udało się odtworzyć nagrania."
                }
            }

            fun stopPlayback(message: String) {
                playbackRequestGeneration++
                blockedTrial = null
                saveRecordingPosition()
                finishSeekPreview()
                recPendingTarget = null
                pipWindows.toList().forEach(::closePip)
                if (!closeTimeshift(preserveRecording = true)) return
                showChannelList = false
                vlcSession = null
                playingChannel?.let { previousChannel = it }
                playingChannel = null
                playingRecording = null
                playbackBarVisible = false
                status = message
            }

            fun restartPlayback() {
                val channel = playingChannel ?: return
                vlcSession = null
                selectChannel(channel)
            }

            suspend fun loadRecordings(dir: String, select: String? = null): Boolean {
                val generation = ++bouquetLoadGeneration
                selectedBouquet = RECORDINGS_BOUQUET
                channels = emptyList()
                nowEvents = emptyMap()
                channelListSelected = 0
                busy = true
                return try {
                    val current = config
                    val (directory, items) = withContext(Dispatchers.IO) { DecoderClient(current).movies(dir) }
                    if (generation != bouquetLoadGeneration) return false
                    recDir = directory
                    val rows = buildList {
                        if (recStack.isNotEmpty()) add(Recording(REC_UP, "‹ wstecz", isDir = true))
                        addAll(items)
                    }
                    recRows = rows.associateBy { REC_PREFIX + it.path }
                    var number = 0
                    channels = rows.map { Channel(if (it.isDir) 0 else ++number, it.title, REC_PREFIX + it.path) }
                    val wanted = select ?: playingRecording?.path
                    channelListSelected = channels.indexOfFirst { it.ref == REC_PREFIX + wanted }.coerceAtLeast(0)
                    status = "Nagrania w $directory: $number."
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (generation != bouquetLoadGeneration) return false
                    channels = emptyList()
                    recRows = emptyMap()
                    status = "Nie udało się pobrać nagrań: ${e.message ?: "nieznany błąd"}"
                    false
                } finally {
                    if (generation == bouquetLoadGeneration) busy = false
                }
            }

            suspend fun loadLocalRecordings(select: String? = null): Boolean {
                val generation = ++bouquetLoadGeneration
                busy = false
                selectedBouquet = LOCAL_RECORDINGS_BOUQUET
                channels = emptyList()
                nowEvents = emptyMap()
                channelListSelected = 0
                val current = config
                val items = withContext(Dispatchers.IO) { runCatching { LocalRecordings.list(current) }.getOrDefault(emptyList()) }
                if (generation != bouquetLoadGeneration) return false
                recRows = items.associateBy { REC_PREFIX + it.path }
                channels = items.mapIndexed { index, item -> Channel(index + 1, item.title, REC_PREFIX + item.path) }
                val wanted = select ?: playingRecording?.path
                channelListSelected = channels.indexOfFirst { it.ref == REC_PREFIX + wanted }.coerceAtLeast(0)
                logInfo("Nagrania lokalne: ${items.size} w ${LocalRecordings.root(current).path}")
                if (items.isEmpty()) status = "Brak nagrań lokalnych — nagrywanie: długie OK na pasku timeshiftu albo Menu → Nagraj z timeshiftu."
                return true
            }

            fun openRecordingDir(row: Recording) {
                if (row.path == REC_UP) {
                    val parent = recStack.lastOrNull() ?: return
                    val child = recDir
                    recStack = recStack.dropLast(1)
                    scope.launch { loadRecordings(parent, select = child) }
                } else {
                    recStack = recStack + recDir
                    scope.launch { loadRecordings(row.path) }
                }
            }

            suspend fun loadBouquetChannels(bouquet: Bouquet): Boolean {
                if (bouquet.ref == REC_BOUQUET) return loadRecordings(recDir)
                if (bouquet.ref == LOCAL_REC_BOUQUET) return loadLocalRecordings()
                val currentCatalog = catalog ?: return false
                val generation = ++bouquetLoadGeneration
                val selectedRef = channels.getOrNull(channelListSelected)?.ref.takeIf { selectedBouquet?.ref == bouquet.ref }
                selectedBouquet = bouquet
                channels = emptyList()
                nowEvents = emptyMap()
                channelListSelected = 0
                busy = true
                return try {
                    val current = config
                    val loaded = withContext(Dispatchers.IO) { DecoderClient(current).loadChannels(bouquet, currentCatalog.usesPlugin) }
                    if (generation != bouquetLoadGeneration || catalog !== currentCatalog) return false
                    bouquetCounts[bouquet.ref] = loaded.size
                    val step = numberingStep(current, currentCatalog)
                    if (generation != bouquetLoadGeneration || catalog !== currentCatalog) return false
                    val ordered = BouquetOrder.arrange(currentCatalog.bouquets, current.bouquetOrder)
                    channels = ChannelNumbering.apply(loaded, ordered.indexOfFirst { it.ref == bouquet.ref }, step)
                    channelListSelected = channels.indexOfFirst { it.ref == selectedRef }.coerceAtLeast(0)
                    logInfo("Kanały w bukiecie „${bouquet.name}”: ${channels.size}.")
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (generation != bouquetLoadGeneration) return false
                    channels = emptyList()
                    status = e.message ?: "Nie udało się pobrać kanałów."
                    false
                } finally {
                    if (generation == bouquetLoadGeneration) busy = false
                }
            }

            fun selectBouquet(bouquet: Bouquet) {
                scope.launch { loadBouquetChannels(bouquet) }
            }

            fun connect(autoStart: Boolean) {
                scope.launch {
                    busy = true
                    status = "Łączenie z dekoderem…"
                    val result = try {
                        val current = config
                        withContext(Dispatchers.IO) { DecoderClient(current).loadBouquets() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        status = e.message ?: "Nie udało się połączyć z dekoderem."
                        null
                    } finally {
                        busy = false
                    }
                    if (result == null) return@launch
                    bouquetLoadGeneration++
                    bouquetCounts.clear()
                    catalog = result
                    refreshVisibleMembers()
                    pluginStatus = if (result.usesPlugin) "jest — połączono przez EPG Scan" else "brak — połączono przez OpenWebif"
                    logInfo("Połączono przez ${if (result.usesPlugin) "EPG Scan" else "OpenWebif"}; bukiety: ${result.bouquets.size}.")
                    val visible = visibleBouquets()
                    val startFromSettings = autoStart && !config.resumeLast && config.startChannelRef.isNotBlank()
                    val preferredBouquet = if (startFromSettings) config.startBouquetRef else config.lastBouquetRef
                    val bouquet = visible.firstOrNull { it.ref == preferredBouquet } ?: visible.firstOrNull() ?: return@launch
                    if (!loadBouquetChannels(bouquet) || !autoStart) return@launch
                    val target = when {
                        config.resumeLast -> channels.firstOrNull { it.ref == config.lastChannelRef }
                        startFromSettings -> channels.firstOrNull { it.ref == config.startChannelRef } ?: channels.firstOrNull()
                        else -> channels.firstOrNull()
                    }
                    target?.let { selectChannel(it) }
                }
            }

            fun fetchPicons(fresh: Boolean, manual: Boolean) {
                val currentCatalog = catalog
                if (currentCatalog == null) {
                    if (manual) status = "Najpierw połącz się z dekoderem."
                    return
                }
                if (piconsBusy) return
                scope.launch {
                    piconsBusy = true
                    val current = config
                    val bouquets = visibleBouquets()
                    try {
                        val result = withContext(Dispatchers.IO) {
                            if (fresh) Picons.clear()
                            val all = bouquets.flatMap { bouquet ->
                                piconStatus = "Kanały: ${bouquet.name}…"
                                runCatching { DecoderClient(current).loadChannels(bouquet, currentCatalog.usesPlugin) }
                                    .getOrDefault(emptyList())
                            }.distinctBy { serviceKey(it.ref) }
                            all.size to Picons.fetch(current, all, currentCatalog.usesPlugin) { piconStatus = it }
                        }
                        piconStatus = "ikony: ${result.second.count}/${result.first} kanałów"
                        piconVersion++
                        saveConfig(config.copy(
                            lastPiconFetchDay = LocalDate.now().toString(),
                            piconPackIdentity = result.second.packIdentity ?: config.piconPackIdentity,
                        ))
                        if (manual) status = "Ikony kanałów: ${result.second.count} z ${result.first}."
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        piconStatus = "błąd: ${e.message}"
                        if (manual) status = "Nie udało się pobrać ikon: ${e.message}"
                    } finally {
                        piconsBusy = false
                    }
                }
            }

            LaunchedEffect(catalog) {
                if (catalog == null || !config.picons) return@LaunchedEffect
                val due = config.epgUpdateMode == DesktopConfig.EPG_UPDATE_STARTUP ||
                    config.lastPiconFetchDay != LocalDate.now().toString()
                if (due) fetchPicons(fresh = false, manual = false)
            }

            var audioSyncStatus by remember { mutableStateOf("") }
            var audioSyncBusy by remember { mutableStateOf(false) }
            var audioSyncJob by remember { mutableStateOf<Job?>(null) }

            /** Ścieżki dźwięku z dekoderem (wspólne z Androidem); wymaga wtyczki EPG Scan. */
            fun syncAudio(manual: Boolean) {
                val currentCatalog = catalog
                if (currentCatalog == null || !currentCatalog.usesPlugin) {
                    if (manual) status = "Synchronizacja ścieżek wymaga połączenia przez wtyczkę EPG Scan."
                    return
                }
                if (!config.channelSync) {
                    if (manual) status = "Synchronizacja z dekoderem jest wyłączona (Ustawienia → Dekoder Enigma2)."
                    return
                }
                if (audioSyncBusy || !config.backupDecision) return
                audioSyncBusy = true
                val current = config
                scope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) { syncAudioChoices(current, audioChoices, appVersion()) }
                        audioSyncStatus = "${LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))} — $result"
                        AppLog.i("synchronizacja ścieżek dźwięku: $result")
                        if (manual) status = "Ścieżki dźwięku: $result."
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        audioSyncStatus = "błąd: ${e.message}"
                        AppLog.i("synchronizacja ścieżek dźwięku: błąd ${e.message}")
                        if (manual) status = "Nie udało się zsynchronizować ścieżek: ${e.message}"
                    } finally {
                        audioSyncBusy = false
                    }
                }
            }

            /** Po zmianie wyboru — wysyłka po chwili (kilka zmian pod rząd to jedna synchronizacja). */
            fun scheduleAudioSync() {
                if (!config.audioSync) return
                audioSyncJob?.cancel()
                audioSyncJob = scope.launch {
                    delay(5_000)
                    syncAudio(manual = false)
                }
            }

            LaunchedEffect(catalog) {
                if (catalog?.usesPlugin == true) syncAudio(manual = false)
            }
            // Kopia ustawień na dekoderze po zmianach (z opóźnieniem — kilka zmian to jeden zapis).
            val backupKey = remember(config) { runCatching { SettingsBackup.backup(config).toString() }.getOrDefault("") }
            LaunchedEffect(backupKey) {
                delay(30_000)
                if (catalog?.usesPlugin == true) syncAudio(manual = false)
            }

            var epgLastAttempt by remember { mutableLongStateOf(0L) }
            var epgStoreCount by remember { mutableIntStateOf(epgRepo.store.count()) }

            fun syncEpg(manual: Boolean) {
                val currentCatalog = catalog
                if (currentCatalog == null) {
                    if (manual) status = "Najpierw połącz się z dekoderem."
                    return
                }
                if (epgSyncBusy) return
                epgSyncBusy = true
                epgLastAttempt = System.currentTimeMillis()
                val current = config
                val bouquets = visibleBouquets()
                scope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) {
                            EpgSync.run(
                                current,
                                currentCatalog.usesPlugin,
                                epgRepo.store,
                                channels = {
                                    bouquets.flatMap { bouquet ->
                                        epgSyncStatus = "EPG: kanały ${bouquet.name}…"
                                        runCatching { DecoderClient(current).loadChannels(bouquet, currentCatalog.usesPlugin) }
                                            .getOrDefault(emptyList())
                                    }.filterNot { it.ref.startsWith(REC_PREFIX) }.distinctBy { serviceKey(it.ref) }
                                },
                                manual = manual,
                            ) { epgSyncStatus = it }
                        }
                        epgRepo.invalidate()
                        epgStoreCount = epgRepo.store.count()
                        epgSyncStatus = "EPG: ${result.message}"
                        val now = System.currentTimeMillis()
                        saveConfig(
                            config.copy(
                                lastEpgFetch = now,
                                epgPackIdentity = result.packIdentity ?: config.epgPackIdentity,
                                epgPackCheckAt = now,
                            ),
                        )
                        AppLog.i("epg: ${result.message}")
                        if (manual) status = "EPG: ${result.message}."
                        epgStartupDone = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        epgSyncStatus = "błąd EPG: ${e.message}"
                        AppLog.i("epg: błąd pobierania: ${e.message}")
                        if (manual) status = "Nie udało się pobrać EPG: ${e.message}"
                    } finally {
                        epgSyncBusy = false
                    }
                }
            }

            LaunchedEffect(catalog) {
                val currentCatalog = catalog ?: return@LaunchedEffect
                while (true) {
                    // Po błędzie ponawiaj najwcześniej po 30 minutach.
                    val backoff = System.currentTimeMillis() - epgLastAttempt < 30 * 60_000L
                    if (!backoff && EpgSync.isDue(config, currentCatalog.usesPlugin, epgStartupDone)) syncEpg(manual = false)
                    delay(60_000)
                }
            }

            LaunchedEffect(Unit) {
                if (config.host.isNotBlank() && config.backupDecision) connect(autoStart = true)
            }

            // ---------- Kopia ustawień przy pierwszej konfiguracji (jak w Androidzie) ----------
            var backupCheckRunning by remember { mutableStateOf(false) }
            fun finishBackupDecision(updated: DesktopConfig = config, message: String? = null) {
                saveConfig(updated.copy(backupDecision = true), message)
                connect(autoStart = true)
            }
            fun showChoice(choice: SettingsChoice) {
                if (!navigator.isOpen) navigator.open(SettingsScreen.DECODER)
                navigator.openChoice(choice)
            }
            fun profileLabel(profile: DeviceProfile, stamp: DateTimeFormatter): String {
                val own = profile.file == "device-${syncDeviceId()}.json"
                val kind = if (own) "ten komputer" else if (profile.isWindows) "Windows" else "Android"
                val time = Instant.ofEpochMilli(profile.updated).atZone(java.time.ZoneId.systemDefault()).format(stamp)
                return "${profile.name.ifBlank { profile.model }}  •  $kind, $time"
            }
            fun checkInitialBackup() {
                if (backupCheckRunning || config.backupDecision || config.host.isBlank()) return
                backupCheckRunning = true
                val current = config
                status = "Sprawdzam kopie ustawień na dekoderze…"
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            parseDeviceProfiles(DecoderClient(current).syncDevices())
                                .filter { it.backup != null }
                                .sortedByDescending { it.file == "device-${syncDeviceId()}.json" }
                        }
                    }
                    backupCheckRunning = false
                    if (config.host != current.host || config.backupDecision) return@launch
                    result.onFailure { error ->
                        AppLog.i("kopia ustawień: błąd pobierania: ${error.message}")
                        showChoice(
                            SettingsChoice(
                                "Kopia ustawień",
                                listOf("Ponów", "Kontynuuj bez kopii"),
                                0,
                                body = "Nie udało się sprawdzić kopii ustawień (wymaga wtyczki EPG Scan): " +
                                    "${error.message ?: "brak odpowiedzi"}.\n\nMożesz ponowić próbę lub kontynuować bez kopii.",
                            ) { if (it == 0) checkInitialBackup() else finishBackupDecision() },
                        )
                    }.onSuccess { profiles ->
                        if (profiles.isEmpty()) {
                            AppLog.i("kopia ustawień: brak profili na dekoderze")
                            finishBackupDecision()
                            return@onSuccess
                        }
                        AppLog.i("kopia ustawień: znaleziono ${profiles.size} profili")
                        val stamp = DateTimeFormatter.ofPattern("dd.MM HH:mm")
                        val labels = profiles.map { profileLabel(it, stamp) }
                        showChoice(
                            SettingsChoice(
                                "Znaleziono kopie ustawień",
                                labels + "Nie importuj — ustawienia domyślne",
                                0,
                                body = "Na dekoderze są zapisane kopie ustawień (tego komputera i innych odbiorników). Możesz przywrócić " +
                                    "jedną z nich albo zacząć od domyślnych. Import obejmuje też PIN, hasła i token wtyczki; adres dekodera pozostaje bez zmian." +
                                    " Z Androida przenoszone są ustawienia wspólne (porty, logowanie, czasy, wygląd, timeshift, EPG).",
                            ) { index ->
                                val profile = profiles.getOrNull(index)
                                val backup = profile?.backup
                                if (profile == null || backup == null) {
                                    finishBackupDecision()
                                } else {
                                    val restored = SettingsBackup.restore(config, backup)
                                    universalBindings = UniversalRemoteMap.parse(restored.config.universalRemoteBindings)
                                    if (restored.config.windowMode != windowMode) setWindowMode(restored.config.windowMode)
                                    AppLog.i("kopia ustawień: przywrócono ${restored.count} ustawień z ${profile.name}")
                                    finishBackupDecision(
                                        restored.config,
                                        "Przeniesiono ${restored.count} ustawień z „${profile.name.ifBlank { profile.model }}”.",
                                    )
                                }
                            },
                        )
                    }
                }
            }
            /** Ustawienia z profilu innego odbiornika (Android albo inny komputer), jak w Androidzie. */
            fun importFromProfile() {
                val current = config
                status = "Wczytuję profile odbiorników z dekodera…"
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            parseDeviceProfiles(DecoderClient(current).syncDevices())
                                .filter { it.backup != null }
                                .sortedByDescending { it.file == "device-${syncDeviceId()}.json" }
                        }
                    }
                    result.onFailure { status = "Nie udało się pobrać profili (wymaga wtyczki EPG Scan): ${it.message}" }
                        .onSuccess { profiles ->
                            if (profiles.isEmpty()) {
                                status = "Na dekoderze nie ma kopii ustawień."
                                return@onSuccess
                            }
                            val stamp = DateTimeFormatter.ofPattern("dd.MM HH:mm")
                            showChoice(
                                SettingsChoice(
                                    "Przywróć lub przenieś ustawienia",
                                    profiles.map { profileLabel(it, stamp) },
                                    0,
                                    body = "Ustawienia z wybranego profilu zastąpią bieżące (adres dekodera zostaje). Z Androida przenoszone są " +
                                        "ustawienia wspólne.",
                                ) { index ->
                                    val profile = profiles[index]
                                    val backup = profile.backup
                                    if (backup != null) {
                                        val restored = SettingsBackup.restore(config, backup)
                                        universalBindings = UniversalRemoteMap.parse(restored.config.universalRemoteBindings)
                                        if (restored.config.windowMode != windowMode) setWindowMode(restored.config.windowMode)
                                        AppLog.i("kopia ustawień: przeniesiono ${restored.count} ustawień z ${profile.name}")
                                        saveConfig(
                                            restored.config.copy(backupDecision = true),
                                            "Przeniesiono ${restored.count} ustawień z „${profile.name.ifBlank { profile.model }}”.",
                                        )
                                        connect(autoStart = false)
                                    }
                                },
                            )
                        }
                }
            }

            LaunchedEffect(config.host, config.pluginPort, config.backupDecision) {
                if (config.host.isBlank() || config.backupDecision) return@LaunchedEffect
                delay(500)
                checkInitialBackup()
            }

            fun savePhysicalBinding(button: VirtualRemoteKey, id: String, label: String) {
                universalBindings = UniversalRemoteMap.assign(universalBindings, button, id)
                saveConfig(
                    config.copy(universalRemoteBindings = UniversalRemoteMap.encode(universalBindings)),
                    "Przypisano $label → ${button.label}.",
                )
                captureButton = null
            }

            fun changeChannel(offset: Int): Boolean {
                val anchor = playingChannel ?: previousChannel ?: return false
                val list = playList.ifEmpty { channels.filterNot { it.ref.startsWith(REC_PREFIX) } }
                val current = list.indexOfFirst { it.ref == anchor.ref }
                if (current < 0 || list.isEmpty()) return false
                val next = (current + offset).mod(list.size)
                selectChannel(list[next])
                return true
            }

            fun zap(up: Boolean) {
                changeChannel(if (up != config.invertUpDown) 1 else -1)
            }

            fun openChannelList() {
                historySection = null
                if (selectedBouquet == null) {
                    status = "Połącz się z dekoderem: Menu → Ustawienia → Dekoder Enigma2."
                    return
                }
                if (isRecordingsBouquet(selectedBouquet?.ref)) {
                    val bouquet = channelListBouquet(selectedBouquet, visibleBouquets(), playBouquetRef, config.lastBouquetRef)
                    if (bouquet == null) {
                        status = "Brak dostępnych bukietów kanałów."
                        return
                    }
                    scope.launch {
                        showChannelList = true
                        if (loadBouquetChannels(bouquet) && showChannelList && historySection == null) {
                            val ref = playingChannel?.ref ?: previousChannel?.ref ?: config.lastChannelRef
                            channelListSelected = channels.indexOfFirst { serviceKey(it.ref) == serviceKey(ref) }.coerceAtLeast(0)
                        }
                    }
                    return
                }
                val playingRef = playingChannel?.ref ?: playingRecording?.let { REC_PREFIX + it.path }
                channelListSelected = channels.indexOfFirst { it.ref == playingRef }.coerceAtLeast(0)
                showChannelList = true
            }

            fun openPipMenu(onBack: (() -> Unit)? = null) {
                if (!config.pipEnabled || config.tsMin <= 0 || (timeshift == null && playingRecording == null)) {
                    status = "PiP wymaga włączonego timeshiftu i odtwarzania."
                    onBack?.invoke()
                    return
                }
                val options = mutableListOf<Pair<String, () -> Unit>>()
                pipWindows.forEachIndexed { index, background ->
                    if (playingChannel != null && playingRecording == null) {
                        options += "PiP ${index + 1}: ${background.channel.name} — zamień z głównym" to { swapPip(background) }
                    }
                    options += "PiP ${index + 1}: ${background.channel.name} — zamknij" to { closePip(background) }
                }
                if (pipWindows.size < 3) {
                    backgroundBuffers.snapshot().map { it.second }.filter { it.pip == null }.forEach { background ->
                        options += "Pokaż bufor: ${background.channel.name}" to { addPipChannel(background.channel) }
                    }
                    options += "Wybierz kanał z listy" to {
                        pipPicking = true
                        if (selectedBouquet == null || isRecordingsBouquet(selectedBouquet?.ref)) {
                            val bouquet = visibleBouquets().firstOrNull()
                            if (bouquet == null) {
                                pipPicking = false
                                status = "Brak bukietów kanałów."
                            } else scope.launch {
                                if (loadBouquetChannels(bouquet)) showChannelList = true else pipPicking = false
                            }
                        } else openChannelList()
                    }
                }
                if (pipWindows.isNotEmpty()) options += "Zamknij wszystkie PiP" to {
                    pipWindows.toList().forEach(::closePip)
                }
                quickPick = QuickPick("Obraz w obrazie", options.map { it.first }, 0, onBack = onBack) { options[it].second() }
            }

            fun openRecordingsList(local: Boolean = false, select: String? = null, fromHistory: Boolean = false) {
                historySection = if (fromHistory) {
                    if (local) LOCAL_REC_BOUQUET else REC_BOUQUET
                } else null
                val requestedSection = historySection
                scope.launch {
                    val loaded = if (local) loadLocalRecordings(select)
                    else if (selectedBouquet?.ref != REC_BOUQUET || channels.isEmpty()) loadRecordings(recDir)
                    else {
                        val playingRef = playingRecording?.let { REC_PREFIX + it.path }
                        channelListSelected = channels.indexOfFirst { it.ref == playingRef }.coerceAtLeast(0)
                        true
                    }
                    if (loaded && historySection == requestedSection) showChannelList = true
                }
            }

            fun activateListRow(row: Channel) {
                if (historySection == HistorySections.HISTORY) {
                    onHistoryPlay?.invoke(row)
                    return
                }
                val recording = recRows[row.ref]
                if (pipPicking) {
                    if (row.ref.startsWith(REC_PREFIX) || isRecordingsBouquet(selectedBouquet?.ref)) {
                        status = "Do PiP wybierz kanał telewizyjny."
                    } else {
                        pipPicking = false
                        showChannelList = false
                        addPipChannel(row)
                    }
                    return
                }
                if (row.ref.startsWith(REC_PREFIX) && recording != null) {
                    if (recording.isDir) openRecordingDir(recording)
                    else {
                        showChannelList = false
                        historySection = null
                        playRecording(recording)
                    }
                } else {
                    showChannelList = false
                    selectChannel(row)
                }
            }

            fun togglePlaybackPause() {
                val session = vlcSession ?: return
                tsPendingTarget = null
                recPendingTarget = null
                finishSeekPreview()
                session.togglePause()
                if (session.isPaused) saveRecordingPosition()
                if (playingRecording != null || timeshift != null) showPlaybackBar()
                status = if (session.isPaused) "Pauza." else "Odtwarzanie wznowione."
            }

            suspend fun previewSeek(url: String, startMs: Long, label: String, minimumDelay: Long, recording: Boolean = false, commit: () -> Unit) {
                val started = monotonicMs()
                var preview: VlcSession? = null
                try {
                    if (config.seekPreview) {
                        try {
                            delay(150)
                            val player = VlcSession(audioEnabled = false) { error ->
                                if (seekPreviewPlayer === preview) {
                                    status = "Podgląd przewijania niedostępny: $error"
                                }
                            }
                            preview = player
                            player.frames.frameLimit = 480 to 270
                            seekPreviewLabel = label
                            seekPreviewReady = false
                            seekPreviewPlayer = player
                            player.startLabel = "podgląd przewijania"
                            player.play(url, config.copy(vlcRender = "cpu", vlcHwMode = "off", vlcFullRes = false, keepLastFrame = false), startMs, recording = recording)
                            while (player.frames.count.get() == 0L && monotonicMs() - started < 2_500) delay(50)
                            if (player.frames.count.get() > 0) {
                                player.pause()
                                seekPreviewReady = true
                                delay(700)
                            } else {
                                status = "Nie udało się uzyskać klatki podglądu przewijania."
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            AppLog.i("podgląd: błąd VLC (${e.message})")
                            status = "Podgląd przewijania niedostępny: ${e.message}"
                        }
                    }
                    val remaining = minimumDelay - (monotonicMs() - started)
                    if (remaining > 0) delay(remaining)
                    commit()
                } finally {
                    if (seekPreviewPlayer === preview) {
                        seekPreviewPlayer = null
                        seekPreviewReady = false
                    }
                    preview?.let { runCatching { it.close() }.onFailure { error -> AppLog.i("podgląd: błąd zamykania (${error.message})") } }
                }
            }

            fun seekRecording(deltaMs: Long) {
                val session = vlcSession ?: return
                val position = session.time()
                if (position < 0) return
                val length = session.length()
                val target = recordingSeekTarget(position, recPendingTarget, deltaMs, length)
                pauseForSeekPreview()
                recPendingTarget = target
                recPendingGeneration++
                showPlaybackBar()
            }

            LaunchedEffect(recPendingGeneration, recPendingTarget, playingRecording) {
                val target = recPendingTarget ?: return@LaunchedEffect
                val recording = playingRecording ?: return@LaunchedEffect
                val session = vlcSession ?: return@LaunchedEffect
                val url = if (recording.path.startsWith(LOCAL_PREFIX)) localRecordingServer.url(recording)
                else DecoderClient(config).recordingUrl(recording.path)
                previewSeek(url, target, formatDuration(target), if (config.seekPreview) 700 else 0, recording = true) {
                    if (playingRecording == recording && vlcSession === session && recPendingTarget == target) {
                        recPendingTarget = null
                        val preservePause = seekMainPlayer === session && seekMainWasPaused
                        session.seekTo(target)
                        if (!preservePause && session.isPaused) session.resume()
                        finishSeekPreview(restore = false)
                    }
                }
            }

            fun stopRecordingToList() {
                val recording = playingRecording ?: return
                stopPlayback("Nagranie zatrzymane: ${recording.title}")
                openRecordingsList(local = recording.path.startsWith(LOCAL_PREFIX), select = recording.path)
            }

            fun timeshiftShown(ts: TimeshiftSession, session: VlcSession): Long = ts.shownWall(session.time())

            fun timeshiftShifted(): Boolean {
                val ts = timeshift ?: return false
                val session = vlcSession ?: return false
                return session.isPaused || monotonicMs() - timeshiftShown(ts, session) > LIVE_MARGIN_MS
            }

            fun timeshiftPlay(target: TimeshiftTarget) {
                val ts = timeshift ?: return
                val session = vlcSession ?: return
                val url = when (target) {
                    TimeshiftTarget.Live -> ts.liveUrl()
                    is TimeshiftTarget.At -> ts.urlAt(target.wall)
                }
                session.startLabel = "timeshift — przewinięcie"
                session.play(url, config)
                showPlaybackBar()
            }

            fun timeshiftGoLive() {
                if (timeshift == null) return
                tsPendingTarget = null
                finishSeekPreview()
                if (!timeshiftShifted()) {
                    status = "Już na żywo."
                    showPlaybackBar()
                    return
                }
                timeshiftPlay(TimeshiftTarget.Live)
                status = "Na żywo."
            }

            fun timeshiftSeekBy(deltaMs: Long) {
                val ts = timeshift
                val session = vlcSession
                if (ts == null || session == null) {
                    status = "Timeshift jest wyłączony — Ustawienia → Odtwarzanie i obraz → Timeshift."
                    return
                }
                val now = monotonicMs()
                val base = tsPendingTarget ?: timeshiftShown(ts, session)
                if (deltaMs > 0 && now - base <= LIVE_MARGIN_MS) {
                    status = "Już na żywo."
                    showPlaybackBar()
                    return
                }
                pauseForSeekPreview()
                tsPendingTarget = (base + deltaMs).coerceAtMost(now)
                tsPendingGeneration++
                showPlaybackBar()
            }

            LaunchedEffect(tsPendingGeneration, tsPendingTarget, timeshift) {
                if (tsPendingGeneration == 0) return@LaunchedEffect
                val target = tsPendingTarget ?: return@LaunchedEffect
                val ts = timeshift ?: return@LaunchedEffect
                val resolved = timeshiftTarget(target, monotonicMs(), ts.buffer.oldestWall, ts.buffer.seekMarginMs())
                val wall = when (resolved) {
                    TimeshiftTarget.Live -> monotonicMs()
                    is TimeshiftTarget.At -> resolved.wall
                }
                previewSeek(ts.secondaryUrlAt(wall), 0, "−${formatDuration((monotonicMs() - wall).coerceAtLeast(0))}", 700) {
                    if (timeshift === ts && tsPendingTarget == target) {
                        tsPendingTarget = null
                        val session = vlcSession
                        val preservePause = session != null && seekMainPlayer === session && seekMainWasPaused
                        val finalTarget = timeshiftTarget(target, monotonicMs(), ts.buffer.oldestWall, ts.buffer.seekMarginMs())
                        timeshiftPlay(finalTarget)
                        if (preservePause) session?.pause()
                        finishSeekPreview(restore = false)
                        status = when (finalTarget) {
                            TimeshiftTarget.Live -> "Na żywo."
                            is TimeshiftTarget.At -> if (finalTarget.clampedToOldest) "Początek bufora timeshiftu." else status
                        }
                    }
                }
            }

            LaunchedEffect(playbackBarGeneration) {
                if (playbackBarGeneration == 0) return@LaunchedEffect
                playbackBarVisible = true
                delay(config.tsBannerSec * 1000L)
                while (vlcSession?.isPaused == true || tsPendingTarget != null || recPendingTarget != null) delay(500)
                playbackBarVisible = false
            }

            LaunchedEffect(vlcSession, playingRecording, timeshift) {
                if (vlcSession == null || (playingRecording == null && timeshift == null)) return@LaunchedEffect
                var lastSave = monotonicMs()
                while (true) {
                    delay(500)
                    playbackTick++
                    val session = vlcSession ?: break
                    if (playingRecording != null && !session.isPaused && monotonicMs() - lastSave > 15_000) {
                        lastSave = monotonicMs()
                        saveRecordingPosition()
                    }
                    val ts = timeshift ?: continue
                    val failure = ts.buffer.failed
                    val channel = playingChannel
                    if (failure != null) {
                        tsRecoveryChannel = channel?.takeIf { config.tsMin > 0 }
                        closeTimeshift(preserveRecording = true)
                        status = "Timeshift wyłączony: $failure"
                        if (channel != null) runCatching { session.startLabel = "wznowienie"; session.play(DecoderClient(config).streamUrl(channel), config) }
                        break
                    }
                    if (ts.buffer.trimmed && tsPendingTarget == null &&
                        timeshiftShown(ts, session) < ts.buffer.oldestWall + 5_000
                    ) {
                        timeshiftPlay(TimeshiftTarget.At(ts.buffer.oldestWall + 10_000, clampedToOldest = true))
                        status = "Bufor timeshiftu pełny — odtwarzanie od najstarszego miejsca."
                    }
                }
            }

            LaunchedEffect(tsRecoveryChannel?.ref, playingChannel?.ref, playingRecording?.path, timeshift, config.tsMin, config.tsDir) {
                val channel = tsRecoveryChannel ?: return@LaunchedEffect
                while (tsRecoveryChannel?.ref == channel.ref) {
                    if (playingChannel?.ref != channel.ref || playingRecording != null || timeshift != null || config.tsMin <= 0) {
                        tsRecoveryChannel = null
                        break
                    }
                    delay(2_000)
                    val storage = TimeshiftBuffer.dirFor(config)
                    val writable = withContext(Dispatchers.IO) { TimeshiftBuffer.storageWritable(storage) }
                    if (writable && tsRecoveryChannel?.ref == channel.ref &&
                        playingChannel?.ref == channel.ref && timeshift == null && playingRecording == null
                    ) {
                        tsRecoveryChannel = null
                        logInfo("timeshift: nośnik znów dostępny — wznawiam bufor")
                        selectChannel(channel)
                        break
                    }
                }
            }

            SideEffect {
                finishedHandler.set {
                    val recording = playingRecording
                    when {
                        recording != null -> {
                            recPositions.remove(recording.path)
                            playingRecording = null
                            stopPlayback("Koniec nagrania: ${recording.title}")
                            openRecordingsList(local = recording.path.startsWith(LOCAL_PREFIX), select = recording.path)
                        }
                        timeshift != null -> timeshiftPlay(
                            if (timeshiftShifted()) TimeshiftTarget.At(timeshift!!.buffer.oldestWall + 10_000, true)
                            else TimeshiftTarget.Live,
                        )
                    }
                }
            }

            // ---------- Watchdog: zawieszony obraz i brak dekodera (jak w Androidzie) ----------
            var decoderDown by remember { mutableStateOf(false) }
            val restartBackoff = remember { RestartBackoff() }
            /** Ponowne otwarcie bieżącego odtwarzania; timeshift zachowuje bufor i miejsce. */
            fun reopenPlayback(reason: String) {
                logInfo("watchdog: $reason")
                val ts = timeshift
                val session = vlcSession
                val recording = playingRecording
                when {
                    recording != null -> {
                        saveRecordingPosition()
                        playRecording(recording)
                    }
                    ts != null && session != null && ts.buffer.failed == null -> {
                        val url = if (timeshiftShifted()) ts.urlAt(timeshiftShown(ts, session)) else ts.liveUrl()
                        session.startLabel = "wznowienie"
                        session.play(url, config)
                    }
                    else -> restartPlayback()
                }
            }
            LaunchedEffect(vlcSession, playingChannel?.ref, playingRecording?.path, config.watchdog, config.stallSec) {
                val session = vlcSession ?: return@LaunchedEffect
                if (!config.watchdog || (playingChannel == null && playingRecording == null)) return@LaunchedEffect
                val watch = StallWatch(config.stallSec * 1000L)
                watch.reset(monotonicMs())
                var wasDown = false
                while (true) {
                    delay(1000)
                    val now = monotonicMs()
                    if (decoderDown) {
                        wasDown = true
                        continue
                    }
                    if (scrambledRef == playingChannel?.let { serviceKey(it.ref) } && scrambledRef != null) {
                        watch.reset(now)
                        continue
                    }
                    if (wasDown) {
                        wasDown = false
                        watch.reset(now)
                    }
                    val time = session.time()
                    if (!watch.check(now, time, session.isPaused || tsPendingTarget != null || recPendingTarget != null)) {
                        if (time > 0 && !session.isPaused) restartBackoff.playing(now)
                        continue
                    }
                    restartBackoff.stalled()
                    val current = config
                    val reachable = withContext(Dispatchers.IO) { probeDecoder(current) }
                    if (!reachable) {
                        logInfo("dekoder: brak komunikacji — czekam na powrót (co 3 s)")
                        decoderDown = true
                        continue
                    }
                    val wait = restartBackoff.nextDelay()
                    delay(wait)
                    if (scrambledRef != null && scrambledRef == playingChannel?.let { serviceKey(it.ref) }) {
                        watch.reset(monotonicMs())
                        continue
                    }
                    reopenPlayback("obraz stoi — ponowne otwarcie strumienia (próba ${restartBackoff.streak})")
                    watch.reset(monotonicMs())
                }
            }
            LaunchedEffect(playingChannel?.ref, playingRecording?.path) {
                val ref = playingChannel?.ref
                scrambledRef = null
                if (ref == null || playingRecording != null) return@LaunchedEffect
                var source: TsStreamFixer? = null
                var tracker = ScrambleTracker()
                while (true) {
                    delay(4_000)
                    val current = timeshift?.fixer ?: streamTap?.activeFixer
                    if (current !== source) {
                        source = current
                        tracker = ScrambleTracker()
                        scrambledRef = null
                        current?.takeScramble()
                        continue
                    }
                    val (packets, scrambled) = current?.takeScramble() ?: continue
                    val wasScrambled = tracker.scrambled
                    val isScrambled = tracker.check(packets, scrambled)
                    scrambledRef = if (isScrambled) serviceKey(ref) else null
                    if (isScrambled != wasScrambled) {
                        status = if (isScrambled) "Dekoder nie rozkodowuje kanału ${playingChannel?.name}."
                        else "Dekoder ponownie rozkodowuje kanał ${playingChannel?.name}."
                        AppLog.i(status)
                    }
                }
            }
            LaunchedEffect(playingChannel?.ref, playingRecording?.path) {
                val ref = playingChannel?.ref
                playbackIssueRef = null
                if (ref == null || playingRecording != null) return@LaunchedEffect
                val tracker = PlaybackIssueTracker()
                tracker.reset(monotonicMs())
                while (true) {
                    delay(1_000)
                    val player = vlcSession
                    val stalled = tracker.check(monotonicMs(), player, player?.frames?.count?.get() ?: 0L,
                        decoderDown || player?.isPaused == true || tsPendingTarget != null)
                    playbackIssueRef = if (stalled || scrambledRef == serviceKey(ref)) serviceKey(ref) else null
                }
            }
            LaunchedEffect(decoderDown) {
                if (!decoderDown) return@LaunchedEffect
                runCatching { vlcSession?.stop() }
                var attempt = 0
                while (decoderDown) {
                    attempt++
                    status = "Brak komunikacji z dekoderem ${config.host} — ponawiam co 3 s (próba $attempt)."
                    delay(3000)
                    val current = config
                    if (withContext(Dispatchers.IO) { probeDecoder(current) }) {
                        decoderDown = false
                        logInfo("dekoder: komunikacja przywrócona — wznawiam")
                        status = "Dekoder znów odpowiada — wznawiam odtwarzanie."
                        val recording = playingRecording
                        val channel = playingChannel
                        when {
                            recording != null -> playRecording(recording)
                            channel != null -> selectChannel(channel)
                        }
                    }
                }
            }

            fun openSettings(vararg path: SettingsScreen) {
                fun show() {
                    showMenu = false
                    showChannelList = false
                    navigator.open(path.firstOrNull() ?: SettingsScreen.SECTIONS)
                    path.drop(1).forEach { navigator.push(it) }
                }
                if (config.pin.isEmpty() || System.currentTimeMillis() < pinUnlockedUntil) {
                    show()
                    return
                }
                showMenu = false
                navigator.openEditor(
                    SettingsEditor(
                        title = "Podaj PIN do ustawień",
                        initial = "",
                        secret = true,
                        digitsOnly = true,
                        maxLength = 6,
                    ) { value ->
                        if (value != config.pin) "Błędny PIN." else {
                            pinUnlockedUntil = if (config.pinMin <= 0) Long.MAX_VALUE
                            else System.currentTimeMillis() + config.pinMin * 60_000L
                            show()
                            null
                        }
                    },
                )
            }

            fun recall() {
                val previous = previousChannel
                if (previous == null) status = "Brak poprzedniego kanału." else selectChannel(previous)
            }

            fun unavailable(feature: String) {
                status = "$feature nie jest jeszcze dostępne w wersji Windows."
            }

            // Blokada przy braku dekodera (ustawienie): okno do powrotu komunikacji.
            LaunchedEffect(decoderDown, config.blockOnDisconnect) {
                if (!decoderDown) {
                    if (quickPick?.tag == "brak-dekodera") quickPick = null
                    return@LaunchedEffect
                }
                if (!config.blockOnDisconnect) return@LaunchedEffect
                while (decoderDown) {
                    if (quickPick == null && !navigator.isVisible) {
                        quickPick = QuickPick(
                            "Brak komunikacji z dekoderem",
                            listOf("Czekaj na dekoder", "Ustawienia dekodera"),
                            0,
                            tag = "brak-dekodera",
                            body = "Dekoder ${config.host} nie odpowiada. Aplikacja sprawdza go co 3 s i wznowi odtwarzanie, gdy wróci. " +
                                "Do tego czasu zmiany kanału są wstrzymane.",
                            timeoutSec = 0,
                        ) { if (it == 1) openSettings(SettingsScreen.DECODER) }
                    }
                    delay(1000)
                }
            }
            fun pickVideoScale() {
                val modes = VideoScaleMode.entries
                quickPick = QuickPick("Obraz — skalowanie", modes.map { it.label }, modes.indexOf(config.videoScaleMode)) {
                    saveConfig(config.copy(videoScaleMode = modes[it]), "Skalowanie obrazu: ${modes[it].label}.")
                    vlcSession?.setVideoScale(modes[it])
                }
            }
            fun pickWindowMode() {
                val modes = WindowMode.entries
                quickPick = QuickPick("Okno / pełny ekran", modes.map { it.label }, modes.indexOf(windowMode)) {
                    setWindowMode(modes[it])
                }
            }

            // ---------- Harmonogramy ----------

            val zapStore = remember { ZapTimerStore() }
            var zapPrompt by remember { mutableStateOf<ZapTimer?>(null) }

            fun openZapTimers() {
                scope.launch {
                    val days = config.zapHistoryDays
                    val (timers, history) = withContext(Dispatchers.IO) { zapStore.list() to zapStore.history(days) }
                    if (timers.isEmpty() && history.isEmpty()) {
                        status = "Brak zaplanowanych przełączeń — dodasz je z opisu audycji w EPG (Info lub EPG kanału)."
                        return@launch
                    }
                    val headers = buildMap {
                        if (timers.isNotEmpty()) put(0, "PRZYSZŁE WYDARZENIA")
                        if (history.isNotEmpty()) put(timers.size, "ZREALIZOWANE")
                    }
                    quickPick = QuickPick(
                        title = tr("Przełączenia wg harmonogramu"),
                        options = timers.map { "${it.channel} — ${it.title}" } + history.map { "${it.timer.channel} — ${it.timer.title}" },
                        selected = 0,
                        subtitles = timers.map { formatTimerRange(it.begin, it.end) } +
                            history.map { "${formatTimerRange(it.timer.begin, it.timer.end)}  •  ${ZapOutcome.label(it.outcome)}" },
                        headers = headers,
                    ) { index ->
                        val timer = timers.getOrNull(index)
                        val entry = history.getOrNull(index - timers.size)
                        val title = timer?.let { "${it.channel} — ${it.title}" } ?: entry?.let { "${it.timer.channel} — ${it.timer.title}" }
                            ?: return@QuickPick
                        quickPick = QuickPick(
                            title = title,
                            options = listOf(if (timer != null) "Usuń przełączenie" else "Usuń z historii", "Wróć do listy"),
                            selected = 1,
                            wideContent = true,
                            onBack = ::openZapTimers,
                        ) { choice ->
                            if (choice != 0) openZapTimers()
                            else scope.launch {
                                withContext(Dispatchers.IO) {
                                    if (timer != null) zapStore.remove(timer) else entry?.let(zapStore::removeHistory)
                                }
                                status = if (timer != null) "Usunięto przełączenie: ${timer.title}." else "Usunięto z historii."
                                openZapTimers()
                            }
                        }
                    }
                }
            }

            fun openDecoderTimers() {
                if (config.host.isBlank()) {
                    status = "Połącz się z dekoderem: Menu → Ustawienia → Dekoder Enigma2."
                    return
                }
                status = "Pobieranie harmonogramów z dekodera…"
                scope.launch {
                    val current = config
                    val result = withContext(Dispatchers.IO) { runCatching { DecoderClient(current).decoderTimers() } }
                    val timers = result.getOrElse {
                        status = "Nie udało się pobrać harmonogramów dekodera: ${it.message}"
                        return@launch
                    }
                    if (timers.isEmpty()) {
                        status = "Brak harmonogramów na dekoderze."
                        return@launch
                    }
                    val now = Instant.now().epochSecond
                    val upcoming = timers.filter { it.end > now }
                    val done = timers.filter { it.end <= now }.sortedByDescending { it.begin }
                    val all = upcoming + done
                    fun describe(timer: DecoderTimer) = formatTimerRange(timer.begin, timer.end) +
                        (if (timer.switchOnly) "  •  przełączenie" else "  •  nagranie") +
                        (if (timer.disabled) "  •  wyłączony" else "")
                    status = "Harmonogramy dekodera: ${upcoming.size} przyszłych, ${done.size} zrealizowanych."
                    quickPick = QuickPick(
                        title = tr("Harmonogramy dekodera"),
                        options = all.map { "${it.channel} — ${it.title}" },
                        selected = 0,
                        subtitles = all.map(::describe),
                        headers = buildMap {
                            if (upcoming.isNotEmpty()) put(0, "PRZYSZŁE")
                            if (done.isNotEmpty()) put(upcoming.size, "ZREALIZOWANE")
                        },
                    ) { index ->
                        val timer = all[index]
                        quickPick = QuickPick(
                            title = "${timer.channel} — ${timer.title}",
                            options = listOf("Usuń z dekodera", "Wróć do listy"),
                            selected = 1,
                            subtitles = listOf(describe(timer), timer.description.ifBlank { null }),
                            onBack = ::openDecoderTimers,
                        ) { choice ->
                            if (choice != 0) openDecoderTimers()
                            else quickPick = QuickPick(
                                title = "Usunąć z dekodera?",
                                options = listOf("Tak — usuń", "Nie"),
                                selected = 1,
                                subtitles = listOf("${timer.channel} — ${timer.title}", null),
                                onBack = ::openDecoderTimers,
                            ) { confirm ->
                                if (confirm != 0) openDecoderTimers()
                                else scope.launch {
                                    val (ok, message) = withContext(Dispatchers.IO) {
                                        runCatching { DecoderClient(current).timerDelete(timer) }
                                            .getOrElse { false to (it.message ?: "błąd połączenia") }
                                    }
                                    status = if (ok) "Usunięto z dekodera: ${timer.title}." else "Nie usunięto: $message"
                                    openDecoderTimers()
                                }
                            }
                        }
                    }
                }
            }

            fun fireZap(timer: ZapTimer) {
                if (quickPick?.tag == timer.key) quickPick = null
                zapPrompt = null
                scope.launch { withContext(Dispatchers.IO) { zapStore.complete(timer, ZapOutcome.SWITCHED) } }
                val channel = channels.firstOrNull { serviceKey(it.ref) == serviceKey(timer.ref) } ?: Channel(0, timer.channel, timer.ref)
                showChannelList = false
                selectChannel(channel)
                status = "Przełączono wg harmonogramu: ${timer.channel} — ${timer.title}"
            }

            fun recordZap(timer: ZapTimer) {
                if (quickPick?.tag == timer.key) quickPick = null
                zapPrompt = null
                val current = config
                scope.launch {
                    val (ok, message) = withContext(Dispatchers.IO) {
                        runCatching { DecoderClient(current).timerAddRecording(timer.ref, timer.title, timer.begin, timer.end, timer.eventId) }
                            .getOrElse { false to (it.message ?: "błąd połączenia") }
                    }
                    withContext(Dispatchers.IO) { zapStore.complete(timer, if (ok) ZapOutcome.RECORDED else ZapOutcome.RECORD_FAILED) }
                    status = if (ok) "Nagranie zaplanowane na dekoderze: ${timer.title}." else "Nie udało się zaplanować nagrania: $message"
                }
            }

            fun zapCountdown(timer: ZapTimer, now: Long): QuickPick {
                val left = (timer.begin - now).coerceAtLeast(0)
                return QuickPick(
                    title = "Przełączenie wg harmonogramu",
                    options = listOf("Przełącz (%d:%02d)".format(left / 60, left % 60), "Nagraj na dekoderze"),
                    selected = quickPick?.takeIf { it.tag == timer.key }?.selected ?: 0,
                    subtitles = listOf("${timer.channel} — ${timer.title}", formatTimerRange(timer.begin, timer.end)),
                    autoClose = false,
                    tag = timer.key,
                    onBack = {
                        zapPrompt = null
                        scope.launch { withContext(Dispatchers.IO) { zapStore.complete(timer, ZapOutcome.SKIPPED) } }
                        status = "Pominięto przełączenie: ${timer.title}."
                    },
                ) { if (it == 0) fireZap(timer) else recordZap(timer) }
            }

            LaunchedEffect(Unit) {
                while (true) {
                    delay(1_000)
                    val now = Instant.now().epochSecond
                    val timers = withContext(Dispatchers.IO) { zapStore.list() }
                    val prompt = zapPrompt
                    if (prompt != null) {
                        when {
                            timers.none { it.key == prompt.key } -> {
                                zapPrompt = null
                                if (quickPick?.tag == prompt.key) quickPick = null
                            }
                            now >= prompt.begin -> fireZap(prompt)
                            quickPick?.tag == prompt.key -> quickPick = zapCountdown(prompt, now)
                        }
                        continue
                    }
                    // Audycje, które zaczęły się dawno temu (aplikacja była wyłączona), trafiają do zrealizowanych.
                    val missed = timers.filter { now - it.begin > 120 }
                    if (missed.isNotEmpty()) {
                        withContext(Dispatchers.IO) { missed.forEach { zapStore.complete(it, ZapOutcome.SKIPPED) } }
                    }
                    val due = timers.firstOrNull { it.begin - now in -120L..30L } ?: continue
                    if (now >= due.begin) fireZap(due)
                    else {
                        zapPrompt = due
                        quickPick = zapCountdown(due, now)
                    }
                }
            }

            // ---------- Głośność i ścieżka dźwięku ----------

            fun setAppVolume(volume: Int, muted: Boolean) {
                val value = volume.coerceIn(0, DesktopConfig.MAX_VOLUME)
                saveConfig(config.copy(appVolume = value, appMuted = muted))
                vlcSession?.setAudioLevel(value, muted)
                volumeOsdGeneration++
            }

            fun changeVolume(direction: Int) = setAppVolume(config.appVolume + direction * config.volumeStep, false)

            fun toggleMute() = setAppVolume(config.appVolume, !config.appMuted)

            /**
             * Wybór ścieżki dźwięku. Z ustawień ([inSettings]) — jako wybór w oknie ustawień, więc „Wróć”
             * wraca do listy ustawień; z odtwarzacza — jako osobne okno.
             */
            fun showAudioPick(inSettings: Boolean = false, onBack: (() -> Unit)? = null) {
                val session = vlcSession
                if (session == null) {
                    status = "Nic nie jest odtwarzane."
                    onBack?.invoke()
                    return
                }
                val tracks = session.audioTracks()
                if (tracks.isEmpty()) {
                    status = "Strumień nie podał jeszcze ścieżek dźwięku — spróbuj za chwilę."
                    onBack?.invoke()
                    return
                }
                val channel = playingChannel.takeIf { playingRecording == null }
                val current = session.selectedAudioTrack()
                val title = if (channel != null) "Ścieżka dźwięku (zapamiętywana dla kanału)" else "Ścieżka dźwięku"
                val selected = tracks.indexOfFirst { it.id == current }.coerceAtLeast(0)
                val onSelect = select@{ index: Int ->
                    val track = tracks[index]
                    audioApplyJob?.cancel()
                    if (!session.selectAudioTrack(track.id)) {
                        status = "VLC nie przełączył ścieżki dźwięku."
                        return@select
                    }
                    if (channel != null) {
                        audioChoices.set(config.host, channel.ref, track)
                        scheduleAudioSync()
                    }
                    status = "Dźwięk: ${track.name}" + if (channel != null) " — zapamiętano dla ${channel.name}." else "."
                }
                if (inSettings) {
                    navigator.openChoice(
                        SettingsChoice(title, tracks.map { if (it.id == current) "${it.name}  (odtwarzana)" else it.name }, selected, onSelect = onSelect),
                    )
                    return
                }
                quickPick = QuickPick(
                    title = title,
                    options = tracks.map { it.name },
                    selected = selected,
                    subtitles = tracks.map { if (it.id == current) "odtwarzana" else null },
                    keepOpen = true,
                    onBack = onBack,
                ) { index ->
                    onSelect(index)
                    // okno zostaje (wyjście Wstecz) — znacznik „odtwarzana” przy wybranej ścieżce
                    quickPick = quickPick?.let { pick ->
                        pick.copy(selected = index, subtitles = tracks.indices.map { if (it == index) "odtwarzana" else null })
                    }
                }
            }

            fun showSubtitlePick(onBack: (() -> Unit)? = null) {
                val session = vlcSession
                val channel = playingChannel.takeIf { playingRecording == null }
                if (session == null || channel == null) {
                    status = "Nie odtwarzasz żadnego kanału."
                    onBack?.invoke()
                    return
                }
                val tracks = session.subtitleTracks()
                if (tracks.isEmpty()) {
                    status = "Brak dostępnych ścieżek napisów."
                    onBack?.invoke()
                    return
                }
                val choices = listOf(SubtitleTrack(-1, "Wyłączone")) + tracks
                val selected = choices.indexOfFirst { it.id == session.selectedSubtitleTrack() }.coerceAtLeast(0)
                quickPick = QuickPick(
                    title = "Napisy",
                    options = choices.map { it.name },
                    selected = selected,
                    subtitles = choices.indices.map { if (it == selected) "wybrane" else null },
                    keepOpen = true,
                    onBack = onBack,
                ) { index ->
                    val choice = choices[index]
                    subtitleApplyJob?.cancel()
                    if (vlcSession !== session || playingRecording != null ||
                        playingChannel?.let { serviceKey(it.ref) } != serviceKey(channel.ref)
                    ) {
                        status = "Kanał zmienił się — otwórz wybór napisów ponownie."
                    } else if (!session.selectSubtitleTrack(choice.id)) {
                        status = "VLC nie przełączył napisów."
                    } else {
                        subtitleChoices[serviceKey(channel.ref)] = choice.id
                        status = "Napisy: ${choice.name}."
                        quickPick = quickPick?.copy(
                            selected = index,
                            subtitles = choices.indices.map { if (it == index) "wybrane" else null },
                        )
                    }
                }
            }

            // ---------- Przesunięcie dźwięku ----------

            val audioDelaySteps = (-1000..1000 step 50).toList()
            fun audioDelayLabel(ms: Int): String = when {
                ms == 0 -> "0 ms (bez przesunięcia)"
                ms > 0 -> "+$ms ms (dźwięk później)"
                else -> "$ms ms (dźwięk wcześniej)"
            }
            fun applyAudioDelay(ms: Int) {
                val value = ms.coerceIn(-1000, 1000) / 50 * 50
                saveConfig(config.copy(audioDelayMs = value))
                vlcSession?.setAudioDelay(value)
                status = "Przesunięcie dźwięku: ${audioDelayLabel(value)}"
            }
            /** Przesunięcie dźwięku −1…+1 s co 50 ms (wspólne dla wszystkich kanałów); okno zostaje do Wstecz. */
            fun showAudioDelay(inSettings: Boolean = false) {
                val options = audioDelaySteps.map(::audioDelayLabel)
                val selected = audioDelaySteps.indexOf(config.audioDelayMs).coerceAtLeast(0)
                if (inSettings) {
                    navigator.openChoice(
                        SettingsChoice("Przesunięcie dźwięku", options, selected, body = "Dodatnie — dźwięk później niż obraz (gdy dźwięk wyprzedza obraz).") {
                            applyAudioDelay(audioDelaySteps[it])
                        },
                    )
                    return
                }
                fun pick(index: Int): QuickPick = QuickPick(
                    title = "Przesunięcie dźwięku",
                    options = options,
                    selected = index,
                    subtitles = audioDelaySteps.map { if (it == config.audioDelayMs) "ustawione" else null },
                    body = "◀ ▶ co 50 ms, OK — ustaw, Wstecz — zamknij",
                    keepOpen = true,
                    autoClose = false,
                    onHorizontal = { direction ->
                        quickPick?.let { current ->
                            val next = (current.selected + direction).coerceIn(0, audioDelaySteps.lastIndex)
                            applyAudioDelay(audioDelaySteps[next])
                            quickPick = current.copy(selected = next, subtitles = audioDelaySteps.map { if (it == audioDelaySteps[next]) "ustawione" else null })
                        }
                    },
                ) { index ->
                    applyAudioDelay(audioDelaySteps[index])
                    quickPick = quickPick?.copy(selected = index, subtitles = audioDelaySteps.map { if (it == audioDelaySteps[index]) "ustawione" else null })
                }
                quickPick = pick(selected)
            }

            // ---------- EPG ----------

            val epgScale = config.uiEpgFont / 100f

            fun epgChannelFor(ref: String, name: String): Channel =
                (playList + channels).firstOrNull { serviceKey(it.ref) == serviceKey(ref) } ?: Channel(0, name, ref)

            suspend fun loadEpg(channel: Channel): List<EpgEvent>? {
                val current = config
                return withContext(Dispatchers.IO) { runCatching { epgRepo.load(DecoderClient(current), channel.ref) } }
                    .getOrElse {
                        status = "Nie udało się pobrać EPG: ${it.message ?: "błąd połączenia"}"
                        null
                    }
            }

            fun recordEvent(event: EpgEvent, channel: Channel, back: (() -> Unit)?) {
                quickPick = QuickPick(
                    title = "Nagrać na dekoderze?",
                    options = listOf("Nagraj", "Anuluj"),
                    selected = 0,
                    body = "${channel.name} — ${event.title}\n${EpgTime.dayAndRange(event.begin, event.end)}",
                    onBack = back,
                    fontScale = epgScale,
                ) { choice ->
                    if (choice != 0) {
                        back?.invoke()
                        return@QuickPick
                    }
                    val current = config
                    scope.launch {
                        val (ok, message) = withContext(Dispatchers.IO) {
                            runCatching { DecoderClient(current).timerAddRecording(channel.ref, event.title, event.begin, event.end, event.id) }
                                .getOrElse { false to (it.message ?: "błąd połączenia") }
                        }
                        status = if (ok) "Nagranie zaplanowane na dekoderze: ${event.title}."
                        else "Nie udało się zaplanować nagrania: $message"
                    }
                }
            }

            fun scheduleZap(event: EpgEvent, channel: Channel, back: (() -> Unit)?) {
                val timer = ZapTimer(channel.ref, channel.name, event.title, event.begin, event.end, event.id)
                val time = EpgTime.clock(event.begin)
                scope.launch {
                    val collisions = withContext(Dispatchers.IO) {
                        zapStore.list().filter { it.begin == event.begin && it.key != timer.key }
                    }
                    if (collisions.isEmpty()) {
                        withContext(Dispatchers.IO) { zapStore.add(timer) }
                        status = "Przełączenie o $time: ${channel.name} — ${event.title}."
                        return@launch
                    }
                    val other = collisions.first()
                    quickPick = QuickPick(
                        title = "O $time jest już zaplanowane przełączenie",
                        options = listOf("Zamień na nowe", "Zostaw dotychczasowe", "Nagraj nowe na dekoderze"),
                        selected = 0,
                        body = "Zaplanowane: ${other.channel} — ${other.title}\nNowe: ${channel.name} — ${event.title}",
                        onBack = back,
                        fontScale = epgScale,
                    ) { choice ->
                        when (choice) {
                            0 -> scope.launch {
                                withContext(Dispatchers.IO) { zapStore.replaceAt(timer) }
                                status = "Przełączenie o $time zamienione: ${channel.name} — ${event.title}."
                            }
                            1 -> status = "Zostawiono przełączenie: ${other.channel} — ${other.title}."
                            else -> recordEvent(event, channel, back)
                        }
                    }
                }
            }

            // Okna EPG odwołują się do siebie nawzajem; implementacje są przypisywane niżej.
            var showChannelEpgRef: (Channel, Int?) -> Unit = { _, _ -> }
            var showMultiEpgRef: (Bouquet?, Long?, String?) -> Unit = { _, _, _ -> }
            var openEpgSearchRef: (String) -> Unit = {}
            fun showChannelEpg(channel: Channel, selectEventId: Int? = null) = showChannelEpgRef(channel, selectEventId)
            fun showMultiEpg(bouquet: Bouquet? = null, at: Long? = null, selectRef: String? = null) =
                showMultiEpgRef(bouquet, at, selectRef)
            fun openEpgSearch(initial: String = "") = openEpgSearchRef(initial)

            fun confirmEpgAction(title: String, body: String, label: String, back: () -> Unit, action: () -> Unit) {
                quickPick = epgConfirmation(title, body, label, config.confirmDialogSec, epgScale, back, action)
            }

            fun saveBlockedChannels(entries: List<HistoryEntry>): Boolean {
                val updated = config.copy(blockedChannels = ChannelHistory.encode(entries))
                return try {
                    updated.save()
                    config = updated
                    true
                } catch (e: Exception) {
                    status = "Nie udało się zapisać blokad kanałów: ${e.message ?: "błąd zapisu"}."
                    false
                }
            }

            fun unblockChannel(channel: Channel) {
                val key = serviceKey(channel.ref)
                if (!saveBlockedChannels(ChannelHistory.parse(config.blockedChannels).filterNot { serviceKey(it.ref) == key })) return
                if (blockedTrial == key) blockedTrial = null
                status = "Odblokowano kanał ${channel.name}."
            }

            fun blockCurrentChannel(channel: Channel) {
                val key = serviceKey(channel.ref)
                if (playingChannel?.let { serviceKey(it.ref) } != key || playbackIssueRef != key) {
                    status = "Nie można zablokować kanału: problem nie jest już aktywny."
                    return
                }
                val members = visibleMembers
                if (members == null) {
                    status = "Nie można sprawdzić widocznych kanałów. Nie zmieniono blokady."
                    return
                }
                val fallback = blockedFallback(previousChannel, ChannelHistory.parse(config.history), blockedKeys(), channel.ref, members)
                if (fallback == null) {
                    status = "Brak innego niezablokowanego kanału. Nie zmieniono blokady."
                    return
                }
                val bouquetRef = visibleMemberBouquets[serviceKey(fallback.ref)]
                val bouquet = visibleBouquets().firstOrNull { it.ref == bouquetRef }
                if (bouquet == null) {
                    status = "Nie można odnaleźć bukietu kanału zastępczego. Nie zmieniono blokady."
                    return
                }
                val entry = HistoryEntry(channel.ref, channel.name, playBouquetRef.orEmpty())
                val generation = playbackRequestGeneration
                scope.launch {
                    if (selectedBouquet?.ref != bouquet.ref && !loadBouquetChannels(bouquet)) return@launch
                    if (generation != playbackRequestGeneration || playingChannel?.let { serviceKey(it.ref) } != key ||
                        playbackIssueRef != key || bouquet.ref in config.hiddenBouquets
                    ) return@launch
                    val target = channels.firstOrNull { serviceKey(it.ref) == serviceKey(fallback.ref) }
                    if (target == null) {
                        status = "Kanał zastępczy nie jest już dostępny. Nie zmieniono blokady."
                        return@launch
                    }
                    startChannel(target) {
                        if (!saveBlockedChannels(
                            listOf(entry) + ChannelHistory.parse(config.blockedChannels).filterNot { serviceKey(it.ref) == key },
                        )) return@startChannel
                        dropOrphanBuffers()
                        status = "Zablokowano kanał ${channel.name}."
                    }
                }
            }

            fun showEvent(
                event: EpgEvent,
                channel: Channel,
                onBack: (() -> Unit)?,
                extraActions: List<Pair<String, () -> Unit>> = emptyList(),
                isStillRelevant: () -> Boolean = { true },
                includeChannelEpg: Boolean = false,
                onPlay: (() -> Unit)? = null,
                playbackActions: Boolean = false,
                selectedAction: String? = null,
            ) {
                scope.launch {
                    val now = Instant.now().epochSecond
                    val scheduled = withContext(Dispatchers.IO) { zapStore.list().firstOrNull { it.key == ZapTimer(channel.ref, "", "", event.begin, 0).key } }
                    if (!isStillRelevant()) return@launch
                    val isCurrent = playingChannel?.let { serviceKey(it.ref) == serviceKey(channel.ref) } == true
                    val reopen = {
                        showEvent(event, channel, onBack, extraActions, includeChannelEpg = includeChannelEpg,
                            onPlay = onPlay, playbackActions = playbackActions)
                    }
                    val actions = buildList<Pair<String, () -> Unit>> {
                        if (isBlocked(channel.ref)) add("Odblokuj kanał" to {
                            unblockChannel(channel)
                            onBack?.invoke()
                        })
                        else if (isCurrent && playbackIssueRef == serviceKey(channel.ref)) add("Zablokuj kanał" to {
                            confirmEpgAction("Zablokować kanał?", channel.name, "Zablokuj", reopen) {
                                blockCurrentChannel(channel)
                            }
                        })
                        if (!isCurrent) add(
                            "Przełącz na kanał" to {
                                confirmEpgAction("Przełączyć kanał?", channel.name, "Przełącz", reopen) {
                                    showChannelList = false
                                    if (onPlay != null) onPlay() else selectChannel(channel)
                                }
                            },
                        )
                        epgRepo.eitAlternative(channel.ref, event, now)?.let { alternative ->
                            add("EPG EIT" to {
                                val returnToEit = {
                                    showEvent(event, channel, onBack, extraActions, includeChannelEpg = includeChannelEpg,
                                        onPlay = onPlay, playbackActions = playbackActions, selectedAction = "EPG EIT")
                                }
                                quickPick = QuickPick(
                                    title = "${channel.name} — ${alternative.title}",
                                    options = listOf("Zamknij"),
                                    selected = 0,
                                    body = listOf(EpgTime.dayAndRange(alternative.begin, alternative.end), epgDescription(alternative))
                                        .filter { it.isNotBlank() }.joinToString("\n\n"),
                                    onBack = returnToEit,
                                    fontScale = epgScale,
                                    eventScroll = ScrollState(0),
                                ) { returnToEit() }
                            })
                        }
                        if (event.end > now) add("Nagraj na dekoderze" to { recordEvent(event, channel, reopen) })
                        if (event.begin > now) {
                            if (scheduled != null) {
                                add(
                                    "Usuń przełączenie o ${EpgTime.clock(event.begin)}" to {
                                        confirmEpgAction(
                                            "Usunąć przełączenie?",
                                            "${channel.name} — ${event.title}\n${EpgTime.dayAndRange(event.begin, event.end)}",
                                            "Usuń",
                                            reopen,
                                        ) {
                                            scope.launch {
                                                withContext(Dispatchers.IO) { zapStore.remove(scheduled) }
                                                status = "Usunięto przełączenie: ${event.title}."
                                            }
                                        }
                                    },
                                )
                            } else {
                                add("Przełącz o ${EpgTime.clock(event.begin)}" to {
                                    confirmEpgAction(
                                        "Zaplanować przełączenie?",
                                        "${channel.name} — ${event.title}\n${EpgTime.dayAndRange(event.begin, event.end)}",
                                        "Zaplanuj",
                                        reopen,
                                    ) { scheduleZap(event, channel, reopen) }
                                })
                            }
                        }
                        addAll(extraActions)
                        if (playbackActions && isCurrent && playingRecording == null) {
                            add("Audio" to { showAudioPick(onBack = reopen) })
                            add("Napisy" to { showSubtitlePick(onBack = reopen) })
                            add("PiP" to { openPipMenu(onBack = reopen) })
                        }
                        if (onBack == null || includeChannelEpg) add("EPG kanału" to { showChannelEpg(channel, event.id) })
                    }
                    val header = EpgTime.dayAndRange(event.begin, event.end) +
                        (EpgTime.progress(event, now)?.let { "  •  $it" } ?: "") +
                        (if (scheduled != null) "  •  zaplanowane przełączenie" else "")
                    quickPick = QuickPick(
                        title = "${channel.name} — ${event.title}",
                        options = actions.map { it.first },
                        selected = actions.indexOfFirst { it.first == selectedAction }.coerceAtLeast(0),
                        body = listOf(header, epgDescription(event)).filter { it.isNotBlank() }.joinToString("\n\n"),
                        onBack = onBack,
                        fontScale = epgScale,
                        wrapOptions = true,
                        eventScroll = ScrollState(0),
                    ) { actions[it].second() }
                }
            }

            fun showCurrentEvent() {
                val channel = playingChannel
                if (channel == null) {
                    status = "Nie odtwarzasz żadnego kanału."
                    return
                }
                scope.launch {
                    val events = loadEpg(channel)
                    val now = Instant.now().epochSecond
                    val event = events?.firstOrNull { it.begin <= now && it.end > now } ?: events?.firstOrNull { it.end > now }
                    if (event == null && playbackIssueRef == serviceKey(channel.ref)) {
                        quickPick = QuickPick("Brak obrazu: ${channel.name}", listOf("Zablokuj kanał", "Anuluj"), 1) {
                            if (it == 0) blockCurrentChannel(channel)
                        }
                    } else if (event == null && events != null) status = "Brak EPG dla kanału ${channel.name}."
                    else if (event != null) showEvent(event, channel, null, playbackActions = true)
                }
            }

            fun pickEpgChannel(then: (Channel) -> Unit) {
                val currentCatalog = catalog
                val bouquets = visibleBouquets()
                if (currentCatalog == null || bouquets.isEmpty()) {
                    status = "Najpierw połącz się z dekoderem."
                    return
                }
                quickPick = QuickPick(
                    title = "EPG — wybierz bukiet",
                    options = bouquets.map { it.name },
                    selected = bouquets.indexOfFirst { it.ref == selectedBouquet?.ref }.coerceAtLeast(0),
                ) { index ->
                    val bouquet = bouquets[index]
                    val current = config
                    scope.launch {
                        val raw = if (bouquet.ref == selectedBouquet?.ref && channels.isNotEmpty()) channels
                        else withContext(Dispatchers.IO) {
                            runCatching { DecoderClient(current).loadChannels(bouquet, currentCatalog.usesPlugin) }.getOrNull()
                        }
                        if (raw.isNullOrEmpty()) {
                            status = "Brak kanałów w bukiecie „${bouquet.name}”."
                            return@launch
                        }
                        val list = try {
                            numberedChannels(raw, bouquet, current, currentCatalog)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            status = "Nie udało się ustalić numeracji kanałów: ${e.message}"
                            return@launch
                        }
                        quickPick = QuickPick(
                            title = "EPG — ${bouquet.name}",
                            options = list.map { "${it.number}  ${it.name}" },
                            selected = list.indexOfFirst { it.ref == playingChannel?.ref }.coerceAtLeast(0),
                            fontScale = epgScale,
                        ) { then(list[it]) }
                    }
                }
            }

            fun runEpgSearch(query: String) {
                val current = config
                status = "Szukanie w EPG: „$query”…"
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching { DecoderClient(current).epgSearch(query) } }
                    val now = Instant.now().epochSecond
                    val list = result.getOrElse {
                        status = "Nie udało się przeszukać EPG: ${it.message ?: "błąd połączenia"}"
                        return@launch
                    }.filter { it.end > now }
                    if (list.isEmpty()) {
                        status = "Nic nie znaleziono w EPG: „$query”."
                        return@launch
                    }
                    status = "EPG: „$query” — wyników: ${list.size}."
                    quickPick = QuickPick(
                        title = "Szukaj w EPG: „$query” (${list.size})",
                        options = list.map { it.title },
                        selected = 0,
                        subtitles = list.map { "${it.sname.ifBlank { "?" }}  •  ${EpgTime.dayAndRange(it.begin, it.end)}" },
                        timeoutSec = config.epgChannelSec,
                        onMenu = { openEpgSearch(query) },
                        fontScale = epgScale,
                        tag = "epg-search",
                    ) { index ->
                        val event = list[index]
                        showEvent(event, epgChannelFor(event.sref, event.sname), onBack = { runEpgSearch(query) })
                    }
                }
            }

            fun openEpgSearchImpl(initial: String) {
                showMenu = false
                navigator.openEditor(
                    SettingsEditor("Szukaj w EPG", initial, "tytuł audycji, co najmniej 2 znaki") { value ->
                        val query = value.trim()
                        if (query.length < 2) "Wpisz co najmniej 2 znaki." else {
                            runEpgSearch(query)
                            null
                        }
                    },
                )
            }

            fun epgMenu(back: () -> Unit, onChannel: (Channel) -> Unit) {
                quickPick = QuickPick(
                    title = "EPG — opcje",
                    options = listOf("Wybierz inny kanał", "Multi EPG", "Szukaj w EPG"),
                    selected = 0,
                    onBack = back,
                ) { choice ->
                    when (choice) {
                        0 -> pickEpgChannel(onChannel)
                        1 -> showMultiEpg()
                        else -> openEpgSearchImpl("")
                    }
                }
            }

            fun showChannelEpgImpl(channel: Channel, selectEventId: Int?) {
                status = "EPG: ${channel.name}…"
                scope.launch {
                    val events = loadEpg(channel) ?: return@launch
                    val now = Instant.now().epochSecond
                    val list = events.filter { it.end > now }
                    if (list.isEmpty()) {
                        status = "Brak EPG dla kanału ${channel.name}."
                        return@launch
                    }
                    status = "EPG: ${channel.name} — audycji: ${list.size}."
                    val dayStarts = list.indices.filter { it == 0 || !EpgTime.sameDay(list[it - 1].begin, list[it].begin) }
                    val openEpgMenu = { epgMenu(back = { showChannelEpg(channel) }, onChannel = { showChannelEpg(it) }) }
                    quickPick = QuickPick(
                        title = "EPG: ${channel.name}",
                        options = list.map { it.title },
                        selected = list.indexOfFirst { it.id == selectEventId }.coerceAtLeast(0),
                        subtitles = list.map { event ->
                            listOfNotNull(
                                EpgTime.range(event.begin, event.end),
                                EpgTime.progress(event, now),
                            ).joinToString("  •  ")
                        },
                        details = list.map { epgPreview(it).takeIf(String::isNotBlank) },
                        headers = dayStarts.associateWith { EpgTime.day(list[it].begin).uppercase() },
                        timeoutSec = config.epgChannelSec,
                        tag = "epg-channel",
                        fontScale = epgScale,
                        onMenu = openEpgMenu,
                        onLongSelect = { openEpgMenu() },
                        onHorizontal = { direction ->
                            quickPick?.let { pick ->
                                val start = dayStarts.lastOrNull { it <= pick.selected } ?: 0
                                val target = if (direction > 0) dayStarts.firstOrNull { it > pick.selected }
                                else if (pick.selected > start) start else dayStarts.lastOrNull { it < start }
                                if (target != null) quickPick = pick.copy(selected = target)
                            }
                        },
                    ) { index -> showEvent(list[index], channel, onBack = { showChannelEpg(channel, list[index].id) }) }
                }
            }

            fun showMultiEpgImpl(bouquet: Bouquet?, at: Long?, selectRef: String?) {
                val visible = visibleBouquets()
                val target = bouquet ?: selectedBouquet?.takeIf { !isRecordingsBouquet(it.ref) }
                    ?: visible.firstOrNull { it.ref == config.lastBouquetRef } ?: visible.firstOrNull()
                val currentCatalog = catalog
                if (target == null || currentCatalog == null) {
                    status = "Najpierw połącz się z dekoderem."
                    return
                }
                val current = config
                scope.launch {
                    val raw = if (target.ref == selectedBouquet?.ref && channels.isNotEmpty()) channels
                    else withContext(Dispatchers.IO) {
                        runCatching { DecoderClient(current).loadChannels(target, currentCatalog.usesPlugin) }.getOrNull()
                    }.orEmpty()
                    if (raw.isEmpty()) {
                        status = "Brak kanałów w bukiecie „${target.name}”."
                        return@launch
                    }
                    val list = try {
                        numberedChannels(raw, target, current, currentCatalog)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        status = "Nie udało się ustalić numeracji kanałów: ${e.message}"
                        return@launch
                    }
                    if (list.any { epgRepo.cached(it.ref) == null }) status = "Multi EPG: wczytywanie ${list.size} kanałów…"
                    val client = DecoderClient(current)
                    val limit = Semaphore(4)
                    val epg = list.map { channel ->
                        async(Dispatchers.IO) {
                            limit.withPermit { serviceKey(channel.ref) to runCatching { epgRepo.load(client, channel.ref) }.getOrDefault(emptyList()) }
                        }
                    }.awaitAll().toMap()
                    val now = Instant.now().epochSecond
                    val time = (at ?: now).coerceAtLeast(now)
                    val rows = list.map { channel ->
                        val events = epg[serviceKey(channel.ref)].orEmpty()
                        val running = events.firstOrNull { it.begin <= time && it.end > time }
                        val next = events.firstOrNull { it.begin > time }
                        Triple(channel, running, next)
                    }
                    status = "Multi EPG: ${target.name}."
                    val wanted = selectRef ?: quickPick?.takeIf { it.tag == "multi-epg" }?.let { list.getOrNull(it.selected)?.ref } ?: playingChannel?.ref
                    val openMultiEpgMenu = {
                        quickPick = QuickPick(
                            title = "Multi EPG — opcje",
                            options = listOf("Wybierz bukiet", "Szukaj w EPG"),
                            selected = 0,
                            onBack = { showMultiEpg(target, time) },
                        ) { choice ->
                            if (choice == 0) {
                                quickPick = QuickPick(
                                    title = "Multi EPG — bukiet",
                                    options = visible.map { it.name },
                                    selected = visible.indexOfFirst { it.ref == target.ref }.coerceAtLeast(0),
                                    onBack = { showMultiEpg(target, time) },
                                ) { showMultiEpg(visible[it]) }
                            } else {
                                openEpgSearchImpl("")
                            }
                        }
                    }
                    quickPick = QuickPick(
                        title = "Multi EPG: ${target.name} — ${EpgTime.day(time)} ${EpgTime.clock(time)}",
                        options = rows.map { (channel, running, _) -> "${channel.number}  ${channel.name}:  ${running?.title ?: "—"}" },
                        selected = list.indexOfFirst { it.ref == wanted }.coerceAtLeast(0),
                        subtitles = rows.map { (_, running, _) -> running?.let { EpgTime.range(it.begin, it.end) } },
                        details = rows.map { (_, _, next) -> next?.let { "następnie ${EpgTime.clock(it.begin)} ${it.title}" } },
                        timeoutSec = config.epgMultiSec,
                        tag = "multi-epg",
                        fontScale = epgScale,
                        onMenu = openMultiEpgMenu,
                        onLongSelect = { openMultiEpgMenu() },
                        onHorizontal = { direction ->
                            val selected = quickPick?.selected ?: 0
                            // Krok co pół godziny, wyrównany do pełnych i połówek godzin; nie wcześniej niż teraz.
                            val shifted = if (direction > 0) (time / 1800 + 1) * 1800 else ((time - 1) / 1800) * 1800
                            showMultiEpg(target, shifted.coerceAtLeast(Instant.now().epochSecond), list.getOrNull(selected)?.ref)
                        },
                    ) { index ->
                        val (channel, running, _) = rows[index]
                        if (running != null) showEvent(running, channel, onBack = { showMultiEpg(target, time, channel.ref) })
                        else showChannelEpg(channel)
                    }
                }
            }

            showChannelEpgRef = ::showChannelEpgImpl
            showMultiEpgRef = ::showMultiEpgImpl
            openEpgSearchRef = ::openEpgSearchImpl

            /** Pytanie z wyborem: w ustawieniach jako okno wyboru, poza nimi jako okienko nad obrazem. */
            fun ask(title: String, body: String, options: List<String>, onSelect: (Int) -> Unit) {
                if (navigator.isVisible) navigator.openChoice(SettingsChoice(title, options, 0, body = body, onSelect = onSelect))
                else quickPick = QuickPick(title, options, 0, body = body, timeoutSec = 0, onSelect = onSelect)
            }

            // ---------- Aktualizacja aplikacji z GitHuba ----------
            var updateStatus by remember { mutableStateOf("") }
            var powerButtonSummary by remember { mutableStateOf("Power pilota wyłącza komputer? Ustaw tu „Nic nie rób”") }
            var updateBusy by remember { mutableStateOf(false) }
            fun installUpdate(release: Updater.Release) {
                if (updateBusy) return
                updateBusy = true
                scope.launch {
                    try {
                        // Do 3 prób co ~10 s — plik na GitHubie bywa niegotowy tuż po wydaniu.
                        var file: java.io.File? = null
                        for (attempt in 1..3) {
                            try {
                                file = withContext(Dispatchers.IO) {
                                    Updater.download(release) { percent ->
                                        EventQueue.invokeLater { updateStatus = "pobieranie ${release.version}: $percent%" }
                                    }
                                }
                                break
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                if (attempt == 3) throw e
                                logInfo("aktualizacja: próba $attempt nieudana (${e.message}) — ponawiam za 10 s")
                                updateStatus = "pobieranie nieudane (${e.message}) — ponawiam za 10 s (próba ${attempt + 1}/3)"
                                delay(10_000)
                            }
                        }
                        val installer = file ?: return@launch
                        logInfo("aktualizacja: pobrano ${installer.name} — uruchamiam instalator")
                        updateStatus = "uruchamiam instalator ${release.version}…"
                        // Trwające nagranie lokalne i bufor zamykane przed instalacją (nagranie zapisane).
                        if (activeRecordings.isNotEmpty()) logInfo("aktualizacja: kończę nagrania lokalne przed instalacją")
                        recordingStartMutex.withLock {
                            val backgrounds = backgroundBuffers.drain()
                            backgrounds.forEach(::closePipPlayer)
                            val toClose = listOfNotNull(timeshift) + backgrounds.map { it.session }
                            timeshift = null
                            withContext(Dispatchers.IO) { toClose.forEach { it.close() } }
                        }
                        withContext(Dispatchers.IO) { Updater.launchInstaller(installer) }
                        delay(1500)
                        exitApplication()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        updateStatus = "błąd: ${e.message}"
                        status = "Nie udało się pobrać aktualizacji: ${e.message}"
                    } finally {
                        updateBusy = false
                    }
                }
            }
            fun checkUpdate(manual: Boolean) {
                if (updateBusy) return
                if (!manual && (activeRecordings.isNotEmpty() || recordingStarts > 0)) {
                    logInfo("aktualizacja automatyczna: wstrzymana na czas nagrywania")
                    return
                }
                updateBusy = true
                updateStatus = "sprawdzanie…"
                val channel = config.updateChannel
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching { Updater.newer(appVersion(), channel) } }
                    updateBusy = false
                    if (!manual && (activeRecordings.isNotEmpty() || recordingStarts > 0)) {
                        logInfo("aktualizacja automatyczna: wstrzymana na czas nagrywania")
                        return@launch
                    }
                    saveConfig(config.copy(lastUpdateCheck = System.currentTimeMillis()))
                    result.onFailure {
                        updateStatus = "błąd sprawdzania: ${it.message}"
                        if (manual) status = "Nie udało się sprawdzić aktualizacji: ${it.message}"
                    }.onSuccess { release ->
                        if (release == null) {
                            updateStatus = "masz najnowszą wersję (${appVersion()})"
                            if (manual) status = "E2Stream ${appVersion()} — to najnowsza wersja."
                            return@onSuccess
                        }
                        val kind = if (release.test) "testowa" else "stabilna"
                        updateStatus = "dostępna ${release.version} ($kind)"
                        logInfo("aktualizacja: dostępna ${release.version} ($kind)")
                        ask(
                            "Nowa wersja E2Stream ${release.version}",
                            "Zainstalowana: ${appVersion()}. Dostępna: ${release.version} ($kind).\n\n" +
                                "Instalator zostanie pobrany i uruchomiony, a E2Stream się zamknie. Po instalacji uruchom aplikację ponownie.",
                            listOf("Zainstaluj teraz", "Później"),
                        ) { if (it == 0) installUpdate(release) }
                    }
                }
            }
            // ---------- VLC: wersja, źródło, aktualizacja ----------
            var vlcLatest by remember { mutableStateOf<String?>(null) }
            var vlcCheck by remember { mutableStateOf("") }
            fun checkVlc(manual: Boolean) {
                vlcCheck = "sprawdzanie…"
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching { VlcRuntime.latestVersion() } }
                    vlcLatest = result.getOrNull()
                    vlcCheck = when {
                        result.isFailure -> "błąd sprawdzania: ${result.exceptionOrNull()?.message}"
                        vlcLatest == null -> "serwer VideoLAN nie podał wersji"
                        else -> ""
                    }
                    if (manual && vlcCheck.isNotEmpty()) status = "VLC: $vlcCheck"
                    vlcLatest?.let { logInfo("VLC: najnowszy na videolan.org: $it") }
                }
            }
            fun vlcDescription(): String {
                val loaded = VlcRuntime.loaded
                val version = VlcRuntime.version ?: VlcRuntime.bundledVersion()?.takeIf { config.vlcInternal }
                val source = when {
                    loaded == null -> if (config.vlcInternal && VlcRuntime.bundledDir() != null) "wewnętrzny" else "zewnętrzny"
                    loaded.fallback -> "zewnętrzny (wewnętrzny niedostępny)"
                    else -> loaded.source.label
                }
                return listOfNotNull(version ?: "wersja po uruchomieniu kanału", source, loaded?.dir).joinToString(" — ")
            }
            fun vlcUpdateDescription(): String {
                if (vlcCheck.isNotEmpty()) return vlcCheck
                val latest = vlcLatest ?: return "kliknij, aby sprawdzić na videolan.org"
                val internal = VlcRuntime.loaded?.source == VlcRuntime.Source.INTERNAL
                val current = VlcRuntime.version ?: if (internal) VlcRuntime.bundledVersion() else null
                return when {
                    current == null -> "najnowszy VLC: $latest"
                    !VlcRuntime.isNewer(latest, current) -> "masz najnowszy VLC ($latest)"
                    internal -> "najnowszy VLC: $latest — wewnętrzny zaktualizuje się z nową wersją E2Stream"
                    else -> "dostępny VLC $latest — kliknij, aby otworzyć stronę VLC"
                }
            }

            LaunchedEffect(activeRecordings, recordingStarts) {
                delay(20_000)
                if (activeRecordings.isEmpty() && recordingStarts == 0 && config.autoUpdate && System.currentTimeMillis() - config.lastUpdateCheck > 20 * 3_600_000L) {
                    checkUpdate(manual = false)
                    checkVlc(manual = false)
                }
            }

            // ---------- Nagrania lokalne z bufora timeshiftu (kawałki przenoszone, nie kopiowane) ----------
            /** Wall (zegar bufora) odpowiadający czasowi [epochSec]. */
            fun wallOf(epochSec: Long): Long = monotonicMs() - (System.currentTimeMillis() - epochSec * 1000)
            fun epochOf(wall: Long): Long = System.currentTimeMillis() - (monotonicMs() - wall)

            // Dziennik audycji bufora: EPG co minutę i od razu po nowym EIT ze strumienia.
            LaunchedEffect(timeshift, playingChannel?.ref, eitVersion, epgRefresh) {
                val ts = timeshift ?: return@LaunchedEffect
                val channel = playingChannel ?: return@LaunchedEffect
                while (true) {
                    val current = withContext(Dispatchers.IO) { runCatching { epgRepo.nowNext(channel.ref).first }.getOrNull() }
                    current?.let { ts.programmes.add(it.title, epgDescription(it), it.begin, it.end) }
                    delay(60_000)
                }
            }

            LaunchedEffect(Unit) {
                while (true) {
                    val entries = backgroundBuffers.snapshot()
                    for ((key, background) in entries) {
                        val event = withContext(Dispatchers.IO) {
                            runCatching { epgRepo.nowNext(background.channel.ref).first }.getOrNull()
                        }
                        if (backgroundBuffers.snapshot().any { it.first == key && it.second === background }) {
                            event?.let { background.session.programmes.add(it.title, epgDescription(it), it.begin, it.end) }
                        }
                    }
                    delay(60_000)
                }
            }

            fun startLocalRecording(ts: TimeshiftSession, channel: Channel, kind: String, fromWall: Long, untilWall: Long, title: String?, note: String?) {
                if (ts.buffer.isRecording) {
                    status = "Nagrywanie już trwa."
                    return
                }
                val current = config.copy(tsDir = ts.buffer.dir.absoluteFile.parentFile.path)
                recordingStarts++
                scope.launch {
                    try {
                    recordingStartMutex.withLock {
                    if (updateBusy) {
                        status = "Nie można rozpocząć nagrania podczas aktualizacji."
                        return@withLock
                    }
                    if (ts.buffer.isRecording || (timeshift !== ts && backgroundBuffers.snapshot().none { it.second.session === ts })) {
                        status = "Nie można nagrać: bufor kanału nie jest już dostępny."
                        return@withLock
                    }
                    val reservations = activeRecordings.values.toList()
                    val root = LocalRecordings.root(current).canonicalFile
                    if (reservations.any { it.dir.parentFile.canonicalFile != root }) {
                        status = "Nie można nagrywać równocześnie do różnych katalogów bufora."
                        return@withLock
                    }
                    val reservedBytes = reservations.map { it.budgetBytes }
                    val available = try {
                        withContext(Dispatchers.IO) { LocalRecordings.allowedBytes(current) }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        status = "Nie można sprawdzić miejsca na nagrania: ${e.message}"
                        return@withLock
                    }
                    val limit = maxOf(1, current.bgCount)
                    val allowed = LocalRecordings.recordingBudget(available, reservedBytes, limit)
                    if (reservations.size >= limit) {
                        status = "Osiągnięto limit równoczesnych nagrań."
                        return@withLock
                    }
                    if (allowed <= 0) {
                        quickPick = QuickPick(
                            "Brak miejsca na nagrania",
                            listOf("OK"),
                            0,
                            body = "Nagrania zajmują już ${(LocalRecordings.MAX_SHARE * 100).toInt()}% pojemności dysku albo brakuje wolnego " +
                                "miejsca. Usuń stare nagrania (lista kanałów → Nagrania lokalne → Menu → Usuń).",
                        ) {}
                        return@withLock
                    }
                    val dir = LocalRecordings.newDir(current, channel.name, java.time.LocalDateTime.now())
                    val maxMs = current.recMaxH.coerceIn(1, 6) * 3_600_000L
                    val start = maxOf(fromWall, ts.buffer.oldestWall)
                    val until = minOf(untilWall, start + maxMs)
                    val startEvent = withContext(Dispatchers.IO) {
                        runCatching { epgRepo.nowNext(channel.ref).first }.getOrNull()
                    }
                    startEvent?.let { ts.programmes.add(it.title, epgDescription(it), it.begin, it.end) }
                    val info = JSONObject()
                        .put("channel", channel.name)
                        .put("ref", channel.ref)
                        .put("title", title.orEmpty())
                        .put(
                            "description",
                            startEvent?.let(::epgDescription).takeIf { title != null }.orEmpty(),
                        )
                        .put("kind", kind)
                        .put("begin", epochOf(start))
                        .put("recording", true)
                    try {
                        withContext(Dispatchers.IO) { LocalRecordings.writeInfo(dir, info) }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        status = "Nie można zapisać informacji o nagraniu: ${e.message}"
                        return@withLock
                    }
                    if (timeshift !== ts && backgroundBuffers.snapshot().none { it.second.session === ts }) {
                        withContext(Dispatchers.IO) { dir.deleteRecursively() }
                        status = "Nie można nagrać: bufor kanału nie jest już dostępny."
                        return@withLock
                    }
                    val ok = ts.buffer.startRecording(dir, start, until, allowed) { result ->
                        val done = JSONObject(info.toString())
                            .put("recording", false)
                            .put("begin", if (result.firstWall != Long.MAX_VALUE) epochOf(result.firstWall) else epochOf(start))
                            .put("durationMs", if (result.firstWall != Long.MAX_VALUE) result.endWall - result.firstWall else 0L)
                            .put("bytes", result.bytes)
                            .put("end", result.reason)
                            .put("recoveryPaths", org.json.JSONArray(result.failedPaths))
                            .put("segments", org.json.JSONArray().apply {
                                result.segments.forEach { segment ->
                                    put(JSONObject().put("name", segment.name).put("begin", epochOf(segment.startWall)).put("end", epochOf(segment.endWall)))
                                }
                            })
                            .put("events", org.json.JSONArray().apply {
                                ts.programmes.snapshot().forEach { event ->
                                    put(JSONObject().put("title", event.title).put("description", event.description)
                                        .put("begin", event.begin).put("end", event.end))
                                }
                            })
                        // Spis audycji (jak na Androidzie): „bufor do teraz” i „do zmiany kanału” — tytuł z godzinami i audycjami
                        if (kind != "audycja" && result.firstWall != Long.MAX_VALUE) {
                            val beginMs = epochOf(result.firstWall)
                            val endMs = epochOf(result.endWall)
                            val programmes = programmeIndex(ts.programmes.snapshot(), beginMs, endMs)
                            if (programmes.isNotEmpty()) {
                                done.put("title", indexedRecordingTitle(channel.name, beginMs, endMs, programmes))
                                    .put("description", indexedRecordingDescription(programmes))
                                    .put("programmes", programmesJson(programmes))
                            }
                        }
                        val infoError = runCatching { LocalRecordings.writeInfo(result.dir, done) }.exceptionOrNull()
                        EventQueue.invokeLater {
                            val key = serviceKey(channel.ref)
                            if (activeRecordings[key]?.dir == result.dir) activeRecordings = activeRecordings - key
                            dropOrphanBuffers()
                            if (result.files == 0 && result.failedPaths.isEmpty()) runCatching { result.dir.deleteRecursively() }
                            status = if (infoError != null) "✗ Nie zapisano informacji o nagraniu: ${infoError.message}"
                            else if (result.failedPaths.isNotEmpty()) "✗ Nie przeniesiono ${result.failedPaths.size} części nagrania; zachowano je w ${ts.buffer.dir.path}."
                            else if (result.files == 0) "✗ Nagranie puste — nic nie zapisano."
                            else "✓ Nagranie zapisane: ${title ?: channel.name}\n${result.bytes / 1_000_000} MB · ${result.reason}"
                        }
                    }
                    if (!ok) {
                        dir.deleteRecursively()
                        status = "✗ Nie udało się rozpocząć nagrania: bufor jest pusty, zamknięty lub przekracza dostępne miejsce."
                        return@withLock
                    }
                    activeRecordings = activeRecordings + (serviceKey(channel.ref) to ActiveRecording(dir, title ?: channel.name, channel, kind, ts, allowed))
                    logInfo("nagranie: start ($kind) ${channel.name} — ${dir.name}")
                    status = "● Nagrywanie: ${title ?: channel.name}" + (note?.let { " — $it" } ?: "")
                    if (kind == "bufor-do-teraz") scope.launch(Dispatchers.IO) { ts.buffer.stopRecording("bufor do teraz") }
                    }
                    } finally {
                        recordingStarts--
                        dropOrphanBuffers()
                    }
                }
            }

            fun stopLocalRecording(recording: ActiveRecording) {
                scope.launch(Dispatchers.IO) { recording.session.buffer.stopRecording("zatrzymane") }
            }

            /** Menu nagrywania z bufora: audycja / bufor do teraz / cały bufor do zmiany kanału (albo zatrzymanie). */
            fun pickRecording(target: BackgroundTimeshift? = null, backgroundEvent: NowEvent? = null) {
                val ts = target?.session ?: timeshift
                val channel = target?.channel ?: playingChannel
                if (ts == null || channel == null || playingRecording != null) {
                    status = "Nagrywanie działa przy włączonym timeshifcie — Ustawienia → Odtwarzanie i obraz → Timeshift."
                    return
                }
                if (ts.buffer.isRecording) {
                    val active = activeRecordings[serviceKey(channel.ref)]
                    quickPick = QuickPick(
                        "Nagrywanie",
                        listOf("Zatrzymaj nagrywanie", "Nagrywaj dalej"),
                        0,
                        body = "● ${active?.title ?: channel.name}",
                    ) { if (it == 0 && active != null) stopLocalRecording(active) }
                    return
                }
                val now = monotonicMs()
                val span = ts.buffer.spanMs()
                val event = if (target == null) backgroundEvent ?: bannerNowNext.first else backgroundEvent
                val options = mutableListOf<Pair<String, () -> Unit>>()
                if (event != null && event.end > System.currentTimeMillis() / 1000) {
                    val beginWall = wallOf(event.begin)
                    val inBuffer = beginWall >= ts.buffer.oldestWall
                    options += "Audycja „${event.title}” (${EpgTime.range(event.begin, event.end)})" to {
                        startLocalRecording(
                            ts, channel, "audycja", beginWall, wallOf(event.end), event.title,
                            if (inBuffer) null else "początek audycji niedostępny w buforze — nagranie od najstarszego miejsca",
                        )
                    }
                }
                options += "Bufor do teraz (${formatDuration(span)})" to {
                    startLocalRecording(ts, channel, "bufor-do-teraz", ts.buffer.oldestWall, now, event?.title, null)
                }
                options += (if (target == null) "Cały bufor do zmiany kanału" else "Cały bufor do zamknięcia") + " (najwyżej ${config.recMaxH} h)" to {
                    startLocalRecording(ts, channel, if (target == null) "do-zmiany-kanalu" else "do-zamkniecia-bufora", ts.buffer.oldestWall, Long.MAX_VALUE, event?.title, null)
                }
                quickPick = QuickPick(
                    "Nagraj z timeshiftu",
                    options.map { it.first },
                    0,
                    body = "Nagrania lokalne: lista kanałów → bukiet „Nagrania lokalne”.",
                ) { index -> options[index].second() }
            }

            fun extractRecordingProgramme(recording: Recording, current: DesktopConfig) {
                scope.launch {
                    val dir = LocalRecordings.dirOf(current, recording) ?: return@launch
                    val events = withContext(Dispatchers.IO) { RecordingExtract.available(dir) }
                    if (events.isEmpty()) {
                        status = "Brak danych fragmentów audycji dla tego nagrania."
                        return@launch
                    }
                    quickPick = QuickPick(
                        "Wydziel audycję",
                        events.map { "${EpgTime.range(it.begin, it.end)}  ${it.title}" },
                        0,
                        body = "Powstanie nowe nagranie z pełnych fragmentów; oryginał pozostanie bez zmian.",
                    ) { index ->
                        val event = events[index]
                        scope.launch {
                            status = "Wydzielanie: ${event.title}…"
                            val result = withContext(Dispatchers.IO) { runCatching { RecordingExtract.extract(dir, event) } }
                            status = result.fold({ "Wydzielono: ${event.title}" }, {
                                AppLog.i("wydzielanie nagrania: ${it.message}")
                                "Wydzielanie nieudane: ${it.message}"
                            })
                            loadLocalRecordings()
                        }
                    }
                }
            }

            /** Klawisz Menu na nagraniu lokalnym. */
            fun localRecordingActions(recording: Recording) {
                val current = config
                quickPick = QuickPick(
                    recording.title,
                    listOf("Odtwórz", "Eksportuj do jednego pliku .ts", "Wydziel audycję", "Usuń"),
                    0,
                    body = listOfNotNull(
                        recording.service.takeIf(String::isNotBlank),
                        recording.begin.takeIf { it > 0 }?.let { EpgTime.day(it) + " " + EpgTime.clock(it) },
                        recording.lengthSec.takeIf { it > 0 }?.let { formatDuration(it * 1000) },
                        recording.size.takeIf { it > 0 }?.let { "${it / 1_000_000} MB" },
                    ).joinToString("  •  "),
                ) { index ->
                    when (index) {
                        0 -> {
                            showChannelList = false
                            playRecording(recording)
                        }
                        1 -> scope.launch {
                            status = "Eksport: ${recording.title}…"
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    LocalRecordings.export(current, recording) { percent ->
                                        if (percent % 10 == 0) EventQueue.invokeLater { status = "Eksport: $percent%" }
                                    }
                                }
                            }
                            status = result.fold({ "Wyeksportowano: ${it.path}" }, { "Eksport nieudany: ${it.message}" })
                        }
                        2 -> extractRecordingProgramme(recording, current)
                        3 -> quickPick = QuickPick(
                            "Usunąć nagranie?",
                            listOf("Usuń", "Anuluj"),
                            1,
                            body = recording.title,
                        ) { confirm ->
                            if (confirm == 0) scope.launch {
                                val dir = LocalRecordings.dirOf(current, recording)
                                if (activeRecordings.values.any { it.dir == dir }) {
                                    status = "Nie można usunąć trwającego nagrania."
                                    return@launch
                                }
                                if (playingRecording?.path == recording.path) stopPlayback("Nagranie usunięte.")
                                val ok = withContext(Dispatchers.IO) { LocalRecordings.delete(current, recording) }
                                status = if (ok) "Usunięto: ${recording.title}" else "Nie udało się usunąć nagrania."
                                loadLocalRecordings()
                            }
                        }
                    }
                }
            }

            fun decoderRecordingActions(recording: Recording) {
                val current = config
                val destination = LocalRecordings.root(current)
                quickPick = QuickPick(
                    recording.title,
                    listOf("Odtwórz", "Pobierz na komputer"),
                    0,
                    body = "Pobrany plik: ${destination.path}",
                    wideContent = true,
                ) { index ->
                    if (index == 0) {
                        showChannelList = false
                        playRecording(recording)
                    } else scope.launch {
                        status = "Pobieranie: ${recording.title}…"
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                var last = -1L
                                DecoderClient(current).downloadRecording(recording, destination) { done, total ->
                                    val value = if (total > 0) done * 100 / total else done / 10_000_000
                                    if (value != last) {
                                        last = value
                                        val text = if (total > 0) "$value%" else "${done / 1_000_000} MB"
                                        EventQueue.invokeLater { status = "Pobieranie: $text" }
                                    }
                                }
                            }
                        }
                        status = result.fold({ "Pobrano: ${it.path}" }, {
                            AppLog.i("pobieranie nagrania: ${it.message}")
                            "Pobieranie nieudane: ${it.message}"
                        })
                    }
                }
            }

            // ---------- Historia, bukiety, nagrania, log — akcje klawiszy i menu ----------

            fun startBackgroundChannel(channel: Channel, record: Boolean, event: NowEvent?) {
                if (isBlocked(channel.ref)) {
                    status = "Kanał ${channel.name} jest zablokowany."
                    return
                }
                val key = serviceKey(channel.ref)
                if (config.tsMin <= 0 || config.bgCount <= 0) {
                    status = "Włącz timeshift i bufory poprzednich kanałów w ustawieniach."
                    return
                }
                if (backgroundBuffers.snapshot().any { it.first == key } ||
                    playingChannel?.let { serviceKey(it.ref) == key } == true) {
                    status = "Kanał już jest odtwarzany lub buforowany."
                    return
                }
                if (backgroundBuffers.snapshot().size >= backgroundLimit()) {
                    val victim = backgroundBuffers.oldestUnprotected()
                    if (victim == null) {
                        status = "Brak wolnego bufora: pozostałe są chronione lub w PiP."
                        return
                    }
                    backgroundBuffers.take(victim.first)?.let(::evictBackground)
                }
                val created = try {
                    val sid = serviceSid(channel.ref)
                    val fixer = TsStreamFixer(
                        sid = sid,
                        cachedPmt = { PmtStore.pmtOrBuilt(sid) },
                        onPmt = { section -> if (sid > 0) PmtStore.putPmt(sid, section) },
                        waitForPcr = true,
                    )
                    val minutes = if (config.bgBufMin < 0) config.tsMin else minOf(config.bgBufMin, config.tsMin)
                    BackgroundTimeshift(channel, TimeshiftSession(
                        TimeshiftBuffer(TimeshiftBuffer.dirFor(config), minutes, writeBatchBytes = config.tsWriteBatch),
                        DecoderClient(config).streamUrl(channel), TimeshiftSession.basicAuth(config), fixer = fixer,
                    ))
                } catch (e: Exception) {
                    status = "Nie można uruchomić bufora: ${e.message}"
                    AppLog.i(status)
                    return
                }
                backgroundBuffers.park(key, created, backgroundLimit()).forEach(::evictBackground)
                status = "Uruchamianie bufora: ${channel.name}."
                if (record) scope.launch {
                    val ready = withContext(Dispatchers.IO) {
                        created.session.buffer.await(0, 10_000) { created.session.buffer.failed != null }
                    }
                    if (backgroundBuffers.snapshot().none { it.second === created }) {
                        status = "Bufor kanału nie jest już dostępny."
                    } else if (!ready) {
                        status = "Bufor kanału nie otrzymał danych: ${created.session.buffer.failed ?: "limit czasu"}."
                    } else pickRecording(created, event)
                }
            }

            fun showListChannelEvent(
                channel: Channel,
                onBack: (() -> Unit)?,
                onPlay: (() -> Unit)? = null,
                historyBouquet: String? = null,
                isStillRelevant: () -> Boolean,
            ) {
                scope.launch {
                    val events = loadEpg(channel)
                    if (!isStillRelevant()) return@launch
                    val now = Instant.now().epochSecond
                    val current = events?.firstOrNull { it.begin <= now && it.end > now }
                    val event = events?.let { currentOrNextEpgEvent(it, now) }
                    val key = serviceKey(channel.ref)
                    val background = backgroundBuffers.snapshot().firstOrNull { it.first == key }?.second
                    val mainBuffer = timeshift?.takeIf {
                        playingRecording == null && playingChannel?.let { playing -> serviceKey(playing.ref) == key } == true
                    }
                    val buffer = background?.session ?: mainBuffer
                    val isCurrentChannel = playingRecording == null && playingChannel?.let { serviceKey(it.ref) == key } == true
                    val extraActions = (if (isBlocked(channel.ref)) listOf("Odblokuj kanał" to {
                        unblockChannel(channel)
                        onBack?.invoke()
                        Unit
                    }) else emptyList()) + (if (buffer == null) {
                        if (isCurrentChannel) emptyList() else listOf(
                            "Włącz bufor" to { startBackgroundChannel(channel, false, null) },
                            "Nagraj kanał" to {
                                startBackgroundChannel(channel, true, current?.let { NowEvent(it.title, it.begin, it.end) })
                            },
                        )
                    } else {
                        val active = activeRecordings[key]?.takeIf { it.session === buffer }
                        val action: () -> Unit = {
                            val stillAvailable = if (background != null) {
                                backgroundBuffers.snapshot().any { it.first == key && it.second === background }
                            } else timeshift === buffer && playingChannel?.let { serviceKey(it.ref) == key } == true
                            if (!stillAvailable) {
                                status = "Bufor kanału nie jest już dostępny."
                            } else if (active != null && activeRecordings[key] === active) {
                                stopLocalRecording(active)
                            } else {
                                pickRecording(background, current?.let { NowEvent(it.title, it.begin, it.end) })
                            }
                        }
                        listOf((if (active != null) "Zatrzymaj nagrywanie" else "Nagraj z bufora") to action) +
                            if (background != null && background.pip == null) listOf("Wyłącz bufor" to {
                                quickPick = QuickPick(
                                    "Wyłączyć bufor?",
                                    listOf("Wyłącz", "Anuluj"),
                                    1,
                                    body = if (buffer.buffer.isRecording) "Trwające nagranie zostanie zakończone i zapisane." else channel.name,
                                ) { choice ->
                                    if (choice == 0 && backgroundBuffers.snapshot().any { it.first == key && it.second === background }) {
                                        backgroundBuffers.take(key)?.let(::closeBackground)
                                    }
                                }
                            }) else emptyList()
                    }) + listOfNotNull(
                        channelPipAction(
                            config.pipEnabled,
                            playingRecording == null && playingChannel?.let { serviceKey(it.ref) == key } == true,
                            pipWindows.any { serviceKey(it.channel.ref) == key },
                        )?.let { action ->
                            (if (action == ChannelPipAction.ADD) "PiP Dodaj" else "PiP Zamknij") to {
                                val pip = pipWindows.firstOrNull { serviceKey(it.channel.ref) == key }
                                if (action == ChannelPipAction.CLOSE) {
                                    if (pip == null) status = "Kanał nie jest już w PiP." else closePip(pip)
                                } else {
                                    if (pip != null) status = "Kanał jest już w PiP."
                                    else addPipChannel(channel, bouquetRef = historyBouquet)
                                }
                                onBack?.invoke()
                                Unit
                            }
                        },
                    )
                    if (event != null) {
                        showEvent(event, channel, onBack, extraActions.filterNot { it.first == "Odblokuj kanał" }, isStillRelevant, includeChannelEpg = true, onPlay = onPlay)
                    } else if (extraActions.isNotEmpty()) {
                        quickPick = QuickPick(
                            title = channel.name,
                            options = extraActions.map { it.first },
                            selected = 0,
                            body = if (events == null) status else "Brak EPG dla kanału ${channel.name}.",
                            onBack = onBack,
                        ) { extraActions[it].second() }
                    } else if (events != null) {
                        status = "Brak EPG dla kanału ${channel.name}."
                    }
                }
            }

            lateinit var openHistorySection: (String) -> Unit
            /** Historia i nagrania korzystają z jednego listowego okna; zmiana sekcji podmienia tylko jego dane. */
            fun openHistory(selectedRef: String? = null) {
                historySection = HistorySections.HISTORY
                quickPick = null
                showChannelList = true
                bouquetLoadGeneration++
                busy = false
                val generation = ++historyLoadGeneration
                historyNumbers = emptyMap()
                historyEvents = emptyMap()
                fun historyEntries(): List<HistoryEntry> {
                    val members = visibleMembers
                    val keep = pipChannelNumbers().keys + listOfNotNull(playingChannel?.let { serviceKey(it.ref) })
                    val saved = ChannelHistory.parse(config.history).take(config.historyLimit).filter {
                        members == null || serviceKey(it.ref) in members || serviceKey(it.ref) in keep
                    }
                    return if (config.historyOrder == "current") {
                        ChannelHistory.orderedAroundCurrent(saved, playingChannel?.ref, pipChannelNumbers())
                    } else ChannelHistory.ordered(saved, bufferedChannelKeys(), pipChannelNumbers().keys)
                }
                var entries = historyEntries()
                val bouquetNames = catalog?.bouquets.orEmpty().associate { it.ref to it.name }
                fun rows(entries: List<HistoryEntry>): List<Channel> = entries.map { entry ->
                    Channel(historyNumbers[entry.bouquet to serviceKey(entry.ref)] ?: 0, entry.name, entry.ref)
                }
                fun refreshRows(next: List<HistoryEntry>, selectedKey: String? = null) {
                    historyEntriesByKey = next.associateBy { serviceKey(it.ref) }
                    historySubtitles = next.associate { entry ->
                        serviceKey(entry.ref) to listOfNotNull(
                            "oglądany".takeIf { serviceKey(entry.ref) == playingChannel?.let { serviceKey(it.ref) } },
                            bouquetNames[entry.bouquet],
                        ).joinToString(" · ")
                    }
                    val mapped = rows(next)
                    historyChannels = mapped
                    if (next.isNotEmpty()) {
                        channelListSelected = selectedKey?.let { key -> mapped.indexOfFirst { serviceKey(it.ref) == key } }
                            ?.takeIf { it >= 0 }
                            ?: ChannelHistory.selectedIndex(next, selectedRef, playingChannel?.ref)
                    } else channelListSelected = 0
                }
                refreshRows(entries, selectedRef?.let(::serviceKey))
                fun playHistory(entry: HistoryEntry) {
                    if (isBlocked(entry.ref)) {
                        status = "Kanał ${entry.name} jest zablokowany."
                        return
                    }
                    val currentCatalog = catalog ?: run {
                        status = "Najpierw połącz się z dekoderem."
                        return
                    }
                    val currentConfig = config
                    val generation = ++playbackRequestGeneration
                    val candidates = visibleBouquets().sortedBy { it.ref != entry.bouquet }
                    scope.launch {
                        try {
                            val key = serviceKey(entry.ref)
                            for (bouquet in candidates) {
                                val list = if (bouquet.ref == selectedBouquet?.ref) channels else withContext(Dispatchers.IO) {
                                    DecoderClient(currentConfig).loadChannels(bouquet, currentCatalog.usesPlugin)
                                }
                                if (generation != playbackRequestGeneration || catalog !== currentCatalog ||
                                    config.hiddenBouquets != currentConfig.hiddenBouquets) return@launch
                                val channel = list.firstOrNull { serviceKey(it.ref) == key } ?: continue
                                if (selectedBouquet?.ref != bouquet.ref && !loadBouquetChannels(bouquet)) return@launch
                                if (generation != playbackRequestGeneration) return@launch
                                showChannelList = false
                                historySection = null
                                onHistoryPlay = null
                                selectChannel(channels.firstOrNull { serviceKey(it.ref) == key } ?: channel)
                                return@launch
                            }
                            status = "Kanału ${entry.name} nie ma w widocznych bukietach."
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (generation == playbackRequestGeneration) {
                                status = "Nie udało się odnaleźć kanału ${entry.name}: ${e.message ?: "błąd połączenia"}."
                            }
                        }
                    }
                }
                onHistoryPlay = { row -> historyEntriesByKey[serviceKey(row.ref)]?.let(::playHistory) }
                scope.launch {
                    try {
                        val loadedEntries = entries.toList()
                        val programmeEvents = withContext(Dispatchers.IO) {
                            val now = Instant.now().epochSecond
                            loadedEntries.mapNotNull { entry ->
                                epgRepo.nowNext(entry.ref, now).first?.let {
                                    serviceKey(entry.ref) to NowEvent(it.title, it.begin, it.end)
                                }
                            }.toMap()
                        }
                        if (historyLoadGeneration == generation && historySection == HistorySections.HISTORY) {
                            historyEvents = programmeEvents
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logInfo("Historia: nie udało się odczytać EPG: ${e.message}")
                    }
                }
                scope.launch {
                    val currentCatalog = catalog ?: return@launch
                    val currentConfig = config
                    try {
                        val step = numberingStep(currentConfig, currentCatalog)
                        val ordered = BouquetOrder.arrange(currentCatalog.bouquets, currentConfig.bouquetOrder)
                        val wanted = entries.map { it.bouquet }.distinct().mapNotNull { ref -> ordered.firstOrNull { it.ref == ref } }
                        val fetched = withContext(Dispatchers.IO) {
                            kotlinx.coroutines.coroutineScope {
                                val limit = Semaphore(4)
                                wanted.map { bouquet ->
                                    async {
                                        limit.withPermit {
                                            val list = DecoderClient(currentConfig).loadChannels(bouquet, currentCatalog.usesPlugin)
                                            bouquet.ref to ChannelNumbering.apply(list, ordered.indexOf(bouquet), step)
                                        }
                                    }
                                }.awaitAll()
                            }
                        }
                        if (historyLoadGeneration != generation || catalog !== currentCatalog ||
                            historySection != HistorySections.HISTORY ||
                            config.hiddenBouquets != currentConfig.hiddenBouquets ||
                            config.channelNumbering != currentConfig.channelNumbering || config.bouquetOrder != currentConfig.bouquetOrder
                        ) return@launch
                        val selectedKey = historyChannels.getOrNull(channelListSelected)?.let { serviceKey(it.ref) }
                        historyNumbers = fetched.flatMap { (bouquet, list) ->
                            list.map { (bouquet to serviceKey(it.ref)) to it.number }
                        }.toMap()
                        refreshRows(entries, selectedKey)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logInfo("Historia: nie udało się odczytać numerów kanałów: ${e.message}")
                    }
                }
                scope.launch {
                    while (historyLoadGeneration == generation && historySection == HistorySections.HISTORY) {
                        delay(500)
                        val selectedKey = historyChannels.getOrNull(channelListSelected)?.let { serviceKey(it.ref) }
                        val liveEntries = historyEntries()
                        if (liveEntries != entries || historyChannels != rows(liveEntries)) {
                            entries = liveEntries
                            refreshRows(liveEntries, selectedKey)
                        } else {
                            historySubtitles = liveEntries.associate { entry ->
                                serviceKey(entry.ref) to listOfNotNull(
                                    "oglądany".takeIf { serviceKey(entry.ref) == playingChannel?.let { serviceKey(it.ref) } },
                                    bouquetNames[entry.bouquet],
                                ).joinToString(" · ")
                            }
                        }
                    }
                }
            }

            openHistorySection = { ref ->
                when (ref) {
                    REC_BOUQUET -> {
                        quickPick = null
                        historyLoadGeneration++
                        showChannelList = true
                        openRecordingsList(fromHistory = true)
                    }
                    LOCAL_REC_BOUQUET -> {
                        quickPick = null
                        historyLoadGeneration++
                        showChannelList = true
                        openRecordingsList(local = true, fromHistory = true)
                    }
                    else -> openHistory()
                }
            }

            /** Następny / poprzedni bukiet: lista kanałów otwarta na sąsiednim bukiecie. */
            fun stepBouquet(step: Int) {
                val bouquets = visibleBouquets()
                if (bouquets.isEmpty()) return
                val index = bouquets.indexOfFirst { it.ref == selectedBouquet?.ref }
                val next = bouquets[((if (index < 0) 0 else index) + step).mod(bouquets.size)]
                scope.launch {
                    if (loadBouquetChannels(next)) {
                        channelListSelected = 0
                        showChannelList = true
                        status = "Bukiet: ${next.name}"
                    }
                }
            }

            /** „Zatrzymaj nagrywanie…”: lista trwających nagrań, OK zatrzymuje od razu (okno zostaje z resztą). */
            fun openStopRecording() {
                val recordings = activeRecordings.values.toList()
                if (recordings.isEmpty()) {
                    status = "Nic się nie nagrywa."
                    return
                }
                quickPick = QuickPick(
                    title = "Zatrzymaj nagrywanie",
                    options = recordings.map { "${it.channel.name} · ${it.title}" },
                    selected = 0,
                    subtitles = recordings.map { "OK — zatrzymaj i zapisz" },
                ) { index -> stopLocalRecording(recordings[index]) }
            }

            /** REC: nagraj z timeshiftu, w trakcie nagrania — zakończ. */
            fun recordKey() {
                val active = playingChannel?.let { activeRecordings[serviceKey(it.ref)] }
                when {
                    active != null -> stopLocalRecording(active)
                    timeshift != null && playingRecording == null -> pickRecording()
                    else -> status = "Nagrywanie lokalne wymaga timeshiftu — Ustawienia → Odtwarzanie i obraz → Timeshift."
                }
            }

            fun sendLogNow() {
                if (config.host.isBlank()) {
                    status = "Najpierw ustaw dekoder."
                    return
                }
                status = "Wysyłanie logu na dekoder…"
                scope.launch { uploadLog(manual = true) }
            }

            fun runNavAction(action: NavAction) {
                when (action) {
                    NavAction.NONE -> Unit
                    NavAction.CHANNEL_BANNER ->
                        if (playingChannel != null) bannerGeneration++ else status = "Nie odtwarzasz żadnego kanału."
                    NavAction.CHANNEL_LIST -> openChannelList()
                    NavAction.HISTORY -> openHistory()
                    NavAction.EPG_EVENT -> showCurrentEvent()
                    NavAction.EPG_CHANNEL -> playingChannel?.let { showChannelEpg(it) } ?: pickEpgChannel { showChannelEpg(it) }
                    NavAction.MULTI_EPG -> showMultiEpg()
                    NavAction.EPG_SEARCH -> openEpgSearch()
                    NavAction.AUDIO -> showAudioPick()
                    NavAction.MENU -> openMenu()
                    NavAction.SETTINGS -> openSettings()
                    NavAction.RECALL -> recall()
                    NavAction.CH_UP -> zap(true)
                    NavAction.CH_DOWN -> zap(false)
                    NavAction.PLAY_PAUSE -> togglePlaybackPause()
                    NavAction.TIMESHIFT -> when {
                        timeshift != null || playingRecording != null -> showPlaybackBar()
                        else -> status = "Timeshift jest wyłączony — Ustawienia → Odtwarzanie i obraz → Timeshift."
                    }
                }
            }

            fun runMenuItem(item: DesktopMenuItem) {
                when (item) {
                    DesktopMenuItem.CHANNEL_LIST -> openChannelList()
                    DesktopMenuItem.PIP -> openPipMenu()
                    DesktopMenuItem.RECORDINGS -> openRecordingsList()
                    DesktopMenuItem.ZAP_TIMERS -> openZapTimers()
                    DesktopMenuItem.DECODER_TIMERS -> openDecoderTimers()
                    DesktopMenuItem.SETTINGS -> openSettings()
                    DesktopMenuItem.REMOTE_TEST -> openSettings(SettingsScreen.REMOTE, SettingsScreen.REMOTE_TEST)
                    DesktopMenuItem.IMAGE -> pickVideoScale()
                    DesktopMenuItem.WINDOW -> pickWindowMode()
                    DesktopMenuItem.MULTI_EPG -> showMultiEpg()
                    DesktopMenuItem.EPG_CHANNEL -> runNavAction(NavAction.EPG_CHANNEL)
                    DesktopMenuItem.EPG_SEARCH -> openEpgSearch()
                    DesktopMenuItem.AUDIO -> showAudioPick()
                    DesktopMenuItem.RECORD -> pickRecording()
                    DesktopMenuItem.STOP_RECORDING -> openStopRecording()
                    DesktopMenuItem.AUDIO_DELAY -> showAudioDelay()
                    DesktopMenuItem.HISTORY -> openHistory()
                    DesktopMenuItem.BLOCKED_CHANNELS -> {
                        val entries = ChannelHistory.parse(config.blockedChannels)
                        if (entries.isEmpty()) {
                            status = "Lista zablokowanych kanałów jest pusta."
                        } else {
                            val tag = "blocked-${java.util.UUID.randomUUID()}"
                            quickPick = QuickPick(
                                title = "Zablokowane kanały",
                                options = entries.map { it.name },
                                selected = 0,
                                tag = tag,
                                body = "OK — spróbuj odtworzyć • Przytrzymaj OK — EPG i odblokowanie",
                                onLongSelect = { index ->
                                    val entry = entries[index]
                                    showListChannelEvent(Channel(0, entry.name, entry.ref), onBack = { runMenuItem(DesktopMenuItem.BLOCKED_CHANNELS) },
                                        isStillRelevant = { quickPick?.tag == tag })
                                },
                            ) { index ->
                                val entry = entries[index]
                                startChannel(Channel(0, entry.name, entry.ref), tryBlocked = true)
                            }
                        }
                    }
                    DesktopMenuItem.LOCAL_RECORDINGS -> openRecordingsList(local = true)
                    DesktopMenuItem.STATS -> saveConfig(config.copy(showStats = !config.showStats))
                    DesktopMenuItem.SEND_LOG -> sendLogNow()
                    DesktopMenuItem.ACTIVATE_KEYS -> openSettings(SettingsScreen.REMOTE)
                    DesktopMenuItem.EXIT -> {
                        powerDialogOpen.set(true)
                        showExitConfirmation = true
                    }
                }
            }

            // ---------- Pozycje ustawień ----------

            fun choose(title: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
                navigator.openChoice(SettingsChoice(title, options, selected.coerceAtLeast(0), onSelect = onSelect))
            }

            fun editText(
                title: String,
                value: String,
                hint: String = "",
                secret: Boolean = false,
                apply: (String) -> DesktopConfig,
            ) {
                navigator.openEditor(SettingsEditor(title, value, hint, secret) { input ->
                    saveConfig(apply(input), "Zapisano: $title.")
                    null
                })
            }

            fun editNumber(title: String, value: Int, range: IntRange, apply: (Int) -> DesktopConfig) {
                navigator.openEditor(
                    SettingsEditor(title, value.toString(), "${range.first}–${range.last}", digitsOnly = true, maxLength = 6) { input ->
                        val number = input.toIntOrNull()
                        if (number == null || number !in range) "Podaj liczbę z zakresu ${range.first}–${range.last}."
                        else {
                            saveConfig(apply(number), "Zapisano: $title = $number.")
                            null
                        }
                    },
                )
            }

            fun percentItem(label: String, value: Int, apply: (Int) -> DesktopConfig): SettingItem {
                val options = (50..140 step 10).toList()
                return SettingItem.Action(label, "$value%") {
                    choose(label, options.map { "$it%" }, options.indexOf(value)) { saveConfig(apply(options[it]), "$label: ${options[it]}%.") }
                }
            }

            fun openBrowser(url: String) {
                status = runCatching { java.awt.Desktop.getDesktop().browse(URI(url)) }
                    .fold({ "Otwarto w przeglądarce: $url" }, { "Nie udało się otworzyć przeglądarki: ${it.message}" })
            }

            fun checkPlugin() {
                scope.launch {
                    pluginStatus = "sprawdzanie…"
                    val current = config
                    pluginStatus = try {
                        "jest — ${withContext(Dispatchers.IO) { DecoderClient(current).pluginVersion() }}"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        "brak odpowiedzi (${e.message ?: "błąd"}) — używany będzie OpenWebif"
                    }
                    status = "Wtyczka EPG Scan: $pluginStatus"
                }
            }

            fun discover() {
                scope.launch {
                    busy = true
                    status = "Szukam dekoderów w sieci lokalnej (mDNS i adresy sieci)…"
                    val current = config
                    val found = try {
                        withContext(Dispatchers.IO) { ReceiverDiscovery.scan(current.httpPort, current.pluginPort, current.discoverySubnet) }
                    } finally {
                        busy = false
                    }
                    if (found.isEmpty()) {
                        status = "Nie znaleziono dekoderów na porcie ${current.httpPort}."
                    } else {
                        status = "Znalezione dekodery: ${found.size}."
                        choose("Znalezione dekodery", found.map { "${it.ip}   ${it.label}" }, found.indexOfFirst { it.ip == config.host }) {
                            val receiver = found[it]
                            saveConfig(
                                config.copy(
                                    host = receiver.ip,
                                    pluginPort = receiver.pluginPort ?: config.pluginPort,
                                    httpPort = receiver.httpPort ?: config.httpPort,
                                    streamPort = receiver.streamPort ?: config.streamPort,
                                ),
                                "Wybrano dekoder ${receiver.ip}${if (receiver.viaMdns) " (mDNS)" else ""}.",
                            )
                        }
                    }
                }
            }

            /** EIT ze strumienia: włączenie tylko wtedy, gdy Enigma2 wysyła EIT (ustawienie odczytane przez EPG Scan). */
            fun enableStreamEit() {
                status = "Sprawdzam ustawienie EIT w Enigma2…"
                val current = config
                scope.launch {
                    val state: Boolean? = withContext(Dispatchers.IO) {
                        runCatching { DecoderClient(current).pluginInfo() }.getOrNull()
                            ?.takeIf { it.has("stream_eit") && !it.isNull("stream_eit") }?.optBoolean("stream_eit")
                    }
                    fun on() = saveConfig(
                        config.copy(eitStream = true),
                        "EIT ze strumienia włączone — działa od następnego przełączenia kanału.",
                    )
                    when (state) {
                        true -> on()
                        false -> navigator.openChoice(
                            SettingsChoice(
                                "EIT w strumieniu wyłączone",
                                listOf("OK"),
                                0,
                                body = "Enigma2 nie wysyła EIT w strumieniu, więc tej opcji nie można włączyć. Na dekoderze: " +
                                    "Menu → Ustawienia → System → Dostosuj (poziom ustawień: ekspert) → „Include EIT in http streams” = tak. " +
                                    "Potem włącz tę opcję tutaj.",
                            ) {},
                        )
                        null -> navigator.openChoice(
                            SettingsChoice(
                                "Nie można sprawdzić",
                                listOf("Włącz", "Anuluj"),
                                1,
                                body = "Nie da się odczytać ustawienia EIT w Enigma2 (potrzebna wtyczka EPG Scan 2.19.1 lub nowsza). " +
                                    "Jeśli Enigma2 nie wysyła EIT w strumieniu, opcja niczego nie zmieni. Włączyć?",
                            ) { if (it == 0) on() },
                        )
                    }
                }
            }

            fun remoteKeyItem(key: VirtualRemoteKey): SettingItem {
                val assigned = universalBindings[key].orEmpty().sorted()
                val summary = assigned.joinToString(", ") { UniversalRemoteMap.label(it) }.ifEmpty { "— brak —" }
                return SettingItem.Action(
                    key.label,
                    if (key == VirtualRemoteKey.POWER) "pilot HID / IR działa globalnie • $summary" else summary,
                ) {
                    val options = listOf("Dodaj klawisz (naciśnij go na pilocie)") +
                        assigned.map { "Usuń: ${UniversalRemoteMap.label(it)}" }
                    choose(key.label, options, 0) { index ->
                        if (index == 0) {
                            captureButton = key
                            status = "Naciśnij klawisz dla: ${key.label}."
                        } else {
                            universalBindings = UniversalRemoteMap.remove(universalBindings, key, assigned[index - 1])
                            saveConfig(
                                config.copy(universalRemoteBindings = UniversalRemoteMap.encode(universalBindings)),
                                "Usunięto klawisz z: ${key.label}.",
                            )
                        }
                    }
                }
            }

            fun navigationItems(withBanner: Boolean): List<SettingItem> {
                val defaults = if (withBanner) NavigationKeyMap.bannerDefaults else NavigationKeyMap.noBannerDefaults
                val stored = if (withBanner) config.navBanner else config.navNoBanner
                val map = NavigationKeyMap.resolve(defaults, stored)
                fun store(updated: Map<VirtualRemoteKey, NavAction>) {
                    val encoded = NavigationKeyMap.encode(updated)
                    saveConfig(if (withBanner) config.copy(navBanner = encoded) else config.copy(navNoBanner = encoded))
                }
                return listOf<SettingItem>(
                    SettingItem.Header(if (withBanner) "Gdy pasek kanału jest widoczny" else "Gdy pasek kanału jest ukryty"),
                ) + NavigationKeyMap.keys.map { key ->
                    val action = map[key] ?: NavAction.NONE
                    SettingItem.Action(key.label, action.label) {
                        val actions = NavAction.entries
                        choose("${key.label} — ${if (withBanner) "z paskiem" else "bez paska"}", actions.map { it.label }, actions.indexOf(action)) {
                            store(map + (key to actions[it]))
                            status = "${key.label} → ${actions[it].label}."
                        }
                    }
                } + listOf(
                    SettingItem.Header("Pozostałe"),
                    SettingItem.Action("Przywróć domyślne") {
                        store(defaults)
                        status = "Przywrócono domyślne mapowanie OK i strzałek."
                    },
                )
            }

            val pipPositions = listOf("góra", "dół", "prawa strona", "lewa strona", "lewy górny róg w dół", "prawy górny róg w dół", "lewy dolny róg w górę", "prawy dolny róg w górę")
            fun settingsItems(screen: SettingsScreen?): List<SettingItem> = when (screen) {
                null -> emptyList()
                SettingsScreen.SECTIONS -> SettingsScreen.sections.map { section ->
                    SettingItem.Action(tr(section.title), tr(section.description)) {
                        navigator.push(section, settingsItems(section))
                    }
                }
                SettingsScreen.DECODER -> listOf(
                    SettingItem.Header("Dekoder"),
                    SettingItem.Action("Adres IP dekodera", config.host.ifBlank { "nie ustawiono" }) {
                        editText("Adres IP dekodera", config.host, "np. 192.168.1.20") { config.copy(host = it.trim()) }
                    },
                    SettingItem.Action("Szukaj dekoderów w sieci", if (busy) "trwa…" else "sieć lokalna, port OpenWebif") {
                        if (!busy) discover()
                    },
                    SettingItem.Action("Port OpenWebif", config.httpPort.toString()) {
                        editNumber("Port OpenWebif", config.httpPort, 1..65535) { config.copy(httpPort = it) }
                    },
                    SettingItem.Action("Port streamingu", config.streamPort.toString()) {
                        editNumber("Port streamingu", config.streamPort, 1..65535) { config.copy(streamPort = it) }
                    },
                    SettingItem.Action("Użytkownik OpenWebif", config.username.ifBlank { "puste = bez logowania" }) {
                        editText("Użytkownik OpenWebif", config.username, "puste = bez logowania") { config.copy(username = it.trim()) }
                    },
                    SettingItem.Action("Hasło OpenWebif", if (config.password.isEmpty()) "brak" else "••••••") {
                        editText("Hasło OpenWebif", config.password, secret = true) { config.copy(password = it) }
                    },
                    SettingItem.Action("Dodatkowa podsieć IPv4", config.discoverySubnet.ifBlank { "brak — np. 192.168.2.0/24 (wyszukiwanie dekoderów)" }) {
                        navigator.openEditor(
                            SettingsEditor("Dodatkowa podsieć IPv4", config.discoverySubnet, "np. 192.168.2.0/24 (od /24 do /30), puste = brak") { input ->
                                val subnet = input.trim()
                                if (subnet.isNotEmpty() && ReceiverDiscovery.subnetHosts(subnet) == null) "Zapis a.b.c.d/24 … /30, np. 192.168.2.0/24."
                                else {
                                    saveConfig(config.copy(discoverySubnet = subnet), "Dodatkowa podsieć: ${subnet.ifBlank { "brak" }}.")
                                    null
                                }
                            },
                        )
                    },
                    SettingItem.Toggle(
                        "Blokuj zmiany przy braku komunikacji z dekoderem",
                        config.blockOnDisconnect,
                        "okno z ponawianiem połączenia zamiast samego komunikatu",
                    ) { saveConfig(config.copy(blockOnDisconnect = it)) },
                    SettingItem.Header("Wtyczka EPG Scan na dekoderze"),
                    SettingItem.Action("Stan wtyczki", pluginStatus) { checkPlugin() },
                    SettingItem.Action("Port wtyczki", config.pluginPort.toString()) {
                        editNumber("Port wtyczki", config.pluginPort, 1024..65535) { config.copy(pluginPort = it) }
                    },
                    SettingItem.Action("Token wtyczki", if (config.pluginToken.isEmpty()) "puste = bez (sieć lokalna)" else "••••••") {
                        editText("Token wtyczki", config.pluginToken, "puste = bez (sieć lokalna)", secret = true) {
                            config.copy(pluginToken = it.trim())
                        }
                    },
                    SettingItem.Header("FTP (potrzebne tylko, gdy na dekoderze nie ma wtyczki EPG Scan)"),
                    SettingItem.Action("FTP — użytkownik", config.ftpUser) {
                        editText("FTP — użytkownik", config.ftpUser, "domyślnie root") { config.copy(ftpUser = it.trim().ifEmpty { "root" }) }
                    },
                    SettingItem.Action("FTP — hasło", if (config.ftpPass.isEmpty()) "brak" else "••••••") {
                        editText("FTP — hasło", config.ftpPass, secret = true) { config.copy(ftpPass = it) }
                    },
                    SettingItem.Action("FTP — katalog na dekoderze", config.ftpDir) {
                        editText("FTP — katalog na dekoderze", config.ftpDir, DesktopConfig.DEFAULT_FTP_DIR) {
                            config.copy(ftpDir = it.trim().ifEmpty { DesktopConfig.DEFAULT_FTP_DIR })
                        }
                    },
                    SettingItem.Header("Synchronizacja z dekoderem"),
                    SettingItem.Toggle(
                        "Synchronizuj ustawienia i dane kanałów",
                        config.channelSync,
                        "przez wtyczkę EPG Scan: ścieżki dźwięku kanałów i kopia ustawień tego komputera (jak w Androidzie)",
                    ) { enabled ->
                        saveConfig(config.copy(channelSync = enabled))
                        if (enabled) syncAudio(manual = true)
                    },
                    SettingItem.Action(
                        "Nazwa tego komputera (znacznik ${syncDeviceId()})",
                        config.deviceName.ifBlank { System.getenv("COMPUTERNAME") ?: syncDeviceId() },
                    ) {
                        editText("Nazwa tego komputera", config.deviceName, "np. Salon – PC; puste = nazwa komputera") {
                            config.copy(deviceName = it.trim())
                        }
                    },
                    SettingItem.Action(
                        "Synchronizuj teraz",
                        when {
                            audioSyncBusy -> "trwa…"
                            !config.channelSync -> "wyłączone"
                            catalog?.usesPlugin != true -> "wymaga wtyczki EPG Scan"
                            else -> audioSyncStatus.ifBlank { "jeszcze nie synchronizowano" }
                        },
                    ) { syncAudio(manual = true) },
                    SettingItem.Action("Przywróć lub przenieś ustawienia", "kopie tego komputera, Androida i innych komputerów na dekoderze") {
                        importFromProfile()
                    },
                    SettingItem.Header("Bukiety i kanały"),
                    SettingItem.Action(
                        "Połącz i pobierz bukiety",
                        when {
                            busy -> "trwa…"
                            catalog == null -> "nie połączono"
                            else -> "bukiety: ${catalog?.bouquets?.size} (${if (catalog?.usesPlugin == true) "EPG Scan" else "OpenWebif"})"
                        },
                    ) { if (!busy) connect(autoStart = false) },
                )
                SettingsScreen.PLAYBACK -> listOf(
                    SettingItem.Header("VLC"),
                    SettingItem.Toggle(
                        "Zostaw obraz poprzedniego kanału",
                        config.keepLastFrame,
                        "przy przełączaniu ostatnia klatka zostaje do pojawienia się nowego obrazu (bez czarnego ekranu)",
                    ) { saveConfig(config.copy(keepLastFrame = it)) },
                    SettingItem.Action(
                        "Wyświetlanie obrazu",
                        if (config.vlcRender == "cpu") "procesor — klatki RGB z VLC (jak do 0.5.1)"
                        else "karta graficzna — kolory i skalowanie w shaderze (4K płynniej)" +
                            if (!YuvShader.available) " — niedostępne, używany procesor" else "",
                    ) {
                        choose(
                            "Wyświetlanie obrazu",
                            listOf("Karta graficzna (zalecane)", "Procesor (klatki RGB)"),
                            if (config.vlcRender == "cpu") 1 else 0,
                        ) { choice ->
                            saveConfig(config.copy(vlcRender = if (choice == 1) "cpu" else "gpu"), "Wyświetlanie obrazu: działa od następnego kanału.")
                        }
                    },
                    SettingItem.Action(
                        "Lżejsze dekodowanie",
                        when (config.lightDecode) {
                            "always" -> "zawsze — bez filtra wygładzającego"
                            "off" -> "wyłączone — pełna jakość dekodowania"
                            else -> "kanały 4K — bez filtra wygładzającego (mniej obciąża procesor)"
                        },
                    ) {
                        val values = listOf("uhd", "always", "off")
                        choose(
                            "Lżejsze dekodowanie",
                            listOf("Tylko kanały 4K (zalecane)", "Zawsze", "Wyłączone"),
                            values.indexOf(config.lightDecode).coerceAtLeast(0),
                        ) { choice ->
                            saveConfig(config.copy(lightDecode = values[choice]), "Lżejsze dekodowanie: działa od następnego kanału.")
                        }
                    },
                    SettingItem.Action(
                        "Rozdzielczość klatek",
                        (if (config.vlcFullRes) "pełna (4K przy dużym obciążeniu może klatkować)"
                        else "do rozmiaru ekranu — 4K zmniejszane przez VLC") + if (config.vlcRender != "cpu") " (tylko przy wyświetlaniu przez procesor)" else "",
                    ) {
                        choose(
                            "Rozdzielczość klatek",
                            listOf("Do rozmiaru ekranu (zalecane)", "Pełna rozdzielczość źródła"),
                            if (config.vlcFullRes) 1 else 0,
                        ) { choice ->
                            saveConfig(config.copy(vlcFullRes = choice == 1), "Rozdzielczość klatek: działa od następnego kanału.")
                        }
                    },
                    SettingItem.Action(
                        "Biblioteki VLC",
                        (if (config.vlcInternal) "VLC wewnętrzny (z instalatora)" else "VLC zewnętrzny (zainstalowany w systemie)") +
                            (if (VlcRuntime.bundledDir() == null) " — wewnętrzny niedostępny w tej kopii" else "") +
                            (VlcRuntime.loaded?.let { if ((it.source == VlcRuntime.Source.INTERNAL) != config.vlcInternal) " — zmiana po ponownym uruchomieniu" else "" } ?: ""),
                    ) {
                        choose(
                            "Biblioteki VLC",
                            listOf("VLC wewnętrzny (z instalatora)", "VLC zewnętrzny (zainstalowany w systemie)"),
                            if (config.vlcInternal) 0 else 1,
                        ) { choice ->
                            val internal = choice == 0
                            if (internal == config.vlcInternal) return@choose
                            saveConfig(config.copy(vlcInternal = internal))
                            if (VlcRuntime.loaded == null) {
                                status = "VLC ${if (internal) "wewnętrzny" else "zewnętrzny"} — użyty przy pierwszym kanale."
                                return@choose
                            }
                            ask(
                                "Biblioteki VLC",
                                "VLC ${if (internal) "wewnętrzny" else "zewnętrzny"} zacznie działać po ponownym uruchomieniu aplikacji." +
                                    if (!internal) "\n\nWymaga zainstalowanego VLC 3.x 64-bit (videolan.org)." else "",
                                listOf("Uruchom ponownie teraz", "Później"),
                            ) {
                                if (it != 0) return@ask
                                if (relaunchApplication()) exitApplication()
                                else status = "Nie udało się uruchomić ponownie — zamknij i otwórz aplikację."
                            }
                        }
                    },
                    SettingItem.Action("Usuwanie przeplotu", DesktopConfig.deinterlaceModes[config.vlcDeint]) {
                        val keys = DesktopConfig.deinterlaceModes.keys.toList()
                        choose("Usuwanie przeplotu", DesktopConfig.deinterlaceModes.values.toList(), keys.indexOf(config.vlcDeint)) {
                            saveConfig(config.copy(vlcDeint = keys[it]), "Usuwanie przeplotu: ${DesktopConfig.deinterlaceModes[keys[it]]}.")
                            restartPlayback()
                        }
                    },
                    SettingItem.Toggle(
                        "Nie usuwaj przeplotu dla obrazu progresywnego",
                        config.skipProgressiveDeinterlace,
                        "VLC automatycznie rozpoznaje przeplot; wybrana metoda działa tylko, gdy jest potrzebna.",
                    ) {
                        saveConfig(config.copy(skipProgressiveDeinterlace = it))
                        restartPlayback()
                    },
                    SettingItem.Action("Akceleracja sprzętowa", DesktopConfig.hardwareModes[config.vlcHwMode]) {
                        val keys = DesktopConfig.hardwareModes.keys.toList()
                        choose("Akceleracja sprzętowa", DesktopConfig.hardwareModes.values.toList(), keys.indexOf(config.vlcHwMode)) {
                            saveConfig(config.copy(vlcHwMode = keys[it]), "Akceleracja sprzętowa: ${DesktopConfig.hardwareModes[keys[it]]}.")
                            restartPlayback()
                        }
                    },
                    SettingItem.Action("Bufor sieciowy (ms)", "${config.bufferMs} ms — mniej = szybszy obraz, więcej = odporność na zacięcia") {
                        editNumber("Bufor sieciowy (ms)", config.bufferMs, 250..10_000) { config.copy(bufferMs = it) }
                    },
                    SettingItem.Action("Skalowanie obrazu", config.videoScaleMode.label) {
                        val modes = VideoScaleMode.entries
                        choose("Skalowanie obrazu", modes.map { it.label }, modes.indexOf(config.videoScaleMode)) {
                            saveConfig(config.copy(videoScaleMode = modes[it]), "Skalowanie obrazu: ${modes[it].label}.")
                            vlcSession?.setVideoScale(modes[it])
                        }
                    },
                    SettingItem.Action("Okno programu", windowMode.label) {
                        val modes = WindowMode.entries
                        choose("Okno programu", modes.map { it.label }, modes.indexOf(windowMode)) {
                            setWindowMode(modes[it])
                            status = "Okno programu: ${modes[it].label}."
                        }
                    },
                    SettingItem.Header("Watchdog"),
                    SettingItem.Toggle(
                        "Watchdog",
                        config.watchdog,
                        "gdy obraz stoi — ponowne otwarcie strumienia; gdy dekoder nie odpowiada — czekanie i wznowienie tego samego kanału",
                    ) { saveConfig(config.copy(watchdog = it)) },
                    SettingItem.Action("Próg zawieszenia", "${config.stallSec} s (+2 s zapasu; po starcie kanału 15 s)") {
                        editNumber("Próg zawieszenia obrazu (s)", config.stallSec, 1..30) { config.copy(stallSec = it) }
                    },
                    SettingItem.Header("Timeshift"),
                    SettingItem.Action(
                        "Timeshift (bufor na dysku)",
                        if (config.tsMin <= 0) "wyłączony" else "${config.tsMin} min — działa od następnego przełączenia kanału",
                    ) {
                        val dir = TimeshiftBuffer.dirFor(config)
                        val fit = TimeshiftBuffer.fitMinutes(dir)
                        val choices = TimeshiftBuffer.CHOICES
                        choose(
                            "Timeshift — zmieści się ok. $fit min",
                            choices.map { if (it == 0) "wyłączony" else if (it > fit) "$it min (za mało miejsca)" else "$it min" },
                            choices.indexOf(config.tsMin),
                        ) {
                            val minutes = choices[it]
                            if (minutes > fit) {
                                status = "Za mało miejsca na dysku na $minutes min timeshiftu (zmieści się ok. $fit min)."
                            } else {
                                saveConfig(config.copy(tsMin = minutes), if (minutes == 0) "Timeshift wyłączony." else "Timeshift: $minutes min.")
                                if (minutes == 0) closeTimeshift()
                                timeshift?.buffer?.maxMin = minutes
                                backgroundBuffers.snapshot().forEach { (_, old) ->
                                    old.session.buffer.maxMin = if (config.bgBufMin < 0) minutes else minOf(config.bgBufMin, minutes)
                                }
                            }
                        }
                    },
                    SettingItem.Action("Katalog bufora", TimeshiftBuffer.dirFor(config).path) {
                        editText("Katalog bufora timeshiftu", config.tsDir, "pusty = ${TimeshiftBuffer.defaultDir().path}") {
                            config.copy(tsDir = it.trim())
                        }
                    },
                    SettingItem.Action("Grupowanie zapisu timeshiftu", if (config.tsWriteBatch == 0) "wyłączone" else "${config.tsWriteBatch / 1024} KiB — od następnego bufora") {
                        val choices = TimeshiftBuffer.WRITE_BATCH_OPTIONS
                        choose("Grupowanie zapisu timeshiftu", choices.map { if (it == 0) "wyłączone" else "${it / 1024} KiB" }, choices.indexOf(config.tsWriteBatch)) {
                            saveConfig(config.copy(tsWriteBatch = choices[it]))
                        }
                    },
                    SettingItem.Action("Bufory poprzednich kanałów", if (config.bgCount == 0) "wyłączone" else "${config.bgCount}") {
                        val counts = (0..3).toList()
                        choose("Bufory poprzednich kanałów", counts.map { if (it == 0) "wyłączone" else "$it" }, config.bgCount) {
                            val count = counts[it]
                            saveConfig(config.copy(bgCount = count), "Bufory poprzednich kanałów: $count.")
                            backgroundBuffers.trim(minOf(3, count + pipWindows.size)).forEach(::closeBackground)
                        }
                    },
                    SettingItem.Action("Długość buforów poprzednich kanałów", if (config.bgBufMin < 0) "jak timeshift" else "${config.bgBufMin} min") {
                        val choices = (listOf(-1, 1, 5, 10, 15, 30, 60, 90, 120, 180, 240, 300, 360) + config.bgBufMin).distinct().sorted()
                        choose("Długość buforów poprzednich kanałów", choices.map { if (it < 0) "jak timeshift" else "$it min" }, choices.indexOf(config.bgBufMin)) {
                            val minutes = choices[it]
                            saveConfig(config.copy(bgBufMin = minutes))
                            val max = if (minutes < 0) config.tsMin else minOf(minutes, config.tsMin)
                            backgroundBuffers.snapshot().forEach { (_, old) -> old.session.buffer.maxMin = max }
                        }
                    },
                    SettingItem.Toggle("Chroń wszystkie nagrania w buforach", config.bgProtectAll,
                        "nie zastępuj buforów, w których trwa nagrywanie") { saveConfig(config.copy(bgProtectAll = it)) },
                    SettingItem.Toggle("Chroń nagrania audycji", config.bgProtectEvent,
                        "nie zastępuj bufora nagrywającego konkretną audycję") { saveConfig(config.copy(bgProtectEvent = it)) },
                    SettingItem.Toggle("Informuj o zastąpieniu bufora", config.bgReplaceMsg) {
                        saveConfig(config.copy(bgReplaceMsg = it))
                    },
                    SettingItem.Toggle("PiP (eksperymentalne)", config.pipEnabled, "do trzech wyciszonych okien VLC") { enabled ->
                        saveConfig(config.copy(pipEnabled = enabled))
                        if (!enabled) pipWindows.toList().forEach(::closePip)
                    },
                    SettingItem.Action("PiP — odstęp między klatkami", "${config.pipFrameMs / 1000} s") {
                        val intervals = listOf(1000, 2000, 3000, 5000)
                        choose("PiP — odstęp między klatkami", intervals.map { "${it / 1000} s" }, intervals.indexOf(config.pipFrameMs).coerceAtLeast(0)) {
                            saveConfig(config.copy(pipFrameMs = intervals[it]))
                        }
                    },
                    SettingItem.Action("PiP — położenie okien", pipPositions[config.pipPos]) {
                        choose("PiP — położenie okien", pipPositions, config.pipPos) { saveConfig(config.copy(pipPos = it)) }
                    },
                    SettingItem.Action("PiP — rozmiar okien", "${config.pipWidthPercent}% szerokości") {
                        val sizes = listOf(20, 25, 33, 40, 50)
                        choose("PiP — rozmiar okien", sizes.map { "$it% szerokości" }, sizes.indexOf(config.pipWidthPercent).coerceAtLeast(0)) {
                            saveConfig(config.copy(pipWidthPercent = sizes[it]))
                        }
                    },
                    SettingItem.Toggle("Podgląd klatek przy przewijaniu", config.seekPreview, "timeshift i nagrania") {
                        saveConfig(config.copy(seekPreview = it))
                    },
                    SettingItem.Action("Krok ◀ ▶ (krótkie)", "${config.tsStepSec} s") {
                        val steps = (listOf(1, 2, 3, 4, 5) + config.tsStepSec).distinct().sorted()
                        choose("Krok ◀ ▶ krótki (sekundy)", steps.map { "$it s" }, steps.indexOf(config.tsStepSec)) {
                            saveConfig(config.copy(tsStepSec = steps[it]), "Krok ◀ ▶: ${steps[it]} s.")
                        }
                    },
                    SettingItem.Action("Krok ◀ ▶ (przytrzymanie)", "${config.tsStepSecLong} s") {
                        val steps = listOf(10, 15, 20, 25, 30)
                        choose("Krok ◀ ▶ długi (sekundy)", steps.map { "$it s" }, steps.indexOf(config.tsStepSecLong)) {
                            saveConfig(config.copy(tsStepSecLong = steps[it]), "Krok ◀ ▶ długi: ${steps[it]} s.")
                        }
                    },
                    SettingItem.Action("Krok ▲ ▼ (krótkie)", formatDuration(config.tsStepUdSec * 1000L)) {
                        val steps = (listOf(30, 60, 90, 120) + config.tsStepUdSec).distinct().sorted()
                        choose("Krok ▲ ▼ krótki", steps.map { formatDuration(it * 1000L) }, steps.indexOf(config.tsStepUdSec)) {
                            saveConfig(config.copy(tsStepUdSec = steps[it]), "Krok ▲ ▼: ${formatDuration(steps[it] * 1000L)}.")
                        }
                    },
                    SettingItem.Action("Krok ▲ ▼ (przytrzymanie)", "${config.tsStepUdLongMin} min") {
                        val steps = listOf(3, 6, 9, 12, 15)
                        choose("Krok ▲ ▼ długi (minuty)", steps.map { "$it min" }, steps.indexOf(config.tsStepUdLongMin)) {
                            saveConfig(config.copy(tsStepUdLongMin = steps[it]), "Krok ▲ ▼ długi: ${steps[it]} min.")
                        }
                    },
                    SettingItem.Toggle("Wstecz wraca na żywo", config.tsBackLive) {
                        saveConfig(config.copy(tsBackLive = it))
                    },
                    SettingItem.Action("Najdłuższe nagranie z timeshiftu", "${config.recMaxH} h") {
                        val hours = (1..6).toList()
                        choose("Najdłuższe nagranie (godziny)", hours.map { "$it h" }, hours.indexOf(config.recMaxH)) {
                            saveConfig(config.copy(recMaxH = hours[it]), "Najdłuższe nagranie: ${hours[it]} h.")
                        }
                    },
                    SettingItem.Action(
                        "Nagrania lokalne",
                        "${LocalRecordings.root(config).path} — obok bufora, najwyżej ${(LocalRecordings.MAX_SHARE * 100).toInt()}% dysku; " +
                            "OK otwiera katalog",
                    ) {
                        val dir = LocalRecordings.root(config)
                        status = runCatching { dir.mkdirs(); java.awt.Desktop.getDesktop().open(dir) }
                            .fold({ "Otwarto: ${dir.path}" }, { "Nie udało się otworzyć katalogu: ${it.message}" })
                    },
                    SettingItem.Header("Dźwięk"),
                    SettingItem.Action(
                        "Głośność aplikacji",
                        "${config.appVolume}%" + (if (config.appMuted) " (wyciszone)" else "") + " — niezależna od głośności Windows",
                    ) {
                        editNumber("Głośność aplikacji (%)", config.appVolume, 0..DesktopConfig.MAX_VOLUME) {
                            vlcSession?.setAudioLevel(it, config.appMuted)
                            config.copy(appVolume = it)
                        }
                    },
                    SettingItem.Toggle("Wyciszenie", config.appMuted) { setAppVolume(config.appVolume, it) },
                    SettingItem.Toggle(
                        "Klawisze głośności sterują aplikacją",
                        config.volumeKeysApp,
                        "gdy E2Stream jest na wierzchu; w tle działają jak zwykle w Windows",
                    ) { saveConfig(config.copy(volumeKeysApp = it)) },
                    SettingItem.Action("Krok głośności", "${config.volumeStep}%") {
                        editNumber("Krok głośności (%)", config.volumeStep, 1..25) { config.copy(volumeStep = it) }
                    },
                    SettingItem.Action("Ścieżka dźwięku teraz", "wybór ścieżki bieżącego kanału (zapamiętywany)") {
                        showAudioPick(inSettings = true)
                    },
                    SettingItem.Action("Zapomnij zapamiętane ścieżki", "zapamiętane kanały: ${audioChoices.count(config.host)}") {
                        audioChoices.clear(config.host)
                        status = "Usunięto zapamiętane ścieżki dźwięku."
                    },
                    SettingItem.Toggle(
                        "Ścieżki dźwiękowe wspólne",
                        config.audioSync,
                        "wybory ścieżek synchronizowane z dekoderem (wtyczka EPG Scan)",
                    ) {
                        saveConfig(config.copy(audioSync = it))
                        if (it) syncAudio(manual = true)
                    },
                    SettingItem.Action(
                        "Synchronizuj ścieżki teraz",
                        audioSyncStatus.ifBlank { if (catalog?.usesPlugin == true) "jeszcze nie synchronizowano" else "wymaga wtyczki EPG Scan" },
                    ) { syncAudio(manual = true) },
                    SettingItem.Action("Preferowany język", config.audioLang.ifBlank { "domyślny strumienia" }) {
                        editText("Preferowany język dźwięku", config.audioLang, "kody języków, np. pl,pol,en") {
                            config.copy(audioLang = it.trim())
                        }
                    },
                    SettingItem.Action("Przesunięcie dźwięku", audioDelayLabel(config.audioDelayMs)) { showAudioDelay(inSettings = true) },
                    SettingItem.Header("Zmiany VLC"),
                    SettingItem.Action("Zastosuj teraz", "uruchamia ponownie bieżący kanał z nowymi ustawieniami") {
                        if (playingChannel == null) status = "Nie odtwarzasz żadnego kanału." else restartPlayback()
                    },
                )
                SettingsScreen.APPEARANCE -> listOf(
                    SettingItem.Header("Lista kanałów"),
                    percentItem("Czcionka listy kanałów", config.uiListFont) { config.copy(uiListFont = it) },
                    percentItem("Ikony na liście kanałów", config.uiListIcon) { config.copy(uiListIcon = it) },
                    SettingItem.Header("EPG (wydarzenia, EPG kanału, Multi EPG, szukanie)"),
                    percentItem("Czcionka okien EPG", config.uiEpgFont) { config.copy(uiEpgFont = it) },
                    SettingItem.Header("Pasek kanału"),
                    percentItem("Czcionka paska kanału", config.uiBannerFont) { config.copy(uiBannerFont = it) },
                    percentItem("Ikona na pasku kanału", config.uiBannerIcon) { config.copy(uiBannerIcon = it) },
                    SettingItem.Toggle("Wskaźnik nagrywania ● REC na obrazie", config.showRecordingIndicator) {
                        saveConfig(config.copy(showRecordingIndicator = it))
                    },
                )
                SettingsScreen.EPG -> listOf(
                    SettingItem.Header("EPG"),
                    SettingItem.Action(
                        "Aktualizacja z EPG Scan",
                        if (config.epgUpdateMode == DesktopConfig.EPG_UPDATE_STARTUP) "przy każdym uruchomieniu" else "raz dziennie",
                    ) {
                        val modes = listOf(DesktopConfig.EPG_UPDATE_DAILY, DesktopConfig.EPG_UPDATE_STARTUP)
                        val labels = listOf("raz dziennie", "przy każdym uruchomieniu")
                        choose("Aktualizacja z EPG Scan", labels, modes.indexOf(config.epgUpdateMode)) {
                            saveConfig(config.copy(epgUpdateMode = modes[it]), "Aktualizacja z EPG Scan: ${labels[it]}.")
                        }
                    },
                    SettingItem.Toggle("Pobieraj EPG codziennie (bez wtyczki EPG Scan)", config.epgDaily) {
                        saveConfig(config.copy(epgDaily = it))
                    },
                    SettingItem.Action("Godzina pobierania EPG", config.epgHour) {
                        navigator.openEditor(SettingsEditor("Godzina pobierania EPG", config.epgHour, "HH:MM", maxLength = 5) { input ->
                            val hour = DesktopConfig.normalizeHour(input)
                            if (hour == null) "Format HH:MM, np. 05:00."
                            else {
                                saveConfig(config.copy(epgHour = hour), "Godzina pobierania EPG: $hour.")
                                null
                            }
                        })
                    },
                    SettingItem.Action("EPG na ile dni do przodu", "${config.epgDays}") {
                        editNumber("EPG na ile dni do przodu", config.epgDays, 1..14) { config.copy(epgDays = it) }
                    },
                    SettingItem.Toggle(
                        "EIT ze strumienia (teraz/następne)",
                        config.eitStream,
                        "aktualne „teraz/następne” z oglądanego kanału (Enigma2: Include EIT in http streams); " +
                            "działa od następnego przełączenia kanału",
                    ) { enabled -> if (enabled) enableStreamEit() else saveConfig(config.copy(eitStream = false)) },
                ) + (if (!config.eitStream) emptyList() else listOf(
                    SettingItem.Toggle(
                        "Podmieniaj EPG po odebraniu EIT",
                        config.eitReplace,
                        "zmieniona audycja trafia do zapisanego EPG kanału (do następnego pobrania EPG)",
                    ) { saveConfig(config.copy(eitReplace = it)) },
                )) + listOf(
                    SettingItem.Action("Bieżąca audycja", epgError ?: "OpenWebif, odświeżana co minutę (${nowEvents.size} kanałów)") {
                        epgRefresh++
                        status = "Odświeżam bieżące EPG…"
                    },
                    SettingItem.Action(
                        "Pobierz EPG teraz",
                        when {
                            epgSyncBusy -> "trwa… $epgSyncStatus"
                            epgSyncStatus.isNotBlank() -> epgSyncStatus
                            config.lastEpgFetch > 0 -> "ostatnio: " + EpgTime.day(config.lastEpgFetch / 1000) + " " + EpgTime.clock(config.lastEpgFetch / 1000)
                            else -> "jeszcze nie pobierano"
                        },
                    ) { syncEpg(manual = true) },
                    SettingItem.Action("Zapisane EPG", "kanałów: $epgStoreCount — usuń, aby pobrać od nowa") {
                        epgRepo.store.clear()
                        epgRepo.invalidate()
                        epgStoreCount = 0
                        saveConfig(config.copy(lastEpgFetch = 0, epgPackIdentity = ""), "Usunięto zapisane EPG.")
                    },
                    SettingItem.Header("Ikony kanałów"),
                    SettingItem.Toggle("Ikony kanałów z dekodera", config.picons) {
                        saveConfig(config.copy(picons = it))
                        if (it && Picons.count() == 0) fetchPicons(fresh = false, manual = true)
                    },
                    SettingItem.Toggle("Zastępuj brakujące picony logo E2Stream", config.missingPiconLogo) {
                        saveConfig(config.copy(missingPiconLogo = it))
                    },
                    SettingItem.Action("Katalog picon na dekoderze", config.piconDir.ifBlank { "odczytaj z ustawień Enigmy2" }) {
                        editText("Katalog picon na dekoderze", config.piconDir, "puste = odczytaj z ustawień Enigmy2") {
                            config.copy(piconDir = it.trim().trimEnd('/'))
                        }
                    },
                    SettingItem.Action(
                        "Pobierz EPG i ikony teraz",
                        when {
                            piconsBusy -> "trwa… $piconStatus"
                            piconStatus.isNotBlank() -> piconStatus
                            else -> "zapisane ikony: ${Picons.count()}"
                        },
                    ) {
                        epgRefresh++
                        syncEpg(manual = true)
                        fetchPicons(fresh = false, manual = true)
                    },
                    SettingItem.Action("Pobierz ikony od nowa", "usuwa zapisane ikony i pobiera wszystkie") {
                        fetchPicons(fresh = true, manual = true)
                    },
                )
                SettingsScreen.GENERAL -> listOf(
                    SettingItem.Header("Bukiety i kanały"),
                    SettingItem.Action(
                        "Widoczne bukiety",
                        if (config.hiddenBouquets.isEmpty()) "wszystkie" else "ukryte: ${config.hiddenBouquets.size}",
                    ) {
                        if (catalog == null) status = "Najpierw połącz się z dekoderem."
                        else navigator.push(SettingsScreen.BOUQUETS, settingsItems(SettingsScreen.BOUQUETS))
                    },
                    SettingItem.Toggle("Po uruchomieniu wróć do ostatniego kanału", config.resumeLast) {
                        saveConfig(config.copy(resumeLast = it))
                    },
                    SettingItem.Action(
                        "Po uruchomieniu przełącz na kanał",
                        if (config.resumeLast) "nieaktywne (włączony powrót do ostatniego)"
                        else config.startChannelName.ifBlank { "pierwszy kanał" },
                    ) {
                        val currentCatalog = catalog
                        val bouquets = visibleBouquets()
                        when {
                            config.resumeLast -> status = "Najpierw wyłącz „Po uruchomieniu wróć do ostatniego kanału”."
                            currentCatalog == null || bouquets.isEmpty() -> status = "Najpierw połącz się z dekoderem."
                            else -> choose(
                                "Kanał startowy — bukiet",
                                listOf("pierwszy kanał") + bouquets.map { it.name },
                                if (config.startChannelRef.isBlank()) 0
                                else bouquets.indexOfFirst { it.ref == config.startBouquetRef } + 1,
                            ) { bouquetIndex ->
                                val bouquet = bouquets.getOrNull(bouquetIndex - 1)
                                if (bouquet == null) {
                                    saveConfig(
                                        config.copy(startBouquetRef = "", startChannelRef = "", startChannelName = ""),
                                        "Kanał startowy: pierwszy kanał.",
                                    )
                                    return@choose
                                }
                                scope.launch {
                                    status = "Pobieranie kanałów bukietu „${bouquet.name}”…"
                                    val list = try {
                                        if (bouquet.ref == selectedBouquet?.ref && channels.isNotEmpty()) channels
                                        else withContext(Dispatchers.IO) {
                                            DecoderClient(config).loadChannels(bouquet, currentCatalog.usesPlugin)
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        status = e.message ?: "Nie udało się pobrać kanałów."
                                        return@launch
                                    }
                                    if (list.isEmpty()) {
                                        status = "Bukiet „${bouquet.name}” nie zawiera kanałów."
                                        return@launch
                                    }
                                    status = "Wybierz kanał startowy z bukietu „${bouquet.name}”."
                                    choose(
                                        "Kanał startowy (${bouquet.name})",
                                        list.map { "${it.number}. ${it.name}" },
                                        list.indexOfFirst { it.ref == config.startChannelRef },
                                    ) { index ->
                                        val channel = list[index]
                                        saveConfig(
                                            config.copy(
                                                startBouquetRef = bouquet.ref,
                                                startChannelRef = channel.ref,
                                                startChannelName = "${channel.name} (${bouquet.name})",
                                            ),
                                            "Kanał startowy: ${channel.name} (${bouquet.name}).",
                                        )
                                    }
                                }
                            }
                        }
                    },
                    SettingItem.Toggle("Odwróć ▲ / ▼ przy zmianie kanału", config.invertUpDown) {
                        saveConfig(config.copy(invertUpDown = it))
                    },
                    SettingItem.Header("Menu"),
                    SettingItem.Action(
                        tr("Pozycje i kolejność menu"),
                        if (config.menuHidden.isEmpty()) "wszystkie widoczne" else "ukryte: ${config.menuHidden.size}",
                    ) {
                        navigator.push(SettingsScreen.MENU_ITEMS, settingsItems(SettingsScreen.MENU_ITEMS))
                    },
                    SettingItem.Header("Czasy okien"),
                    SettingItem.Action("Czas paska kanału (s)", "${config.bannerSec} s") {
                        editNumber("Czas paska kanału (s)", config.bannerSec, 1..30) { config.copy(bannerSec = it) }
                    },
                    SettingItem.Action("Czas paska timeshiftu i nagrań (s)", "${config.tsBannerSec} s") {
                        editNumber("Czas paska timeshiftu i nagrań (s)", config.tsBannerSec, 1..30) { config.copy(tsBannerSec = it) }
                    },
                    SettingItem.Action(
                        "Czas listy kanałów (s, 0 = bez zamykania)",
                        if (config.channelListSec == 0) "bez zamykania" else "${config.channelListSec} s",
                    ) {
                        editNumber("Czas listy kanałów (s)", config.channelListSec, 0..600) { config.copy(channelListSec = it) }
                    },
                    SettingItem.Action(
                        "Czas okien akcji (s, 0 = bez zamykania)",
                        "menu i okna wyboru: " + if (config.actionDialogSec == 0) "bez zamykania" else "${config.actionDialogSec} s",
                    ) {
                        editNumber("Czas okien akcji (s)", config.actionDialogSec, 0..600) { config.copy(actionDialogSec = it) }
                    },
                    SettingItem.Action(
                        "Czas okien potwierdzenia (s, 0 = bez zamykania)",
                        "np. wyłączenie aplikacji: " + if (config.confirmDialogSec == 0) "bez zamykania" else "${config.confirmDialogSec} s",
                    ) {
                        editNumber("Czas okien potwierdzenia (s)", config.confirmDialogSec, 0..600) { config.copy(confirmDialogSec = it) }
                    },
                    SettingItem.Action(
                        "Czas EPG kanału (s, 0 = bez zamykania)",
                        (if (config.epgChannelSec == 0) "bez zamykania" else "${config.epgChannelSec} s"),
                    ) {
                        editNumber("Czas EPG kanału (s)", config.epgChannelSec, 0..600) { config.copy(epgChannelSec = it) }
                    },
                    SettingItem.Action(
                        "Czas Multi EPG (s, 0 = bez zamykania)",
                        (if (config.epgMultiSec == 0) "bez zamykania" else "${config.epgMultiSec} s"),
                    ) {
                        editNumber("Czas Multi EPG (s)", config.epgMultiSec, 0..600) { config.copy(epgMultiSec = it) }
                    },
                    SettingItem.Toggle("Pokazuj okna informacyjne", !config.hideInfoDialogs) {
                        saveConfig(config.copy(hideInfoDialogs = !it))
                    },
                    SettingItem.Action("Czas okien informacyjnych (s)", "${config.infoDialogSec} s") {
                        editNumber("Czas okien informacyjnych (s)", config.infoDialogSec, 1..600) { config.copy(infoDialogSec = it) }
                    },
                    SettingItem.Header("Harmonogram"),
                    SettingItem.Action("Historia: liczba kanałów", config.historyLimit.toString()) {
                        val limits = ChannelHistory.LIMITS
                        choose("Historia: liczba kanałów", limits.map(Int::toString), limits.indexOf(config.historyLimit)) {
                            val limit = limits[it]
                            saveConfig(config.copy(historyLimit = limit, history = ChannelHistory.encode(ChannelHistory.parse(config.history).take(limit))))
                        }
                    },
                    SettingItem.Action("Historia: kolejność", if (config.historyOrder == "current") "jak w Androidzie" else "bufory, PiP, pozostałe") {
                        choose("Historia: kolejność", listOf("Bufory, PiP, pozostałe", "Jak w Androidzie"), if (config.historyOrder == "current") 1 else 0) {
                            saveConfig(config.copy(historyOrder = if (it == 1) "current" else "buffers"))
                        }
                    },
                    SettingItem.Action("Historia: sekcje", "kolejność i widoczność") {
                        val sections = HistorySections.ordered(config.historySectionsOrder)
                        choose("Sekcje historii", sections.map { ref ->
                            "${HistorySections.label(ref)} — ${if (ref in config.historySectionsHidden) "ukryta" else "widoczna"}"
                        }, 0) { selected ->
                            val ref = sections[selected]
                            val hidden = ref in config.historySectionsHidden
                            val choices = (if (ref == HistorySections.HISTORY) emptyList() else listOf(if (hidden) "Pokaż" else "Ukryj")) +
                                listOf("Przesuń wyżej", "Przesuń niżej")
                            choose(HistorySections.label(ref), choices, 0) { action ->
                                val moveAction = if (ref == HistorySections.HISTORY) action + 1 else action
                                when (moveAction) {
                                    0 -> saveConfig(config.copy(historySectionsHidden =
                                        if (hidden) config.historySectionsHidden - ref else config.historySectionsHidden + ref))
                                    1, 2 -> {
                                        val reordered = sections.toMutableList()
                                        val destination = (selected + if (moveAction == 1) -1 else 1).coerceIn(sections.indices)
                                        reordered.add(destination, reordered.removeAt(selected))
                                        saveConfig(config.copy(historySectionsOrder = reordered))
                                    }
                                }
                            }
                        }
                    },
                    SettingItem.Action(
                        "Czyść zrealizowane po",
                        zapHistoryLabel(config.zapHistoryDays) + " • przełączenia wg harmonogramu",
                    ) {
                        val days = ZapTimerStore.HISTORY_DAYS
                        choose("Czyść zrealizowane po", days.map(::zapHistoryLabel), days.indexOf(config.zapHistoryDays)) {
                            saveConfig(config.copy(zapHistoryDays = days[it]), "Czyść zrealizowane po: ${zapHistoryLabel(days[it])}.")
                        }
                    },
                    SettingItem.Header(tr("Język aplikacji")),
                    SettingItem.Action(tr("Język aplikacji"), AppLanguage.label(config.appLanguage)) {
                        val languages = AppLanguage.choices
                        choose(tr("Język aplikacji"), languages.map(AppLanguage::label), languages.indexOf(config.appLanguage)) {
                            AppLanguage.apply(languages[it])
                            saveConfig(config.copy(appLanguage = languages[it]), "${tr("Język aplikacji")}: ${AppLanguage.label(languages[it])}.")
                        }
                    },
                    SettingItem.Header("Sterowanie"),
                    SettingItem.Action("Przycisk Wróć w oknach", config.backButtonMode.label) {
                        val modes = BackButtonMode.entries
                        choose("Przycisk Wróć w oknach", modes.map { it.label }, modes.indexOf(config.backButtonMode)) {
                            saveConfig(config.copy(backButtonMode = modes[it]), "Przycisk Wróć: ${modes[it].label}.")
                        }
                    },
                    SettingItem.Header("Blokada"),
                    SettingItem.Action("PIN do ustawień", if (config.pin.isEmpty()) "brak blokady" else "ustawiony") {
                        navigator.openEditor(
                            SettingsEditor(
                                "PIN do ustawień",
                                config.pin,
                                "maks. 6 cyfr; puste = bez blokady",
                                secret = true,
                                digitsOnly = true,
                                maxLength = 6,
                            ) { value ->
                                pinUnlockedUntil = if (config.pinMin <= 0) Long.MAX_VALUE
                                else System.currentTimeMillis() + config.pinMin * 60_000L
                                saveConfig(config.copy(pin = value), if (value.isEmpty()) "Usunięto PIN." else "Ustawiono PIN.")
                                null
                            },
                        )
                    },
                    SettingItem.Action(
                        "Pytaj o PIN ponownie po",
                        if (config.pin.isEmpty()) "nieaktywne (brak PIN-u)"
                        else if (config.pinMin <= 0) "do wyjścia z aplikacji" else "${config.pinMin} min",
                    ) {
                        val minutes = listOf(1, 5, 15, 60, 0)
                        if (config.pin.isEmpty()) status = "Najpierw ustaw PIN."
                        else choose(
                            "Pytaj o PIN ponownie po",
                            minutes.map { if (it == 0) "do wyjścia z aplikacji" else "$it min" },
                            minutes.indexOf(config.pinMin),
                        ) { saveConfig(config.copy(pinMin = minutes[it])) }
                    },
                )
                SettingsScreen.REMOTE -> listOf(
                    SettingItem.Header("Pilot"),
                    SettingItem.Toggle(
                        "Aktywuj okno dowolnym klawiszem pilota",
                        config.activateAnyRemoteKey,
                        "w tle klawisz pilota IR lub przypisanego urządzenia HID przywołuje okno; klawiatura działa tylko w aktywnym oknie",
                    ) { saveConfig(config.copy(activateAnyRemoteKey = it)) },
                    (remoteKeyItem(VirtualRemoteKey.ACTIVATE) as SettingItem.Action).let { item ->
                        SettingItem.Action(
                            "Aktywuj okno klawiszem",
                            "dodatkowe przyciski pilota HID / IR; nie zmienia ich zwykłej funkcji • ${item.summary}",
                            item.onClick,
                        )
                    },
                    SettingItem.Action(
                        "Aktywacja klawiaturą lub myszą",
                        activationBindings.get().joinToString(", ") { ActivationKeys.label(it) }.ifEmpty { "— brak —" },
                    ) {
                        val assigned = activationBindings.get().sortedBy { ActivationKeys.label(it) }
                        choose(
                            "Aktywacja klawiaturą lub myszą",
                            listOf("Dodaj przycisk lub kombinację") + assigned.map { "Usuń: ${ActivationKeys.label(it)}" },
                            0,
                        ) { index ->
                            if (index == 0) {
                                activationTracker.resetCapture()
                                captureActivation = true
                                captureActivationInput.set(true)
                                status = "Naciśnij i puść przycisk lub kombinację."
                            } else {
                                val updated = activationBindings.get().filterNot { it == assigned[index - 1] }.toSet()
                                activationBindings.set(updated)
                                saveConfig(config.copy(activationKeys = ActivationKeys.encode(updated)), "Usunięto aktywację okna.")
                            }
                        }
                    },
                    SettingItem.Action(
                        "Przejmuj klawisze systemowe",
                        when (config.systemKeys) {
                            "all" -> "ze wszystkich klawiatur, gdy E2Stream jest aktywny"
                            "off" -> "wyłączone — Windows obsługuje Home, multimedia, Menu, klawisz Windows"
                            else -> "tylko z pilota (USB/Bluetooth), gdy E2Stream jest aktywny — klawiatura laptopa działa zwykle"
                        },
                    ) {
                        val values = listOf("remote", "all", "off")
                        choose(
                            "Przejmuj klawisze systemowe",
                            listOf("Tylko z pilota (USB / Bluetooth)", "Ze wszystkich klawiatur", "Wyłączone"),
                            values.indexOf(config.systemKeys).coerceAtLeast(0),
                        ) { saveConfig(config.copy(systemKeys = values[it]), "Klawisze systemowe: ${listOf("tylko z pilota", "ze wszystkich klawiatur", "wyłączone")[it]}.") }
                    },
                    SettingItem.Action("Przycisk zasilania Windows (Power pilota)", powerButtonSummary) {
                        scope.launch {
                            val state = withContext(Dispatchers.IO) { WindowsPowerButton.query() }
                            if (state == null) {
                                status = "Nie udało się odczytać ustawień zasilania Windows (powercfg)."
                                return@launch
                            }
                            powerButtonSummary = "teraz: ${WindowsPowerButton.describe(state)}"
                            val previous = config.powerButtonPrev.split(',').mapNotNull { it.trim().toIntOrNull() }
                                .takeIf { it.size == 2 }?.let { WindowsPowerButton.State(it[0], it[1]) }
                            val options = buildList {
                                add("Nic nie rób — Power pilota tylko dla E2Stream (zalecane)")
                                if (previous != null && previous != state) add("Przywróć: ${WindowsPowerButton.describe(previous)}")
                                add("Zostaw: ${WindowsPowerButton.describe(state)}")
                            }
                            navigator.openChoice(
                                SettingsChoice(
                                    "Przycisk zasilania Windows",
                                    options,
                                    0,
                                    body = "Klawisz Power pilota Windows traktuje jak przycisk zasilania laptopa i żadna aplikacja go nie zatrzyma. " +
                                        "„Nic nie rób” dotyczy też przycisku laptopa (przytrzymanie przez kilka sekund nadal wyłącza komputer). " +
                                        "Teraz: ${WindowsPowerButton.describe(state)}.",
                                ) { index ->
                                    val target = when {
                                        index == 0 -> WindowsPowerButton.State(0, 0)
                                        options[index].startsWith("Przywróć") -> previous
                                        else -> null
                                    } ?: return@SettingsChoice
                                    scope.launch {
                                        val ok = withContext(Dispatchers.IO) { WindowsPowerButton.set(target) }
                                        if (ok) {
                                            if (index == 0 && config.powerButtonPrev.isBlank()) saveConfig(config.copy(powerButtonPrev = "${state.ac},${state.dc}"))
                                            if (index != 0) saveConfig(config.copy(powerButtonPrev = ""))
                                            powerButtonSummary = "teraz: ${WindowsPowerButton.describe(target)}"
                                            status = "✓ Przycisk zasilania Windows: ${WindowsPowerButton.describe(target)}"
                                            logInfo("zasilanie: przycisk zasilania Windows → ${WindowsPowerButton.describe(target)}")
                                        } else {
                                            status = "✗ Nie udało się zmienić przycisku zasilania\nustaw ręcznie: Panel sterowania → Opcje zasilania"
                                        }
                                    }
                                }
                            )
                        }
                    },
                    SettingItem.Action("Klawisze pilota", "przypisz klawisze pilota i klawiatury do przycisków") {
                        navigator.push(SettingsScreen.REMOTE_KEYS, settingsItems(SettingsScreen.REMOTE_KEYS))
                    },
                    SettingItem.Action("Mapowanie OK i strzałek — bez paska", "co robią OK i strzałki podczas oglądania") {
                        navigator.push(SettingsScreen.NAV_NO_BANNER, settingsItems(SettingsScreen.NAV_NO_BANNER))
                    },
                    SettingItem.Action("Mapowanie OK i strzałek — z paskiem kanału", "gdy widoczny jest pasek kanału") {
                        navigator.push(SettingsScreen.NAV_BANNER, settingsItems(SettingsScreen.NAV_BANNER))
                    },
                    SettingItem.Action("Sterowanie listą i rolką", "osobne akcje na liście oraz podczas oglądania") {
                        navigator.push(SettingsScreen.LIST_INPUTS, settingsItems(SettingsScreen.LIST_INPUTS))
                    },
                    SettingItem.Action("Test pilota", "sprawdź, jakie klawisze odbiera program") {
                        testEvents = emptyList()
                        navigator.push(SettingsScreen.REMOTE_TEST)
                    },
                    SettingItem.Header("Power"),
                    remoteKeyItem(VirtualRemoteKey.POWER),
                    SettingItem.Header("Odbiornik pilota HID"),
                    SettingItem.Action("Stan odbiornika", hidDiagnostic) {},
                    SettingItem.Header("Pilot IR przez WinLIRC / LIRC"),
                    SettingItem.Toggle("Odbieraj klawisze z WinLIRC / LIRC", config.lircEnabled) {
                        saveConfig(config.copy(lircEnabled = it), if (it) "Pilot IR: łączenie z WinLIRC/LIRC." else "Pilot IR wyłączony.")
                    },
                    SettingItem.Action("Serwer WinLIRC / LIRC", "${config.lircHost}:${config.lircPort}") {
                        editText("Adres serwera WinLIRC / LIRC", config.lircHost, "np. 127.0.0.1") {
                            config.copy(lircHost = it.trim().ifEmpty { "127.0.0.1" })
                        }
                    },
                    SettingItem.Action("Port serwera WinLIRC / LIRC", config.lircPort.toString()) {
                        editNumber("Port serwera WinLIRC / LIRC", config.lircPort, 1..65535) { config.copy(lircPort = it) }
                    },
                    SettingItem.Action("Stan pilota IR", lircState) {},
                )
                SettingsScreen.REMOTE_KEYS -> listOf<SettingItem>(
                    SettingItem.Action("Przywróć domyślne klawisze", "Enter, strzałki, Esc, Home, PgUp/PgDn, F1, cyfry") {
                        choose("Przywrócić domyślne klawisze?", listOf("Tak, przywróć", "Anuluj"), 1) {
                            if (it == 0) {
                                universalBindings = UniversalRemoteMap.defaults
                                saveConfig(config.copy(universalRemoteBindings = ""), "Przywrócono domyślne klawisze.")
                            }
                        }
                    },
                    SettingItem.Header("Przyciski"),
                ) + VirtualRemoteKey.entries.map(::remoteKeyItem)
                SettingsScreen.NAV_NO_BANNER -> navigationItems(withBanner = false)
                SettingsScreen.NAV_BANNER -> navigationItems(withBanner = true)
                SettingsScreen.LIST_INPUTS -> {
                    val mapping = ListInputMap.parse(config.listInputMap)
                    val playbackActions = NavAction.entries
                    val listActions = ListInputAction.entries
                    fun listWheel(up: Boolean): SettingItem {
                        val name = if (up) "Rolka w górę — lista" else "Rolka w dół — lista"
                        val current = if (up) config.listWheelUp else config.listWheelDown
                        return SettingItem.Action(name, listActions.first { it.name == current }.label) {
                            choose(name, listActions.map { it.label }, listActions.indexOfFirst { it.name == current }.coerceAtLeast(0)) {
                                val action = listActions[it].name
                                saveConfig(if (up) config.copy(listWheelUp = action) else config.copy(listWheelDown = action))
                            }
                        }
                    }
                    fun playbackWheel(up: Boolean): SettingItem {
                        val name = if (up) "Rolka w górę — oglądanie" else "Rolka w dół — oglądanie"
                        val current = if (up) config.playbackWheelUp else config.playbackWheelDown
                        return SettingItem.Action(name, playbackActions.first { it.name == current }.label) {
                            choose(name, playbackActions.map { it.label }, playbackActions.indexOfFirst { it.name == current }.coerceAtLeast(0)) {
                                val action = playbackActions[it].name
                                saveConfig(if (up) config.copy(playbackWheelUp = action) else config.copy(playbackWheelDown = action))
                            }
                        }
                    }
                    listOf(
                        listWheel(true), listWheel(false), playbackWheel(true), playbackWheel(false),
                        SettingItem.Header("Akcje przycisków na liście; OK, Wstecz, Home i cyfry są stałe."),
                    ) + VirtualRemoteKey.entries.filterNot { it in ListInputMap.fixed }.map { key ->
                        SettingItem.Action(key.label, mapping[key]?.label ?: "domyślnie") {
                            val actions = listOf("Domyślna") + listActions.map { it.label }
                            choose(key.label, actions, mapping[key]?.let { listActions.indexOf(it) + 1 } ?: 0) { choice ->
                                val updated = ListInputMap.parse(config.listInputMap).toMutableMap()
                                if (choice == 0) updated.remove(key) else updated[key] = listActions[choice - 1]
                                saveConfig(config.copy(listInputMap = ListInputMap.encode(updated)))
                            }
                        }
                    }
                }
                SettingsScreen.REMOTE_TEST -> emptyList()
                SettingsScreen.BOUQUETS -> {
                    val television = catalog?.bouquets.orEmpty()
                    val all = BouquetOrder.arrange(television + RECORDINGS_BOUQUET + LOCAL_RECORDINGS_BOUQUET, config.bouquetOrder)
                    val modes = ChannelNumbering.modes
                    val labels = listOf("Z dekodera", "Auto (100/1000)", "100", "1000")
                    listOf<SettingItem>(
                        SettingItem.Action("Numeracja kanałów", labels[modes.indexOf(config.channelNumbering).coerceAtLeast(0)]) {
                            choose("Numeracja kanałów", labels, modes.indexOf(config.channelNumbering).coerceAtLeast(0)) { choice ->
                                saveConfig(config.copy(channelNumbering = modes[choice]))
                                selectedBouquet?.takeUnless { isRecordingsBouquet(it.ref) }?.let { bouquet ->
                                    scope.launch { loadBouquetChannels(bouquet) }
                                }
                            }
                        },
                        SettingItem.Header("OK — pokaż, ukryj lub zmień kolejność."),
                    ) +
                        all.mapIndexed { index, bouquet ->
                            val hidden = bouquet.ref in config.hiddenBouquets
                            SettingItem.Action("${index + 1}. ${bouquet.name}", if (hidden) "ukryty" else "widoczny") {
                                choose(bouquet.name, listOf(if (hidden) "Pokaż" else "Ukryj", "Przesuń wyżej", "Przesuń niżej"), 0) { choice ->
                                    when (choice) {
                                        0 -> {
                                            val next = if (hidden) config.hiddenBouquets - bouquet.ref else config.hiddenBouquets + bouquet.ref
                                            if (bouquet in television && television.isNotEmpty() && television.all { it.ref in next }) {
                                                status = "Co najmniej jeden bukiet kanałów musi być widoczny."
                                            } else {
                                                saveConfig(config.copy(hiddenBouquets = next))
                                                if (playBouquetRef in next) playList = listOfNotNull(playingChannel)
                                                refreshVisibleMembers()
                                                val current = selectedBouquet?.takeIf { it.ref !in next }
                                                    ?: visibleBouquets().firstOrNull()
                                                current?.let { scope.launch { loadBouquetChannels(it) } }
                                            }
                                        }
                                        1, 2 -> {
                                            saveConfig(config.copy(bouquetOrder = BouquetOrder.move(all, bouquet.ref, if (choice == 1) -1 else 1)))
                                            selectedBouquet?.takeUnless { isRecordingsBouquet(it.ref) }?.let { current ->
                                                scope.launch { loadBouquetChannels(current) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                }
                SettingsScreen.MENU_ITEMS -> {
                    val order = DesktopMenuItem.inOrder(config.menuOrder)
                    listOf<SettingItem>(SettingItem.Header("OK — ukryj / pokaż, przesuń. Ustawienia i Wyłącz są zawsze na końcu.")) +
                        order.mapIndexed { index, item ->
                            val hidden = item.name in config.menuHidden
                            SettingItem.Action("${index + 1}. ${tr(item.label)}", if (hidden) "ukryta" else "widoczna") {
                                choose(
                                    tr(item.label),
                                    listOf(if (hidden) "Pokaż pozycję" else "Ukryj pozycję", "Przesuń wyżej", "Przesuń niżej"),
                                    0,
                                ) { choice ->
                                    if (choice == 0) {
                                        saveConfig(
                                            config.copy(menuHidden = if (hidden) config.menuHidden - item.name else config.menuHidden + item.name),
                                            "${tr(item.label)}: ${if (hidden) "widoczna" else "ukryta"} w menu.",
                                        )
                                        return@choose
                                    }
                                    val target = index + if (choice == 1) -1 else 1
                                    if (target !in order.indices) {
                                        status = "Pozycja jest już ${if (choice == 1) "pierwsza" else "ostatnia"}."
                                        return@choose
                                    }
                                    val moved = order.toMutableList().apply { add(target, removeAt(index)) }
                                    saveConfig(config.copy(menuOrder = moved.map { it.name }))
                                    navigator.select(target + 1)
                                }
                            }
                        }
                }
                SettingsScreen.INFO -> listOf(
                    SettingItem.Header("Aplikacja E2Stream dla Windows"),
                    SettingItem.Action("Wersja", appVersion()) {},
                    SettingItem.Action(
                        "Sprawdź i zainstaluj aktualizację",
                        updateStatus.ifBlank {
                            if (config.lastUpdateCheck > 0) "ostatnio: " + EpgTime.day(config.lastUpdateCheck / 1000) + " " +
                                EpgTime.clock(config.lastUpdateCheck / 1000) else "jeszcze nie sprawdzano"
                        },
                    ) {
                        checkUpdate(manual = true)
                        checkVlc(manual = false)
                    },
                    SettingItem.Toggle(
                        "Aktualizacja automatyczna",
                        config.autoUpdate,
                        "raz na dobę przy uruchomieniu sprawdza GitHuba i proponuje instalację",
                    ) { saveConfig(config.copy(autoUpdate = it)) },
                    SettingItem.Action(
                        "Kanał aktualizacji",
                        if (config.updateChannel == "test") "stabilne i testowe" else "tylko stabilne",
                    ) {
                        val channels = listOf("stable", "test")
                        choose("Kanał aktualizacji", listOf("tylko stabilne", "stabilne i testowe"), channels.indexOf(config.updateChannel)) {
                            saveConfig(config.copy(updateChannel = channels[it]))
                            updateStatus = ""
                        }
                    },
                    SettingItem.Header("Odtwarzacz VLC"),
                    SettingItem.Action("Wersja VLC", vlcDescription()) {},
                    SettingItem.Action("Aktualizacja VLC", vlcUpdateDescription()) {
                        val external = VlcRuntime.loaded?.source == VlcRuntime.Source.EXTERNAL
                        if (external && VlcRuntime.isNewer(vlcLatest, VlcRuntime.version)) openBrowser("https://www.videolan.org/vlc/")
                        else checkVlc(manual = true)
                    },
                    SettingItem.Header("Aplikacja — więcej"),
                    SettingItem.Action("Wydania na GitHubie", "wszystkie wersje") { openBrowser("$REPOSITORY_URL/releases") },
                    SettingItem.Action("Opis wersji Windows (README)") {
                        openBrowser("$REPOSITORY_URL/blob/windows/0.1.0-test/e2stream/desktop/README.md")
                    },
                    SettingItem.Action("Opis aplikacji (README)") { openBrowser("$REPOSITORY_URL/blob/main/e2stream/README.md") },
                    SettingItem.Header("Wtyczka EPG Scan"),
                    SettingItem.Action("Wtyczka na dekoderze", pluginStatus) { checkPlugin() },
                    SettingItem.Action("Opis wtyczki (README)") { openBrowser("$REPOSITORY_URL/blob/main/epgscan/EPGScan/README.md") },
                )
                SettingsScreen.LOGS -> listOf(
                    SettingItem.Header("Logi i diagnostyka"),
                    SettingItem.Toggle("Statystyki na ekranie", config.showStats) {
                        saveConfig(config.copy(showStats = it))
                    },
                    SettingItem.Action("Wyślij log na dekoder", "${config.ftpDir}/${DecoderUpload.logName()}") {
                        if (config.host.isBlank()) status = "Najpierw ustaw adres dekodera."
                        else {
                            status = "Wysyłam log na dekoder…"
                            scope.launch { uploadLog(manual = true) }
                        }
                    },
                    SettingItem.Toggle("Wysyłaj log na dekoder (co 2 min)", config.logFtp) {
                        saveConfig(config.copy(logFtp = it))
                    },
                    SettingItem.Action("Ostatnie wysłanie logu", logUploadStatus.ifBlank { "jeszcze nie wysyłano" }) {},
                    SettingItem.Action("Miejsce zapisu logów", AppLog.dirFor(config).toString()) {
                        editText("Miejsce zapisu logów", config.logDir, "puste = ${AppLog.defaultDir()}") { config.copy(logDir = it.trim()) }
                    },
                    SettingItem.Action("Otwórz katalog logów", "Eksplorator Windows") {
                        val dir = AppLog.dirFor(config).toFile().also { it.mkdirs() }
                        status = runCatching { java.awt.Desktop.getDesktop().open(dir) }
                            .fold({ "Otwarto katalog logów: $dir" }, { "Nie udało się otworzyć katalogu: ${it.message}" })
                    },
                    SettingItem.Action("Zrzuty TS przy zawieszeniu", "nie dotyczy — w Windows obraz odtwarza VLC (bez bufora TS aplikacji)") {},
                    SettingItem.Header("Pilot"),
                    SettingItem.Toggle(
                        "Śledzenie pilota w logu",
                        config.remoteTrace,
                        "każdy odebrany klawisz (źródło, kod, przypisanie) trafia do logu — do diagnozy pilota; zwykle wyłączone",
                    ) { saveConfig(config.copy(remoteTrace = it)) },
                    SettingItem.Action("Test pilota", "podgląd odbieranych klawiszy") {
                        testEvents = emptyList()
                        navigator.push(SettingsScreen.REMOTE_TEST)
                    },
                )
            }

            // ---------- Klawisze ----------

            fun handleSettingsKey(key: VirtualRemoteKey): Boolean {
                if (isRemoteTestOpen() && navigator.choice == null) {
                    if (key == VirtualRemoteKey.BACK) {
                        val now = System.currentTimeMillis()
                        if (now - lastTestBackAt < 2000) {
                            lastTestBackAt = 0
                            navigator.back()
                        } else {
                            lastTestBackAt = now
                            status = "Naciśnij Wstecz jeszcze raz, aby wyjść z testu."
                        }
                    }
                    return true
                }
                return navigator.handleKey(key, settingsItems(navigator.screen))
            }

            val editorNavKeys = remember {
                setOf(
                    VirtualRemoteKey.UP, VirtualRemoteKey.DOWN, VirtualRemoteKey.LEFT, VirtualRemoteKey.RIGHT,
                    VirtualRemoteKey.OK, VirtualRemoteKey.VOICE, VirtualRemoteKey.DELETE,
                    VirtualRemoteKey.CHANNEL_UP, VirtualRemoteKey.CHANNEL_DOWN,
                )
            }
            /** Dyktowanie Windows (Win+H) do pola tekstowego, które ma fokus — mówi się do mikrofonu komputera. */
            fun startDictation() {
                scope.launch {
                    delay(250)
                    val ok = withContext(Dispatchers.IO) {
                        runCatching {
                            val robot = java.awt.Robot()
                            robot.keyPress(KeyEvent.VK_WINDOWS)
                            robot.keyPress(KeyEvent.VK_H)
                            robot.delay(40)
                            robot.keyRelease(KeyEvent.VK_H)
                            robot.keyRelease(KeyEvent.VK_WINDOWS)
                        }.isSuccess
                    }
                    status = if (ok) "Dyktowanie Windows: mów teraz (mikrofon komputera); ponowne naciśnięcie kończy."
                    else "Nie udało się uruchomić dyktowania Windows (Win+H)."
                }
            }
            SideEffect { navigator.onVoice = ::startDictation }

            // ---------- Numer kanału z cyfr pilota ----------
            var numberBuffer by remember { mutableStateOf("") }
            var numberJob by remember { mutableStateOf<Job?>(null) }
            var numberLookupGeneration by remember { mutableIntStateOf(0) }
            fun commitNumber() {
                numberJob?.cancel()
                numberJob = null
                val number = numberBuffer.toIntOrNull()
                numberBuffer = ""
                if (number == null) return
                val currentCatalog = catalog
                if (currentCatalog == null) {
                    status = "Najpierw połącz się z dekoderem."
                    return
                }
                val generation = ++numberLookupGeneration
                val playbackGeneration = playbackRequestGeneration
                val startingBouquet = selectedBouquet?.ref
                scope.launch {
                    val current = config
                    try {
                        val ordered = BouquetOrder.arrange(currentCatalog.bouquets, current.bouquetOrder)
                        val step = numberingStep(current, currentCatalog)
                        val position = ChannelNumbering.target(number, step)
                        val candidates = if (step == 0) {
                            ordered.filterNot { it.ref in current.hiddenBouquets }.sortedBy { it.ref != selectedBouquet?.ref }
                        } else listOfNotNull(position?.let { ordered.getOrNull(it.first) }).filterNot { it.ref in current.hiddenBouquets }
                        for (bouquet in candidates) {
                            val raw = withContext(Dispatchers.IO) { DecoderClient(current).loadChannels(bouquet, currentCatalog.usesPlugin) }
                            val list = ChannelNumbering.apply(raw, ordered.indexOf(bouquet), step)
                            val target = list.firstOrNull { it.number == number } ?: continue
                            if (generation != numberLookupGeneration || playbackGeneration != playbackRequestGeneration ||
                                catalog !== currentCatalog || config.host != current.host || selectedBouquet?.ref != startingBouquet ||
                                config.hiddenBouquets != current.hiddenBouquets || config.bouquetOrder != current.bouquetOrder ||
                                config.channelNumbering != current.channelNumbering
                            ) return@launch
                            if (isBlocked(target.ref)) {
                                status = "Kanał ${target.name} jest zablokowany."
                                return@launch
                            }
                            bouquetLoadGeneration++
                            busy = false
                            selectedBouquet = bouquet
                            channels = list
                            nowEvents = emptyMap()
                            channelListSelected = list.indexOf(target)
                            showChannelList = false
                            selectChannel(target)
                            return@launch
                        }
                        if (generation == numberLookupGeneration && playbackGeneration == playbackRequestGeneration) status = "Brak kanału o numerze $number."
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (generation == numberLookupGeneration && playbackGeneration == playbackRequestGeneration) status = "Nie udało się wyszukać kanału $number: ${e.message ?: "błąd połączenia"}."
                    }
                }
            }
            fun digit(value: Int) {
                numberLookupGeneration++
                if (numberBuffer.length >= 5) numberBuffer = ""
                numberBuffer += value.toString()
                numberJob?.cancel()
                numberJob = scope.launch {
                    delay(1800)
                    commitNumber()
                }
            }

            // ---------- Długie OK: Menu, a przy pasku kanału — timeshift (jak w Androidzie) ----------
            fun openTimeshiftControls() {
                if (timeshift != null) {
                    bannerVisible = false
                    showPlaybackBar()
                } else {
                    quickPick = QuickPick(
                        "Timeshift",
                        listOf("Ustawienia timeshiftu", "Zamknij"),
                        0,
                        body = "Timeshift jest wyłączony. Włącz go w Ustawienia → Odtwarzanie i obraz → Timeshift " +
                            "(bufor na dysku komputera).",
                    ) { if (it == 0) openSettings(SettingsScreen.PLAYBACK) }
                }
            }
            /** Długie OK: na pasku kanału — timeshift; na pasku timeshiftu — nagrywanie; bez pasków — Menu. */
            /** Przytrzymane OK w nagraniu z kilkoma audycjami: lista audycji, wybór przeskakuje do jej początku. */
            fun pickProgramme() {
                val session = vlcSession ?: return
                val programmes = recordingProgrammes
                val current = programmeAt(programmes, session.time().coerceAtLeast(0))
                quickPick = QuickPick(
                    "Audycje w nagraniu",
                    programmes.map { "${formatDuration(it.offsetMs)}  ${it.title}" },
                    programmes.indexOf(current).coerceAtLeast(0),
                ) { index ->
                    programmes.getOrNull(index)?.let { target ->
                        vlcSession?.let {
                            it.seekTo(target.offsetMs)
                            if (it.isPaused) it.resume()
                        }
                        showPlaybackBar()
                        status = "Audycja: ${target.title}"
                    }
                }
            }

            fun longOk() {
                remoteDiagnostics.log { "key=OK long banner=$bannerVisible playbackBar=$playbackBarVisible" }
                when {
                    playingRecording != null && recordingProgrammes.size > 1 -> pickProgramme()
                    playingRecording == null && timeshift != null && playbackBarVisible -> {
                        playbackBarVisible = false
                        pickRecording()
                    }
                    playingRecording == null && playingChannel != null && bannerVisible -> openTimeshiftControls()
                    else -> openMenu()
                }
            }

            lateinit var dispatchListAction: (ListInputAction) -> Boolean
            fun handleVirtualKey(key: VirtualRemoteKey, held: Boolean = false, skipListMapping: Boolean = false): Boolean {
                if (showExitConfirmation) {
                    handleExitConfirmation(key)
                    return true
                }
                if (!skipListMapping) {
                    val now = System.currentTimeMillis()
                    if (lastVirtualKey == key && now - lastVirtualKeyAt < 90) {
                        remoteDiagnostics.log { "key=$key ignored=repeat intervalMs=${now - lastVirtualKeyAt}" }
                        return true
                    }
                    lastVirtualKey = key
                    lastVirtualKeyAt = now
                }
                remoteDiagnostics.log { "key=$key settings=${navigator.screen} channelList=$showChannelList" }

                if (key == VirtualRemoteKey.POWER) {
                    currentRequestPower.value()
                    return true
                }
                when (key) {
                    VirtualRemoteKey.VOLUME_UP, VirtualRemoteKey.VOLUME_DOWN, VirtualRemoteKey.MUTE ->
                        if (!config.volumeKeysApp) return false
                    else -> Unit
                }
                when (key) {
                    VirtualRemoteKey.VOLUME_UP -> { changeVolume(1); return true }
                    VirtualRemoteKey.VOLUME_DOWN -> { changeVolume(-1); return true }
                    VirtualRemoteKey.MUTE -> { toggleMute(); return true }
                    else -> Unit
                }
                if (navigator.isVisible) return handleSettingsKey(key)
                val historyPick = quickPick?.tag?.startsWith("history-") == true
                val listContext = !showMenu && !pipPicking &&
                    (historyPick || (quickPick == null && showChannelList &&
                        (historySection == HistorySections.HISTORY || !isRecordingsBouquet(selectedBouquet?.ref))))
                if (!skipListMapping && listContext) {
                    ListInputMap.parse(config.listInputMap)[key]?.let { return dispatchListAction(it) }
                }
                if (!showMenu && quickPick == null && showChannelList && !isRecordingsBouquet(selectedBouquet?.ref) &&
                    key in VirtualRemoteKey.DIGIT_0..VirtualRemoteKey.DIGIT_9) {
                    digit(key.ordinal - VirtualRemoteKey.DIGIT_0.ordinal)
                    return true
                }
                if (numberBuffer.isNotEmpty() && !showMenu && quickPick == null) {
                    when (key) {
                        VirtualRemoteKey.OK -> { commitNumber(); return true }
                        VirtualRemoteKey.BACK -> {
                            numberJob?.cancel()
                            numberBuffer = ""
                            return true
                        }
                        else -> Unit
                    }
                }
                if (showMenu) {
                    val result = navigation.handleMenuKey(key)
                    result.activated?.let(::runMenuItem)
                    return result.handled
                }
                quickPick?.let { pick ->
                    when (key) {
                        VirtualRemoteKey.UP, VirtualRemoteKey.DOWN -> {
                            val scroll = pick.eventScroll
                            if (scroll != null) {
                                val direction = if (key == VirtualRemoteKey.DOWN) 1 else -1
                                scope.launch { scroll.animateScrollTo((scroll.value + direction * (scroll.viewportSize * 2 / 3).coerceAtLeast(1)).coerceIn(0, scroll.maxValue)) }
                            } else {
                                val direction = if (key == VirtualRemoteKey.DOWN) 1 else -1
                                quickPick = pick.copy(selected = (pick.selected + direction).mod(pick.options.size))
                            }
                        }
                        VirtualRemoteKey.CHANNEL_UP -> quickPick = pick.copy(selected = (pick.selected - 8).coerceAtLeast(0))
                        VirtualRemoteKey.CHANNEL_DOWN -> quickPick = pick.copy(selected = (pick.selected + 8).coerceAtMost(pick.options.lastIndex))
                        VirtualRemoteKey.OK -> {
                            if (!pick.keepOpen) quickPick = null
                            pick.onSelect(pick.selected)
                        }
                        VirtualRemoteKey.LEFT, VirtualRemoteKey.RIGHT -> {
                            val direction = if (key == VirtualRemoteKey.RIGHT) 1 else -1
                            when {
                                pick.eventScroll != null && pick.wrapOptions && pick.options.isNotEmpty() ->
                                    quickPick = pick.copy(selected = (pick.selected + direction).mod(pick.options.size))
                                pick.onHorizontal != null -> pick.onHorizontal.invoke(direction)
                                direction < 0 -> {
                                    quickPick = null
                                    pick.onBack?.invoke()
                                }
                                else -> return false
                            }
                        }
                        VirtualRemoteKey.MENU -> {
                            quickPick = null
                            (pick.onMenu ?: pick.onBack)?.invoke()
                        }
                        VirtualRemoteKey.BACK -> {
                            quickPick = null
                            pick.onBack?.invoke()
                        }
                        else -> return false
                    }
                    return true
                }

                if (showChannelList) {
                    val bouquets = listBouquets()
                    val listChannels = displayedChannels()
                    when (key) {
                        VirtualRemoteKey.UP -> if (listChannels.isNotEmpty()) channelListSelected = (channelListSelected - 1 + listChannels.size) % listChannels.size
                        VirtualRemoteKey.DOWN -> if (listChannels.isNotEmpty()) channelListSelected = (channelListSelected + 1) % listChannels.size
                        VirtualRemoteKey.LEFT, VirtualRemoteKey.RIGHT -> {
                            val direction = if (key == VirtualRemoteKey.LEFT) -1 else 1
                            val section = historySection
                            if (section != null) {
                                openHistorySection(HistorySections.next(config.historySectionsOrder, config.historySectionsHidden, section, direction))
                            } else bouquetOffset(bouquets, selectedBouquet, direction)?.let(::selectBouquet)
                        }
                        VirtualRemoteKey.OK -> listChannels.getOrNull(channelListSelected)?.let(::activateListRow)
                        VirtualRemoteKey.BACK -> if (selectedBouquet?.ref == REC_BOUQUET && recStack.isNotEmpty() && !pipPicking) {
                            openRecordingDir(Recording(REC_UP, ""))
                        } else {
                            pipPicking = false
                            showChannelList = false
                            historySection = null
                            onHistoryPlay = null
                            historyLoadGeneration++
                            bouquetLoadGeneration++
                            busy = false
                        }
                        VirtualRemoteKey.HOME -> {
                            pipPicking = false
                            showChannelList = false
                            historySection = null
                            onHistoryPlay = null
                            historyLoadGeneration++
                            bouquetLoadGeneration++
                            busy = false
                        }
                        VirtualRemoteKey.INFO, VirtualRemoteKey.GUIDE -> listChannels.getOrNull(channelListSelected)
                            ?.takeUnless { it.ref.startsWith(REC_PREFIX) || isRecordingsBouquet(selectedBouquet?.ref) }
                            ?.let { showChannelEpg(it) }
                        VirtualRemoteKey.CHANNEL_UP -> if (listChannels.isNotEmpty()) {
                            channelListSelected = (channelListSelected - 8).coerceAtLeast(0)
                        }
                        VirtualRemoteKey.CHANNEL_DOWN -> if (listChannels.isNotEmpty()) {
                            channelListSelected = (channelListSelected + 8).coerceAtMost(listChannels.lastIndex)
                        }
                        VirtualRemoteKey.MENU -> {
                            val selected = listChannels.getOrNull(channelListSelected)
                            val row = selected?.let { recRows[it.ref] }
                            val background = selected?.let { channel -> backgroundBuffers.snapshot().firstOrNull { it.first == serviceKey(channel.ref) }?.second }
                            if (selectedBouquet?.ref == LOCAL_REC_BOUQUET && row != null) localRecordingActions(row)
                            else if (selectedBouquet?.ref == REC_BOUQUET && row != null && !row.isDir && row.path != REC_UP) decoderRecordingActions(row)
                            else if (background != null) {
                                quickPick = QuickPick("Bufor: ${background.channel.name}", listOf("Nagraj z bufora", "Menu główne"), 0) {
                                    if (it == 0) scope.launch {
                                        val event = withContext(Dispatchers.IO) {
                                            try {
                                                epgRepo.nowNext(background.channel.ref).first
                                            } catch (e: Exception) {
                                                AppLog.i("EPG: nie udało się odczytać audycji dla ${background.channel.name} (${e.message})")
                                                null
                                            }
                                        }
                                        if (backgroundBuffers.snapshot().any { it.second === background }) {
                                            pickRecording(background, event?.let { e -> NowEvent(e.title, e.begin, e.end) })
                                        } else status = "Bufor kanału nie jest już dostępny."
                                    } else { showChannelList = false; openMenu() }
                                }
                            }
                            else {
                                showChannelList = false
                                openMenu()
                            }
                        }
                        else -> return false
                    }
                    return true
                }

                val session = vlcSession
                if (playingRecording != null && session != null) {
                    val handled = when (key) {
                        VirtualRemoteKey.LEFT -> { seekRecording(-10_000); true }
                        VirtualRemoteKey.RIGHT -> { seekRecording(30_000); true }
                        VirtualRemoteKey.UP -> { seekRecording(300_000); true }
                        VirtualRemoteKey.DOWN -> { seekRecording(-300_000); true }
                        VirtualRemoteKey.FAST_FORWARD -> { seekRecording(60_000); true }
                        VirtualRemoteKey.REWIND -> { seekRecording(-60_000); true }
                        VirtualRemoteKey.OK, VirtualRemoteKey.PLAY_PAUSE -> { togglePlaybackPause(); true }
                        VirtualRemoteKey.PLAY -> { if (session.isPaused) togglePlaybackPause(); true }
                        VirtualRemoteKey.PAUSE -> { if (!session.isPaused) togglePlaybackPause(); true }
                        VirtualRemoteKey.INFO -> { showPlaybackBar(); true }
                        VirtualRemoteKey.STOP -> { stopRecordingToList(); true }
                        VirtualRemoteKey.BACK -> {
                            if (playbackBarVisible && !session.isPaused) playbackBarVisible = false else stopRecordingToList()
                            true
                        }
                        else -> false
                    }
                    if (handled) return true
                }
                val ts = timeshift
                if (ts != null && session != null) {
                    val stepMs = timeshiftSeekStep(config, horizontal = true, held = held)
                    val stepMinMs = timeshiftSeekStep(config, horizontal = false, held = held)
                    val barOpen = playbackBarVisible
                    val handled = when (key) {
                        VirtualRemoteKey.PLAY_PAUSE -> { togglePlaybackPause(); true }
                        VirtualRemoteKey.PLAY -> { if (session.isPaused) togglePlaybackPause(); true }
                        VirtualRemoteKey.PAUSE -> { if (!session.isPaused) togglePlaybackPause(); true }
                        VirtualRemoteKey.REWIND -> { timeshiftSeekBy(-stepMs); true }
                        VirtualRemoteKey.FAST_FORWARD -> { timeshiftSeekBy(stepMs); true }
                        VirtualRemoteKey.STOP -> { timeshiftGoLive(); true }
                        VirtualRemoteKey.LEFT -> barOpen.also { if (it) timeshiftSeekBy(-stepMs) }
                        VirtualRemoteKey.RIGHT -> barOpen.also { if (it) timeshiftSeekBy(stepMs) }
                        VirtualRemoteKey.DOWN -> barOpen.also { if (it) timeshiftSeekBy(-stepMinMs) }
                        VirtualRemoteKey.UP -> barOpen.also { if (it) timeshiftSeekBy(stepMinMs) }
                        VirtualRemoteKey.OK -> barOpen.also { if (it) togglePlaybackPause() }
                        VirtualRemoteKey.BACK -> when {
                            barOpen && !session.isPaused -> { playbackBarVisible = false; true }
                            config.tsBackLive && timeshiftShifted() -> { timeshiftGoLive(); true }
                            else -> false
                        }
                        else -> false
                    }
                    if (handled) return true
                }

                if (key in NavigationKeyMap.keys) {
                    val map = if (bannerVisible) {
                        NavigationKeyMap.resolve(NavigationKeyMap.bannerDefaults, config.navBanner)
                    } else {
                        NavigationKeyMap.resolve(NavigationKeyMap.noBannerDefaults, config.navNoBanner)
                    }
                    runNavAction(map[key] ?: NavAction.NONE)
                    return true
                }
                when (key) {
                    VirtualRemoteKey.CHANNEL_UP -> zap(true)
                    VirtualRemoteKey.CHANNEL_DOWN -> zap(false)
                    VirtualRemoteKey.SETTINGS, VirtualRemoteKey.HOME -> openSettings()
                    VirtualRemoteKey.MENU -> openMenu()
                    VirtualRemoteKey.PLAY_PAUSE -> togglePlaybackPause()
                    VirtualRemoteKey.PLAY -> if (vlcSession?.isPaused == true) togglePlaybackPause()
                    VirtualRemoteKey.PAUSE -> if (vlcSession?.isPaused == false) togglePlaybackPause()
                    VirtualRemoteKey.BACK -> when {
                        bannerVisible -> bannerVisible = false
                        navigation.controlsVisible -> navigation.toggleControls()
                        else -> status = "Menu: przycisk Menu na pilocie lub M na klawiaturze."
                    }
                    VirtualRemoteKey.INFO -> runNavAction(NavAction.EPG_EVENT)
                    VirtualRemoteKey.GUIDE, VirtualRemoteKey.TV_DATA -> runNavAction(NavAction.MULTI_EPG)
                    VirtualRemoteKey.SEARCH -> runNavAction(NavAction.EPG_SEARCH)
                    VirtualRemoteKey.VOICE -> {
                        openEpgSearch()
                        startDictation()
                    }
                    VirtualRemoteKey.DELETE -> Unit
                    VirtualRemoteKey.AUDIO -> runNavAction(NavAction.AUDIO)
                    VirtualRemoteKey.LAST_CHANNEL -> recall()
                    VirtualRemoteKey.RECORD -> recordKey()
                    VirtualRemoteKey.RECORDINGS -> openRecordingsList()
                    VirtualRemoteKey.LOCAL_RECORDINGS -> openRecordingsList(local = true)
                    VirtualRemoteKey.HISTORY -> openHistory()
                    VirtualRemoteKey.BOUQUET_NEXT -> stepBouquet(1)
                    VirtualRemoteKey.BOUQUET_PREV -> stepBouquet(-1)
                    VirtualRemoteKey.ZAP_TIMERS -> openZapTimers()
                    VirtualRemoteKey.DECODER_TIMERS -> openDecoderTimers()
                    VirtualRemoteKey.RESTART_CHANNEL ->
                        if (playingChannel != null && playingRecording == null) restartPlayback() else status = "Nie odtwarzasz żadnego kanału."
                    VirtualRemoteKey.AUDIO_DELAY -> showAudioDelay()
                    VirtualRemoteKey.STATS -> saveConfig(config.copy(showStats = !config.showStats))
                    VirtualRemoteKey.SEND_LOG -> sendLogNow()
                    VirtualRemoteKey.REWIND, VirtualRemoteKey.FAST_FORWARD, VirtualRemoteKey.STOP ->
                        status = "Timeshift jest wyłączony — Ustawienia → Odtwarzanie i obraz → Timeshift."
                    VirtualRemoteKey.DIGIT_0, VirtualRemoteKey.DIGIT_1, VirtualRemoteKey.DIGIT_2,
                    VirtualRemoteKey.DIGIT_3, VirtualRemoteKey.DIGIT_4, VirtualRemoteKey.DIGIT_5,
                    VirtualRemoteKey.DIGIT_6, VirtualRemoteKey.DIGIT_7, VirtualRemoteKey.DIGIT_8,
                    VirtualRemoteKey.DIGIT_9 -> if (playingRecording == null) digit(key.ordinal - VirtualRemoteKey.DIGIT_0.ordinal)
                    else -> return false
                }
                return true
            }

            dispatchListAction = { action ->
                val pick = quickPick?.takeIf { it.tag?.startsWith("history-") == true }
                val channel = if (pick != null) pick.iconChannels.getOrNull(pick.selected)
                    else displayedChannels().getOrNull(channelListSelected)
                when (action) {
                    ListInputAction.NONE -> true
                    ListInputAction.EVENT -> {
                        if (pick != null) pick.onLongSelect?.invoke(pick.selected)
                        else if (channel != null) {
                            val entry = historySection?.takeIf { it == HistorySections.HISTORY }
                                ?.let { historyEntriesByKey[serviceKey(channel.ref)] }
                            showListChannelEvent(
                                channel,
                                onBack = entry?.let { { openHistory(it.ref) } },
                                historyBouquet = entry?.bouquet,
                                isStillRelevant = {
                                    showChannelList && quickPick == null &&
                                        displayedChannels().getOrNull(channelListSelected)?.ref == channel.ref
                                },
                            )
                        }
                        true
                    }
                    ListInputAction.EPG -> {
                        if (channel != null) showChannelEpg(channel)
                        true
                    }
                    ListInputAction.PIP -> {
                        if (channel != null) addPipChannel(channel)
                        true
                    }
                    else -> action.key?.let { handleVirtualKey(it, skipListMapping = true) } ?: false
                }
            }
            fun handleWheel(amount: Float): Boolean =
                if (!isForegroundApplication() || navigator.isVisible || showMenu ||
                    showExitConfirmation || captureButton != null || amount == 0f
                ) false
                else {
                    val historyPick = quickPick?.tag?.startsWith("history-") == true
                    val listContext = !pipPicking &&
                        (historyPick || (quickPick == null && showChannelList &&
                            (historySection == HistorySections.HISTORY || !isRecordingsBouquet(selectedBouquet?.ref))))
                    if (listContext) {
                        val value = if (amount < 0) config.listWheelUp else config.listWheelDown
                        val action = ListInputAction.entries.first { it.name == value }
                        if (action == ListInputAction.NONE) false else dispatchListAction(action)
                    } else if (quickPick == null && !showChannelList) {
                        val value = if (amount < 0) config.playbackWheelUp else config.playbackWheelDown
                        val action = NavAction.entries.first { it.name == value }
                        if (action == NavAction.NONE) false else { runNavAction(action); true }
                    } else false
                }
            val currentWheelHandler = rememberUpdatedState(::handleWheel)

            val okPress = remember { OkPress() }
            var okLongJob by remember { mutableStateOf<Job?>(null) }
            var okReleaseJob by remember { mutableStateOf<Job?>(null) }
            fun okHoldContext(): OkPressContext? {
                if (showExitConfirmation || captureButton != null || navigator.isVisible || showMenu) return null
                val pick = quickPick
                if (pick != null) {
                    if (pick.onLongSelect == null) return null
                    return OkPressContext("quick-pick", pick.tag ?: pick.title, pick.selected)
                }
                if (showChannelList) {
                    val channel = displayedChannels().getOrNull(channelListSelected) ?: return null
                    if (channel.ref.startsWith(REC_PREFIX) || isRecordingsBouquet(selectedBouquet?.ref)) return null
                    return OkPressContext("channel:${selectedBouquet?.ref.orEmpty()}", channel.ref, channelListSelected)
                }
                return if (numberBuffer.isEmpty()) OkPressContext("playback") else null
            }
            fun okReleased() {
                okReleaseJob?.cancel()
                okLongJob?.cancel()
                if (!isForegroundApplication() || !belongsToApplication(
                        KeyboardFocusManager.getCurrentKeyboardFocusManager().focusedWindow, desktopWindow,
                    )
                ) {
                    okPress.cancel()
                    return
                }
                if (okPress.up(okHoldContext())) {
                    lastVirtualKey = null
                    handleVirtualKey(VirtualRemoteKey.OK)
                }
            }
            fun longOkForContext(context: OkPressContext) {
                when {
                    context.surface == "quick-pick" -> quickPick?.let { it.onLongSelect?.invoke(it.selected) }
                    context.surface.startsWith("channel:") -> {
                        val channel = displayedChannels().getOrNull(channelListSelected) ?: return
                        val entry = historySection?.takeIf { it == HistorySections.HISTORY }
                            ?.let { historyEntriesByKey[serviceKey(channel.ref)] }
                        showListChannelEvent(
                            channel,
                            onBack = entry?.let { { openHistory(it.ref) } },
                            onPlay = entry?.let { { onHistoryPlay?.invoke(channel) } },
                            historyBouquet = entry?.bouquet,
                            isStillRelevant = { okHoldContext() == context },
                        )
                    }
                    else -> longOk()
                }
            }
            /**
             * OK wciśnięte: false = obsłużyć zwykle (od razu). [autoReleaseMs] > 0 dla źródeł bez zdarzenia puszczenia
             * (WinLIRC podaje tylko powtórzenia) — brak kolejnego powtórzenia w tym czasie oznacza puszczenie.
             */
            fun okPressed(autoReleaseMs: Long = 0): Boolean {
                val context = okHoldContext()
                if (!okPress.isDown && context == null) return false
                if (okPress.down(System.currentTimeMillis(), context)) {
                    okLongJob?.cancel()
                    okLongJob = scope.launch {
                        delay(OK_LONG_MS)
                        val currentContext = okHoldContext()
                        if (isForegroundApplication() && belongsToApplication(
                                KeyboardFocusManager.getCurrentKeyboardFocusManager().focusedWindow, desktopWindow,
                            ) && currentContext != null && okPress.longDue(System.currentTimeMillis(), currentContext)
                        ) {
                            longOkForContext(currentContext)
                        }
                    }
                }
                if (autoReleaseMs > 0) {
                    okReleaseJob?.cancel()
                    okReleaseJob = scope.launch {
                        delay(autoReleaseMs)
                        okReleased()
                    }
                }
                return true
            }

            fun handleLegacyKey(keyCode: Int): Boolean = when (bindings[keyCode]) {
                RemoteAction.TIMESHIFT -> {
                    togglePlaybackPause()
                    true
                }
                RemoteAction.TS_REWIND -> {
                    if (playingRecording != null) seekRecording(-config.tsStepSec * 1000L)
                    else timeshiftSeekBy(-config.tsStepSec * 1000L)
                    true
                }
                RemoteAction.TS_FORWARD -> {
                    if (playingRecording != null) seekRecording(config.tsStepSec * 1000L)
                    else timeshiftSeekBy(config.tsStepSec * 1000L)
                    true
                }
                RemoteAction.TS_LIVE -> {
                    if (playingRecording != null) stopRecordingToList() else timeshiftGoLive()
                    true
                }
                RemoteAction.CHANNEL_UP -> { zap(true); true }
                RemoteAction.CHANNEL_DOWN -> { zap(false); true }
                RemoteAction.CHANNEL_LIST -> { openChannelList(); true }
                RemoteAction.CHANNEL_BANNER -> { runNavAction(NavAction.CHANNEL_BANNER); true }
                RemoteAction.MENU -> { openMenu(); true }
                RemoteAction.SETTINGS -> { openSettings(); true }
                RemoteAction.RECALL -> { recall(); true }
                RemoteAction.EPG_EVENT -> { runNavAction(NavAction.EPG_EVENT); true }
                RemoteAction.EPG_CHANNEL -> { runNavAction(NavAction.EPG_CHANNEL); true }
                RemoteAction.MULTI_EPG -> { runNavAction(NavAction.MULTI_EPG); true }
                RemoteAction.EPG_SEARCH -> { runNavAction(NavAction.EPG_SEARCH); true }
                RemoteAction.AUDIO -> { runNavAction(NavAction.AUDIO); true }
                RemoteAction.STATS -> {
                    saveConfig(config.copy(showStats = !config.showStats))
                    true
                }
                RemoteAction.NONE, null -> false
                else -> {
                    status = "${bindings[keyCode]?.label} nie jest jeszcze dostępne w wersji Windows."
                    true
                }
            }

            val sessionToClose = vlcSession
            DisposableEffect(sessionToClose) {
                onDispose { sessionToClose?.close() }
            }
            val timeshiftToClose = timeshift
            val currentTimeshift = rememberUpdatedState(timeshiftToClose)
            DisposableEffect(Unit) {
                onDispose {
                    val backgrounds = backgroundBuffers.drain()
                    backgrounds.forEach(::closePipPlayer)
                    val sessions = listOfNotNull(currentTimeshift.value) + backgrounds.map { it.session }
                    sessions.forEach { session ->
                        runCatching { session.close() }.onFailure { AppLog.i("timeshift: błąd zamykania (${it.message})") }
                    }
                    val pending = synchronized(closingBuffers) { closingBuffers.toList() }
                    pending.forEach { it.join() }
                }
            }
            LaunchedEffect(Unit) {
                if (config.tsMin <= 0) TimeshiftBuffer.cleanupAsync(TimeshiftBuffer.dirFor(config))
            }

            DisposableEffect(desktopWindow) {
                val heldKeys = mutableSetOf<Int>()
                val dispatcher = java.awt.KeyEventDispatcher { event ->
                    val focusedWindow = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusedWindow
                    if (event.id == KeyEvent.KEY_RELEASED) heldKeys.remove(event.keyCode)
                    if (captureActivation && isForegroundApplication() && belongsToApplication(focusedWindow, desktopWindow)) {
                        return@KeyEventDispatcher true
                    }
                    if (event.id == KeyEvent.KEY_RELEASED && okPress.isDown &&
                        UniversalRemoteMap.findKey(universalBindings, UniversalRemoteMap.keyId(event.keyCode)) == VirtualRemoteKey.OK
                    ) {
                        okReleased()
                        return@KeyEventDispatcher true
                    }
                    if (!belongsToApplication(focusedWindow, desktopWindow) ||
                        !isForegroundApplication() ||
                        event.id != KeyEvent.KEY_PRESSED ||
                        event.keyCode == KeyEvent.VK_UNDEFINED ||
                        !unmodifiedShortcut(event.modifiersEx)
                    ) {
                        return@KeyEventDispatcher false
                    }
                    val held = !heldKeys.add(event.keyCode)
                    inputMode.onKey()
                    val physicalId = UniversalRemoteMap.keyId(event.keyCode)
                    val virtualKey = UniversalRemoteMap.findKey(universalBindings, physicalId)
                    when {
                        showExitConfirmation -> {
                            val key = when (event.keyCode) {
                                KeyEvent.VK_ENTER -> VirtualRemoteKey.OK
                                KeyEvent.VK_ESCAPE -> VirtualRemoteKey.BACK
                                else -> virtualKey
                            }
                            handleExitConfirmation(key)
                            true
                        }
                        captureButton != null -> {
                            val button = captureButton ?: return@KeyEventDispatcher false
                            savePhysicalBinding(button, physicalId, RemoteKeyMap.keyName(event.keyCode))
                            true
                        }
                        // Edytor: strzałki i OK sterują klawiaturą ekranową, resztę znaków wpisuje pole tekstowe.
                        navigator.editor != null -> virtualKey in editorNavKeys && handleVirtualKey(virtualKey!!)
                        event.keyCode == KeyEvent.VK_F11 -> {
                            toggleFullscreen()
                            true
                        }
                        isRemoteTestOpen() && navigator.choice == null -> {
                            recordTest("Klawiatura", RemoteKeyMap.keyName(event.keyCode), virtualKey)
                            if (virtualKey == VirtualRemoteKey.BACK) handleVirtualKey(VirtualRemoteKey.BACK)
                            true
                        }
                        virtualKey == VirtualRemoteKey.OK && okPressed() -> true
                        else -> {
                            if (virtualKey != null) remoteDiagnostics.log { "source=keyboard key=$virtualKey" }
                            val handled = virtualKey != null && handleVirtualKey(virtualKey, held)
                            handled || !navigator.isVisible && !showMenu && !showChannelList && quickPick == null &&
                                handleLegacyKey(event.keyCode)
                        }
                    }
                }
                val manager = KeyboardFocusManager.getCurrentKeyboardFocusManager()
                manager.addKeyEventDispatcher(dispatcher)
                val focusListener = java.beans.PropertyChangeListener {
                    if (!belongsToApplication(manager.focusedWindow, desktopWindow)) {
                        heldKeys.clear()
                        okReleaseJob?.cancel()
                        okLongJob?.cancel()
                        okPress.cancel()
                    }
                }
                manager.addPropertyChangeListener("focusedWindow", focusListener)
                onDispose {
                    manager.removeKeyEventDispatcher(dispatcher)
                    manager.removePropertyChangeListener("focusedWindow", focusListener)
                }
            }

            DisposableEffect(desktopWindow) {
                val heldHidKeys = mutableSetOf<String>()
                val appCommandInterceptor = try {
                    if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
                        AppCommandInterceptor(
                            desktopWindow,
                            shouldIntercept = { value ->
                                shouldInterceptAppCommand(
                                    value, volumeHidCommands.get(), isForegroundApplication(),
                                    captureActive.get(), suppressBrowserKeys.get(),
                                )
                            },
                            onError = { message ->
                                EventQueue.invokeLater {
                                    remoteDiagnostics.log { "error=$message" }
                                    hidDiagnostic = message
                                    status = message
                                }
                            },
                            onObserved = { value, intercepted ->
                                if (remoteDiagnostics.enabled) {
                                    EventQueue.invokeLater {
                                        remoteDiagnostics.log {
                                            "source=appcommand command=${(value ushr 16) and 0x0fff} " +
                                                "device=${(value ushr 16) and 0xf000} intercepted=$intercepted"
                                        }
                                    }
                                }
                            },
                        )
                    } else null
                } catch (e: Exception) {
                    val message = "Przechwytywanie głośności Windows niedostępne: ${e.message ?: e.javaClass.simpleName}"
                    AppLog.i(message)
                    hidDiagnostic = message
                    status = message
                    null
                }
                val rawInput = if (!System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) null else try {
                    RawHidInput(
                        isApplicationFocused = {
                            belongsToApplication(
                                KeyboardFocusManager.getCurrentKeyboardFocusManager().focusedWindow,
                                desktopWindow,
                            )
                        },
                        onKey = { physicalId, label ->
                            val receivedAt = System.nanoTime()
                            EventQueue.invokeLater {
                                val queueMs = (System.nanoTime() - receivedAt) / 1_000_000
                                if (!isForegroundApplication() || !belongsToApplication(
                                        KeyboardFocusManager.getCurrentKeyboardFocusManager().focusedWindow,
                                        desktopWindow,
                                    )
                                ) {
                                    remoteDiagnostics.log { "source=hid $label queueMs=$queueMs ignored=focus" }
                                    return@invokeLater
                                }
                                val held = !heldHidKeys.add(physicalId)
                                inputMode.onKey()
                                val button = captureButton
                                if (button != null) {
                                    remoteDiagnostics.log { "source=hid $label queueMs=$queueMs capture=$button" }
                                    savePhysicalBinding(button, physicalId, label)
                                } else {
                                    val key = UniversalRemoteMap.findKey(universalBindings, physicalId)
                                    remoteDiagnostics.log { "source=hid $label queueMs=$queueMs mapped=${key ?: "none"}" }
                                    if (isRemoteTestOpen() && navigator.choice == null) {
                                        recordTest("Pilot HID", UniversalRemoteMap.label(physicalId), key)
                                        if (key == VirtualRemoteKey.BACK) handleVirtualKey(key)
                                    } else if (key != VirtualRemoteKey.OK || !okPressed()) {
                                        key?.let { handleVirtualKey(it, held) }
                                    }
                                }
                            }
                        },
                        onRelease = { physicalId ->
                            EventQueue.invokeLater {
                                heldHidKeys.remove(physicalId)
                                if (okPress.isDown &&
                                    UniversalRemoteMap.findKey(universalBindings, physicalId) == VirtualRemoteKey.OK
                                ) okReleased()
                            }
                        },
                        onError = { message ->
                            EventQueue.invokeLater {
                                remoteDiagnostics.log { "error=$message" }
                                hidDiagnostic = message
                                status = message
                            }
                        },
                        onDiagnostic = hidDiagnosticDispatcher::submit,
                        suppressBrowserKeys = { !captureActivationInput.get() && suppressBrowserKeys.get() },
                        // „Aktywuj okno” działa globalnie tylko w tle; na wierzchu klawisz ma zwykłe znaczenie.
                        isPowerKey = {
                            !captureActivationInput.get() && UniversalRemoteMap.isPowerOrActivationKey(
                                it, isForegroundApplication(), globalPowerKeys.get(), globalActivateKeys.get(),
                                activateAnyKey.get(), configuredHidDevices.get(),
                            )
                        },
                        onPower = { id -> if (id in globalPowerKeys.get()) currentRequestPower.value() else requestActivate() },
                        interceptKey = intercept@{ physicalId, down ->
                            if (captureActivationInput.get()) return@intercept false
                            val volumeKey = physicalId in setOf("K:173", "K:174", "K:175")
                            val swallow = (captureActive.get() && volumeKey) || physicalId in volumeKeyIds.get()
                            if (!swallow) return@intercept false
                            if (down) EventQueue.invokeLater {
                                if (!isForegroundApplication() || !belongsToApplication(
                                        KeyboardFocusManager.getCurrentKeyboardFocusManager().focusedWindow, desktopWindow,
                                    )
                                ) return@invokeLater
                                inputMode.onKey()
                                val label = UniversalRemoteMap.label(physicalId)
                                val key = UniversalRemoteMap.findKey(universalBindings, physicalId)
                                val button = captureButton
                                remoteDiagnostics.log { "source=hook $label mapped=${key ?: "none"}" }
                                when {
                                    showExitConfirmation -> Unit
                                    button != null -> savePhysicalBinding(button, physicalId, label)
                                    isRemoteTestOpen() && navigator.choice == null -> recordTest("Klawiatura", label, key)
                                    key != null -> handleVirtualKey(key)
                                }
                            }
                            true
                        },
                        systemKeyMode = { if (captureActivationInput.get()) "off" else systemKeysMode.get() },
                        onActivationInput = { keyboard, code, down ->
                            val capturing = captureActivationInput.get() && isForegroundApplication()
                            val chord = activationTracker.update(keyboard, code, down, capturing)
                            if (chord != null && capturing && captureActivationInput.compareAndSet(true, false)) {
                                EventQueue.invokeLater {
                                    if (captureActivation) {
                                        captureActivation = false
                                        if (!ActivationKeys.valid(chord)) {
                                            status = "Nieprawidłowa kombinacja aktywacji okna (maksymalnie 8 przycisków)."
                                        } else {
                                            choose("Aktywacja okna: ${ActivationKeys.label(chord)}",
                                                listOf("Zapisz", "Anuluj"), 1) { selection ->
                                                if (selection == 0) {
                                                    val updated = activationBindings.get() + setOf(chord)
                                                    activationBindings.set(updated)
                                                    saveConfig(config.copy(activationKeys = ActivationKeys.encode(updated)),
                                                        "Aktywacja okna: ${ActivationKeys.label(chord)}.")
                                                }
                                            }
                                        }
                                    }
                                }
                            } else if (shouldActivateFromInput(
                                    chord, activationBindings.get(), isForegroundApplication(),
                                    captureActivationInput.get() || capturing,
                                )
                            ) requestActivate()
                        },
                        onSystemKey = { physicalId ->
                            EventQueue.invokeLater {
                                if (!isForegroundApplication() || !belongsToApplication(
                                        KeyboardFocusManager.getCurrentKeyboardFocusManager().focusedWindow, desktopWindow,
                                    )
                                ) return@invokeLater
                                inputMode.onKey()
                                val label = UniversalRemoteMap.label(physicalId)
                                val key = UniversalRemoteMap.findKey(universalBindings, physicalId)
                                val button = captureButton
                                remoteDiagnostics.log { "source=hook-system $label mapped=${key ?: "none"}" }
                                when {
                                    showExitConfirmation -> Unit
                                    button != null -> savePhysicalBinding(button, physicalId, label)
                                    isRemoteTestOpen() && navigator.choice == null -> recordTest("Klawisz systemowy", label, key)
                                    key != null -> handleVirtualKey(key)
                                    else -> status = "Klawisz $label przejęty przez E2Stream — przypisz go w Ustawienia → Pilot → Klawisze pilota."
                                }
                            }
                        },
                    )
                } catch (e: Exception) {
                    status = "Obsługa pilota HID niedostępna: ${e.message ?: e.javaClass.simpleName}"
                    remoteDiagnostics.log { "error=$status" }
                    hidDiagnostic = status
                    null
                }
                onDispose {
                    appCommandInterceptor?.close()
                    rawInput?.close()
                }
            }

            DisposableEffect(config.lircEnabled, config.lircHost, config.lircPort) {
                if (!config.lircEnabled) {
                    lircState = "wyłączony"
                    return@DisposableEffect onDispose { }
                }
                val repeatable = setOf(
                    VirtualRemoteKey.UP, VirtualRemoteKey.DOWN, VirtualRemoteKey.LEFT, VirtualRemoteKey.RIGHT,
                    VirtualRemoteKey.CHANNEL_UP, VirtualRemoteKey.CHANNEL_DOWN,
                    VirtualRemoteKey.VOLUME_UP, VirtualRemoteKey.VOLUME_DOWN,
                )
                val client = LircClient(
                    host = config.lircHost,
                    port = config.lircPort,
                    onEvent = lirc@{ event ->
                        val id = event.physicalId
                        // Power działa globalnie — także gdy E2Stream nie jest w pierwszym planie.
                        if (event.repeat == 0 && id in globalPowerKeys.get()) {
                            remoteDiagnostics.log { "source=lirc $id power" }
                            currentRequestPower.value()
                            return@lirc
                        }
                        if (event.repeat == 0 && !isForegroundApplication() && activatesFromBackground(id)) {
                            remoteDiagnostics.log { "source=lirc $id activate" }
                            requestActivate()
                            return@lirc
                        }
                        EventQueue.invokeLater {
                            val label = UniversalRemoteMap.label(id)
                            if (!isForegroundApplication() || !belongsToApplication(
                                    KeyboardFocusManager.getCurrentKeyboardFocusManager().focusedWindow,
                                    desktopWindow,
                                )
                            ) {
                                remoteDiagnostics.log { "source=lirc $label ignored=focus" }
                                return@invokeLater
                            }
                            inputMode.onKey()
                            val button = captureButton
                            val key = UniversalRemoteMap.findKey(universalBindings, id)
                            remoteDiagnostics.log { "source=lirc $label repeat=${event.repeat} mapped=${key ?: "none"}" }
                            when {
                                button != null -> if (event.repeat == 0) savePhysicalBinding(button, id, label)
                                isRemoteTestOpen() && navigator.choice == null -> if (event.repeat == 0) {
                                    recordTest("Pilot IR (LIRC)", label, key)
                                    if (key == VirtualRemoteKey.BACK) handleVirtualKey(key)
                                }
                                key == null -> Unit
                                key == VirtualRemoteKey.OK && okPressed(autoReleaseMs = 350) -> Unit
                                event.repeat == 0 || (event.repeat >= 3 && key in repeatable) -> handleVirtualKey(key, event.repeat > 0)
                            }
                        }
                    },
                    onState = { state -> EventQueue.invokeLater { lircState = state } },
                )
                onDispose { client.close() }
            }

            // ---------- Okna ----------

            CompositionLocalProvider(
                LocalBackButtonVisible provides (config.backButtonMode == BackButtonMode.ALWAYS || inputMode.mouseActive),
            ) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        if (event.type == androidx.compose.ui.input.pointer.PointerEventType.Scroll) {
                            val amount = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                            if (currentWheelHandler.value(amount)) event.changes.forEach { it.consume() }
                        }
                    }
                }
            }) {
            val session = vlcSession
            val channel = playingChannel
            val playbackBar = playbackBarFor(
                visible = playbackBarVisible,
                tick = playbackTick,
                session = session,
                recording = playingRecording,
                timeshift = timeshift,
                pendingTarget = tsPendingTarget,
                channelName = channel?.name,
                config = config,
                programmes = recordingProgrammes,
                pendingRecordingTarget = recPendingTarget,
            )
            PlaybackHost(
                settingsVisible = navigator.isVisible,
                player = {
                    PlayerPage(
                        channel = channel,
                        session = session,
                        event = bannerNowNext.first ?: channel?.let { nowEvents[serviceKey(it.ref)] },
                        next = bannerNowNext.second,
                        owner = desktopWindow,
                        barsHidden = navigator.isVisible,
                        status = epgError ?: status,
                        bannerVisible = bannerVisible,
                        bannerFontScale = config.uiBannerFont / 100f,
                        onShowBanner = { bannerGeneration++ },
                        controlsVisible = navigation.controlsVisible,
                        onToggleControls = navigation::toggleControls,
                        videoScaleMode = config.videoScaleMode,
                        windowMode = windowMode,
                        onWindowMode = ::pickWindowMode,
                        volumeLabel = if (config.appMuted) "Wyciszone" else "Głośność ${config.appVolume}%",
                        onVolume = ::changeVolume,
                        onMute = ::toggleMute,
                        onAudio = ::showAudioPick,
                        onScaleMenu = ::pickVideoScale,
                        onChannels = ::openChannelList,
                        onMenu = ::openMenu,
                        onBack = { stopPlayback("Odtwarzanie zatrzymane.") },
                        playback = playbackBar,
                        recordingLabel = playingChannel?.takeIf { playingRecording == null }
                            ?.let { activeRecordings[serviceKey(it.ref)]?.title },
                        showRecordingIndicator = config.showRecordingIndicator,
                        pipWindows = pipWindows.mapNotNull { background ->
                            background.pip?.let { PipSurface(background.channel.name, it) }
                        },
                        pipPosition = config.pipPos,
                        pipWidthPercent = config.pipWidthPercent,
                        onPipClick = ::openPipMenu,
                        seekPreview = seekPreviewPlayer.takeIf { seekPreviewReady },
                        seekPreviewLabel = seekPreviewLabel,
                        bufferInfo = {
                            val backgrounds = backgroundBuffers.snapshot()
                            val ts = timeshift?.takeIf { playingRecording == null }
                            val behind = ts?.let {
                                val now = monotonicMs()
                                val shown = vlcSession?.let { session -> runCatching { it.shownWall(session.time()) }.getOrNull() } ?: now
                                (now - shown).coerceAtLeast(0)
                            } ?: 0L
                            if (playingRecording == null) bufferBannerText(
                                ts?.buffer?.spanMs(), behind, backgrounds.size, config.bgCount,
                                backgrounds.count { it.first in activeRecordings },
                            ) else null
                        },
                        onTogglePause = ::togglePlaybackPause,
                        onSeek = when {
                            playingRecording != null -> { forward -> seekRecording(if (forward) 30_000 else -10_000) }
                            timeshift != null -> { forward ->
                                timeshiftSeekBy((if (forward) 1 else -1) * config.tsStepSec * 1000L)
                            }
                            else -> null
                        },
                        onLive = if (timeshift != null) ::timeshiftGoLive else null,
                        picon = channel?.let { piconVersion; Picons.image(it) },
                        piconStyle = piconStyle(config),
                        bannerIconScale = config.uiBannerIcon / 100f,
                        showStats = config.showStats,
                        statusSeconds = config.infoDialogSec,
                        showStatusMessages = !config.hideInfoDialogs,
                    )
                },
                settings = {
                    SettingsWindow(
                        navigator = navigator,
                        items = settingsItems(navigator.screen),
                        colors = colorScheme,
                        status = status,
                        captureLabel = captureButton?.label ?: if (captureActivation) "aktywacja okna" else null,
                        captureMouse = captureActivation,
                        onCancelCapture = {
                            captureButton = null
                            captureActivation = false
                            captureActivationInput.set(false)
                            activationTracker.resetCapture()
                            status = "Przypisywanie anulowane."
                        },
                        onWindow = { settingsWindow = it },
                        testContent = { RemoteTestPanel(testEvents, "$hidDiagnostic\nPilot IR (WinLIRC/LIRC): $lircState") },
                    )
                },
            )
            if (showChannelList && !navigator.isVisible) {
                ChannelListDialog(
                    bouquet = selectedBouquet,
                    bouquets = listBouquets(),
                    channels = displayedChannels(),
                    selected = channelListSelected,
                    nowEvents = displayedNowEvents(),
                    busy = busy,
                    fontScale = config.uiListFont / 100f,
                    onClose = {
                        pipPicking = false
                        showChannelList = false
                        historySection = null
                        onHistoryPlay = null
                        historyLoadGeneration++
                        bouquetLoadGeneration++
                        busy = false
                    },
                    onSelectedChange = { channelListSelected = it },
                    onBouquetSelected = ::selectBouquet,
                    onPlay = ::activateListRow,
                    onLongSelect = if (historySection == HistorySections.HISTORY) {
                        { channel ->
                            val entry = historyEntriesByKey[serviceKey(channel.ref)]
                            if (entry != null) {
                                showListChannelEvent(
                                    channel,
                                    onBack = { openHistory(entry.ref) },
                                    onPlay = { onHistoryPlay?.invoke(channel) },
                                    historyBouquet = entry.bouquet,
                                    isStillRelevant = {
                                        showChannelList && historySection == HistorySections.HISTORY &&
                                            displayedChannels().getOrNull(channelListSelected)?.ref == channel.ref
                                    },
                                )
                            }
                        }
                    } else null,
                    rowSubtitles = if (historySection == HistorySections.HISTORY) historySubtitles else emptyMap(),
                    piconFor = { piconVersion; Picons.image(it) },
                    piconStyle = piconStyle(config),
                    iconScale = config.uiListIcon / 100f,
                    recordings = if (isRecordingsBouquet(selectedBouquet?.ref)) recRows else emptyMap(),
                    buffered = bufferedChannelKeys(),
                    recordingChannels = activeRecordings.keys,
                    pipChannels = pipChannelNumbers(),
                    blockedChannels = blockedKeys(),
                    sectionName = historySection?.let(HistorySections::label),
                    onSectionStep = historySection?.let { section ->
                        { direction -> openHistorySection(HistorySections.next(config.historySectionsOrder, config.historySectionsHidden, section, direction)) }
                    },
                    pickingPip = pipPicking,
                )
            }
            if (showMenu && !navigator.isVisible) {
                MenuDialog(
                    items = navigation.menuItems,
                    selected = navigation.menuSelected,
                    colors = colorScheme,
                    onClose = { showMenu = false },
                    onSelect = { item ->
                        showMenu = false
                        runMenuItem(item)
                    },
                )
                LaunchedEffect(navigation.menuSelected) {
                    if (config.actionDialogSec <= 0) return@LaunchedEffect
                    delay(config.actionDialogSec * 1000L)
                    showMenu = false
                }
            }
            quickPick?.takeIf { !navigator.isVisible && !showMenu }?.let { pick ->
                key(pick.tag ?: pick.title, pick.options.size, pick.headers.size) {
                    QuickPickDialog(
                        pick = pick,
                        colors = colorScheme,
                        piconVersion = piconVersion,
                        onClose = {
                            quickPick = null
                            pick.onBack?.invoke()
                        },
                        onSelect = { index ->
                            if (!pick.keepOpen) quickPick = null
                            pick.onSelect(index)
                        },
                    )
                }
                LaunchedEffect(pick) {
                    val seconds = pick.timeoutSec ?: if (pick.autoClose) config.actionDialogSec else 0
                    if (seconds <= 0) return@LaunchedEffect
                    delay(seconds * 1000L)
                    if (quickPick === pick) quickPick = null
                }
            }
            if (volumeOsdGeneration > 0) {
                LaunchedEffect(volumeOsdGeneration) {
                    volumeOsdVisible = true
                    delay(2_000)
                    volumeOsdVisible = false
                }
            }
            if (volumeOsdVisible && !navigator.isVisible) {
                VolumeOsd(
                    volume = config.appVolume,
                    muted = config.appMuted,
                    owner = desktopWindow,
                    colors = colorScheme,
                )
            }
            if (showExitConfirmation) {
                LaunchedEffect(Unit) {
                    if (config.confirmDialogSec <= 0) return@LaunchedEffect
                    delay(config.confirmDialogSec * 1000L)
                    cancelExitConfirmation()
                }
                InWindowDialog(width = 440.dp, height = 220.dp, onDismiss = ::cancelExitConfirmation) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = colorScheme.surface,
                        contentColor = colorScheme.onSurface,
                    ) {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(24.dp),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Wyłączyć E2Stream?", style = MaterialTheme.typography.titleLarge)
                            Text("Odtwarzanie zostanie zatrzymane.")
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Button(onClick = ::exitApplication) { Text("OK — wyłącz") }
                                OutlinedButton(onClick = ::cancelExitConfirmation) { Text("Wróć — anuluj") }
                            }
                        }
                    }
                }
            }
            }
            }
        }
    }
    }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun MenuDialog(
    items: List<DesktopMenuItem>,
    selected: Int,
    colors: androidx.compose.material3.ColorScheme,
    onClose: () -> Unit,
    onSelect: (DesktopMenuItem) -> Unit,
) {
    InWindowDialog(width = 460.dp, height = menuDialogHeightDp(items.size).dp, onDismiss = onClose) {
        MaterialTheme(colorScheme = colors) {
            Surface(Modifier.fillMaxSize(), color = colors.surface, contentColor = colors.onSurface) {
                Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("Menu"), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = colors.primary)
                        BackButton(onClick = onClose)
                    }
                    Column(
                        Modifier.fillMaxWidth().weight(1f).verticalScroll(androidx.compose.foundation.rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items.forEachIndexed { index, item ->
                            val isSelected = index == selected
                            val bringIntoView = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
                            LaunchedEffect(isSelected) {
                                if (isSelected) bringIntoView.bringIntoView()
                            }
                            Text(
                                tr(item.label),
                                modifier = Modifier.fillMaxWidth().bringIntoViewRequester(bringIntoView)
                                    .background(if (isSelected) colors.primaryContainer else Color.Transparent, RoundedCornerShape(10.dp))
                                    .clickable { onSelect(item) }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                color = if (isSelected) colors.onPrimaryContainer else colors.onSurface,
                                fontSize = 20.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun belongsToApplication(window: AwtWindow?, mainWindow: AwtWindow): Boolean {
    var current = window
    while (current != null) {
        if (current === mainWindow) return true
        current = current.owner
    }
    return false
}

/** Trwające nagranie z bufora timeshiftu (do wskaźnika ● REC i zatrzymania). */
internal data class ActiveRecording(
    val dir: java.io.File,
    val title: String,
    val channel: Channel,
    val kind: String,
    val session: TimeshiftSession,
    val budgetBytes: Long,
)
internal data class BackgroundTimeshift(val channel: Channel, val session: TimeshiftSession, var pip: VlcSession? = null)
