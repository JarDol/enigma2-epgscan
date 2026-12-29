package pl.jardol.e2stream.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.SwingUtilities
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val clockFormat = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

private fun time(seconds: Long): String = clockFormat.format(Instant.ofEpochSecond(seconds))

internal data class PipSurface(val channel: String, val session: VlcSession)

internal fun pipPlacement(position: Int, index: Int): Pair<Alignment, Int> = when (position) {
    0 -> when (index) { 0 -> Alignment.TopEnd to 0; 1 -> Alignment.TopStart to 0; else -> Alignment.TopEnd to 1 }
    1 -> when (index) { 0 -> Alignment.BottomEnd to 0; 1 -> Alignment.BottomStart to 0; else -> Alignment.BottomEnd to -1 }
    2 -> when (index) { 0 -> Alignment.TopEnd to 0; 1 -> Alignment.BottomEnd to 0; else -> Alignment.CenterEnd to 0 }
    3 -> when (index) { 0 -> Alignment.TopStart to 0; 1 -> Alignment.BottomStart to 0; else -> Alignment.CenterStart to 0 }
    4 -> Alignment.TopStart to index
    6 -> Alignment.BottomStart to -index
    7 -> Alignment.BottomEnd to -index
    else -> Alignment.TopEnd to index
}

internal fun pipWindowWidth(maxWidth: Dp, maxHeight: Dp, percent: Int, position: Int, windows: Int): Dp {
    val count = windows.coerceIn(1, 3)
    val rows = if (position in 0..1) if (count < 3) 1 else 2 else count
    val maxRowWidth = if (position in 0..1 && count > 1) maxWidth / 2 - 32.dp else maxWidth - 32.dp
    return minOf(maxWidth * (percent.coerceIn(20, 50) / 100f), maxRowWidth, (maxHeight / rows - 32.dp) * (16f / 9f))
        .coerceAtLeast(1.dp)
}

internal fun bouquetOffset(bouquets: List<Bouquet>, current: Bouquet?, offset: Int): Bouquet? {
    if (bouquets.isEmpty() || offset == 0) return null
    val currentIndex = bouquets.indexOfFirst { it.ref == current?.ref }
    if (currentIndex < 0) return null
    return bouquets[(currentIndex + offset).mod(bouquets.size)]
}

internal fun channelListBouquet(
    selected: Bouquet?,
    television: List<Bouquet>,
    playingBouquetRef: String?,
    lastBouquetRef: String,
): Bouquet? {
    if (selected == null || !isRecordingsBouquet(selected.ref)) return selected
    return television.firstOrNull { it.ref == playingBouquetRef }
        ?: television.firstOrNull { it.ref == lastBouquetRef }
        ?: television.firstOrNull()
}

@Composable
internal fun PlayerPage(
    channel: Channel?,
    session: VlcSession?,
    event: NowEvent?,
    status: String,
    bannerVisible: Boolean,
    bannerFontScale: Float,
    onShowBanner: () -> Unit,
    controlsVisible: Boolean,
    onToggleControls: () -> Unit,
    videoScaleMode: VideoScaleMode,
    windowMode: WindowMode,
    onWindowMode: () -> Unit,
    onScaleMenu: () -> Unit,
    onChannels: () -> Unit,
    onMenu: () -> Unit,
    onBack: () -> Unit,
    picon: ImageBitmap? = null,
    piconStyle: PiconStyle = PiconStyle.OFF,
    bannerIconScale: Float = 1f,
    showStats: Boolean = false,
    playback: PlaybackBar? = null,
    onTogglePause: () -> Unit = { session?.togglePause() },
    onSeek: ((forward: Boolean) -> Unit)? = null,
    onLive: (() -> Unit)? = null,
    statusSeconds: Int = 7,
    showStatusMessages: Boolean = true,
    volumeLabel: String = "",
    onVolume: (Int) -> Unit = {},
    onMute: () -> Unit = {},
    onAudio: () -> Unit = {},
    /** Następna audycja (pasek kanału jak w Androidzie). */
    next: NowEvent? = null,
    /** Okno główne — pasek jest wtedy osobnym oknem nad obrazem (obraz nie zmienia rozmiaru). */
    owner: java.awt.Window? = null,
    /** Ukryj paski (np. otwarte ustawienia). */
    barsHidden: Boolean = false,
    /** Trwające nagranie z timeshiftu — czerwony wskaźnik ● REC. */
    recordingLabel: String? = null,
    showRecordingIndicator: Boolean = true,
    /** Stan bufora na pasku kanału (np. „B 12:34”); null — bez bufora. */
    bufferInfo: (() -> String?)? = null,
    pipWindows: List<PipSurface> = emptyList(),
    pipPosition: Int = 5,
    pipWidthPercent: Int = 33,
    onPipClick: () -> Unit = {},
    seekPreview: VlcSession? = null,
    seekPreviewLabel: String = "",
) {
    var now by remember { mutableLongStateOf(Instant.now().epochSecond) }
    var statusVisible by remember { mutableStateOf(false) }
    val currentToggleControls by androidx.compose.runtime.rememberUpdatedState(onToggleControls)
    LaunchedEffect(Unit) {
        while (true) {
            now = Instant.now().epochSecond
            delay(30_000)
        }
    }
    LaunchedEffect(status, session, showStatusMessages) {
        statusVisible = session != null && showStatusMessages
        delay(statusSeconds.coerceAtLeast(1) * 1000L)
        statusVisible = false
    }
    var stats by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(showStats, session) {
        stats = null
        if (!showStats || session == null) return@LaunchedEffect
        var previous: PlaybackStats? = null
        while (true) {
            val current = runCatching { session.statistics() }.getOrNull()
            stats = current?.let { formatStats(it, previous) } ?: "Statystyki: brak danych z VLC"
            previous = current
            delay(1000)
        }
    }
    val currentEvent = event?.takeIf { it.begin <= now && now < it.end }
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    val secondary = colors.onSurfaceVariant
    Box(
        Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                        currentToggleControls()
                    }
                }
            }
        },
    ) {
        if (session != null) {
            VideoView(session, videoScaleMode, Modifier.fillMaxSize())
        }
        if (seekPreview != null && !barsHidden) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                VideoView(seekPreview, VideoScaleMode.FIT, Modifier.fillMaxSize())
                Text(
                    seekPreviewLabel,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 170.dp)
                        .background(Color.Black.copy(alpha = 0.7f))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    color = Color.White,
                )
            }
        }
        if (pipWindows.isNotEmpty()) BoxWithConstraints(Modifier.fillMaxSize()) {
            val width = pipWindowWidth(maxWidth, maxHeight, pipWidthPercent, pipPosition, pipWindows.size)
            val height = width * (9f / 16f)
            pipWindows.take(3).forEachIndexed { index, pip ->
                val (alignment, offset) = pipPlacement(pipPosition, index)
                Box(
                    Modifier.align(alignment).offset(y = (height + 32.dp) * offset).padding(16.dp).width(width).height(height)
                        .background(Color.Black).clickable { onPipClick() },
                ) {
                    VideoView(pip.session, VideoScaleMode.FIT, Modifier.fillMaxSize())
                    Text(
                        "${index + 1}  ${pip.channel}",
                        modifier = Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = 0.7f)).padding(4.dp),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (recordingLabel != null && showRecordingIndicator) {
            Text(
                "● REC",
                modifier = Modifier.align(Alignment.TopEnd).padding(24.dp)
                    .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                color = Color(0xFFE53935),
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        if (session == null) {
            Box(Modifier.fillMaxSize().padding(24.dp)) {
                Text(
                    "$status\nMenu: M / pilot · przyciski myszy: prawy przycisk",
                    color = Color.White,
                )
            }
        }
        if (!barsHidden && session != null && statusVisible) {
            Text(
                status,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 24.dp)
                    .fillMaxWidth(0.7f)
                    .background(colors.surface.copy(alpha = 0.92f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                color = colors.onSurface,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!barsHidden &&
            ((channel != null && bannerVisible) || controlsVisible || stats != null || playback != null)
        ) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.BottomCenter) {
            Column(
                modifier = Modifier.fillMaxWidth()
                    .background(colors.surface.copy(alpha = 0.92f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (playback != null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            playback.title,
                            modifier = Modifier.weight(1f),
                            color = accent,
                            fontSize = 20.sp * bannerFontScale,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(time(now), color = secondary, fontSize = 20.sp * bannerFontScale)
                    }
                    Text(playback.line, color = colors.onSurface, fontSize = 17.sp * bannerFontScale, maxLines = 1)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(playback.start, color = secondary, fontSize = 14.sp * bannerFontScale)
                        LinearProgressIndicator(
                            progress = { playback.progress },
                            modifier = Modifier.weight(1f).padding(top = 8.dp).height(6.dp),
                            color = accent,
                        )
                        Text(playback.end, color = secondary, fontSize = 14.sp * bannerFontScale)
                    }
                    Text(playback.hint, color = secondary, fontSize = 13.sp, maxLines = 1)
                }
                if (channel != null && bannerVisible && playback == null) {
                    ChannelBanner(
                        channel = channel,
                        current = currentEvent,
                        next = next?.takeIf { it.begin >= (currentEvent?.end ?: now) || it.begin > now },
                        now = now,
                        fontScale = bannerFontScale,
                        picon = picon,
                        piconStyle = piconStyle,
                        iconScale = bannerIconScale,
                        bufferInfo = bufferInfo,
                        recording = recordingLabel != null,
                    )
                }
                stats?.let { Text(it, color = secondary, fontSize = 13.sp, maxLines = 1) }
                if (controlsVisible) Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = onChannels) { Text("Lista kanałów") }
                    OutlinedButton(onClick = onShowBanner, enabled = channel != null) { Text("Pasek") }
                    OutlinedButton(onClick = onTogglePause, enabled = session != null) { Text("Pauza / Wznów") }
                    if (onSeek != null) {
                        OutlinedButton(onClick = { onSeek(false) }) { Text("◀◀") }
                        OutlinedButton(onClick = { onSeek(true) }) { Text("▶▶") }
                    }
                    if (onLive != null) OutlinedButton(onClick = onLive) { Text("Na żywo") }
                    // Lista trybów otwiera się w osobnym oknie — rozwijane menu Compose chowa się pod obrazem VLC.
                    OutlinedButton(onClick = onScaleMenu) { Text("Obraz: ${videoScaleMode.label}") }
                    OutlinedButton(onClick = onWindowMode) { Text(windowMode.label) }
                    OutlinedButton(onClick = { onVolume(-1) }) { Text("−") }
                    OutlinedButton(onClick = onMute) { Text(volumeLabel) }
                    OutlinedButton(onClick = { onVolume(1) }) { Text("+") }
                    OutlinedButton(onClick = onAudio, enabled = session != null) { Text("Audio") }
                    OutlinedButton(onClick = onMenu) { Text("Menu") }
                    OutlinedButton(onClick = onBack, enabled = session != null) { Text("Zatrzymaj") }
                }
            }
            }
        }
    }
}

private val bannerClockFormat = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")

internal fun bannerClock(): String = java.time.LocalTime.now().format(bannerClockFormat)

/**
 * Stan bufora na pasku kanału: „B 12:34” (długość bufora timeshiftu), przy oglądaniu z opóźnieniem „B 12:34 · −1:05”.
 */
internal fun bufferBannerText(
    spanMs: Long?, behindMs: Long, background: Int = 0, limit: Int = 0, backgroundRecordings: Int = 0,
): String? {
    val current = spanMs?.let {
        "B ${formatDuration(it)}" + if (behindMs >= 2000) " · −${formatDuration(behindMs)}" else ""
    }
    val others = if (limit > 0 && (background > 0 || current != null)) {
        "tło $background/$limit" + if (backgroundRecordings > 0) " (nagr. $backgroundRecordings)" else ""
    } else null
    return listOfNotNull(current, others).joinToString(" · ").ifEmpty { null }
}

/** Pasek kanału jak w Androidzie: ikona kanału z zegarem pod spodem, nazwa i stan bufora, bieżąca audycja z postępem i następna. */
@Composable
private fun ChannelBanner(
    channel: Channel,
    current: NowEvent?,
    next: NowEvent?,
    now: Long,
    fontScale: Float,
    picon: ImageBitmap?,
    piconStyle: PiconStyle,
    iconScale: Float,
    bufferInfo: (() -> String?)? = null,
    recording: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    val secondary = colors.onSurfaceVariant
    // Zegar hh:mm:ss i stan bufora odświeżane co sekundę (pasek nie zależy od odświeżania audycji).
    var clockText by remember { mutableStateOf(bannerClock()) }
    var buffer by remember { mutableStateOf(bufferInfo?.invoke()) }
    val currentInfo by rememberUpdatedState(bufferInfo)
    LaunchedEffect(Unit) {
        while (true) {
            clockText = bannerClock()
            buffer = currentInfo?.invoke()
            delay(1000 - System.currentTimeMillis() % 1000)
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (piconStyle != PiconStyle.OFF) {
                ChannelIcon(picon, piconStyle == PiconStyle.WITH_LOGO, 150.dp * iconScale, 90.dp * iconScale)
            }
            // Godzina pod logo: pogrubiona, wielkości tytułu audycji, kolor nazwy kanału.
            Text(clockText, color = accent, fontSize = 26.sp * fontScale, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${channel.number}   ${channel.name}",
                    modifier = Modifier.weight(1f),
                    color = accent,
                    fontSize = 22.sp * fontScale,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // W linii nazwy kanału — stan bufora (jak na Androidzie, wariant B), czerwone ● przy nagrywaniu.
                if (recording) Text("● ", color = Color(0xFFE53935), fontSize = 22.sp * fontScale, fontWeight = FontWeight.Bold)
                buffer?.let { Text(it, color = secondary, fontSize = 22.sp * fontScale, maxLines = 1) }
            }
            Text(
                current?.title ?: "Brak danych bieżącej audycji",
                color = colors.onSurface,
                fontSize = 26.sp * fontScale,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (current != null && current.end > current.begin) {
                val progress = ((now - current.begin).toFloat() / (current.end - current.begin)).coerceIn(0f, 1f)
                val left = ((current.end - now + 59) / 60).coerceAtLeast(0)
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(time(current.begin), color = secondary, fontSize = 18.sp * fontScale)
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.weight(1f).height(8.dp),
                        color = accent,
                    )
                    Text("${time(current.end)}   (−$left min)", color = secondary, fontSize = 18.sp * fontScale)
                }
            }
            if (next != null) {
                Text(
                    "Następnie  ${time(next.begin)}  ${next.title}",
                    modifier = Modifier.padding(top = 2.dp),
                    color = secondary,
                    fontSize = 18.sp * fontScale,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun ChannelListDialog(
    bouquet: Bouquet?,
    bouquets: List<Bouquet>,
    channels: List<Channel>,
    selected: Int,
    nowEvents: Map<String, NowEvent>,
    busy: Boolean,
    fontScale: Float,
    onClose: () -> Unit,
    onSelectedChange: (Int) -> Unit,
    onBouquetSelected: (Bouquet) -> Unit,
    onPlay: (Channel) -> Unit,
    piconFor: (Channel) -> ImageBitmap? = { null },
    piconStyle: PiconStyle = PiconStyle.OFF,
    iconScale: Float = 0.8f,
    recordings: Map<String, Recording> = emptyMap(),
    buffered: Set<String> = emptySet(),
    recordingChannels: Set<String> = emptySet(),
    pipChannels: Map<String, Int> = emptyMap(),
    blockedChannels: Set<String> = emptySet(),
    rowSubtitles: Map<String, String> = emptyMap(),
    onLongSelect: ((Channel) -> Unit)? = null,
    sectionName: String? = null,
    onSectionStep: ((Int) -> Unit)? = null,
    pickingPip: Boolean = false,
) {
    var now by remember { mutableLongStateOf(Instant.now().epochSecond) }
    val listState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    val secondary = colors.onSurfaceVariant
    var bouquetMenuExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            now = Instant.now().epochSecond
            delay(30_000)
        }
    }
    val listInfo = listState.layoutInfo
    var carousel by remember(bouquet?.ref, channels.size, recordings.isEmpty(), fontScale, iconScale, listInfo.viewportSize) { mutableStateOf(false) }
    LaunchedEffect(bouquet?.ref, channels, recordings.isEmpty(), listInfo.viewportSize, listInfo.totalItemsCount, listState.canScrollForward, listState.canScrollBackward) {
        if (!carousel && recordings.isEmpty() && listInfo.viewportSize.height > 0 && listInfo.visibleItemsInfo.isNotEmpty() &&
            listInfo.totalItemsCount == channels.size &&
            useCarousel(channels.size, listState.canScrollForward, listState.canScrollBackward)
        ) {
            carousel = true
        }
    }
    LaunchedEffect(selected, channels, carousel) {
        if (selected in channels.indices) {
            if (carousel) {
                val target = channels.size + selected
                listState.scrollToItem(target)
                val info = listState.layoutInfo
                info.visibleItemsInfo.firstOrNull { it.index == target }?.let {
                    listState.scrollBy((it.offset - info.viewportStartOffset - (info.viewportSize.height - it.size) / 2).toFloat())
                }
            } else listState.animateScrollToItem(selected)
        }
    }
    InWindowDialog(width = 950.dp, height = 700.dp, onDismiss = onClose) {
        LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
        MaterialTheme(colorScheme = colors) {
            Column(
                modifier = Modifier.fillMaxSize().background(colors.surface.copy(alpha = 0.92f)).focusRequester(focusRequester)
                    .focusable().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    sectionName ?: "${if (pickingPip) "PiP — " else ""}Bukiet: ${bouquet?.name ?: "Kanały"}",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.primary,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f, fill = false)) {
                        OutlinedButton(
                            onClick = { bouquetMenuExpanded = true },
                            enabled = sectionName == null && !busy && bouquets.size > 1,
                        ) {
                            Text(
                                sectionName?.let { "Sekcja: $it" } ?: "Bukiet: ${bouquet?.name ?: "Kanały"}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        DropdownMenu(expanded = bouquetMenuExpanded, onDismissRequest = { bouquetMenuExpanded = false }) {
                            bouquets.forEach { item ->
                                DropdownMenuItem(
                                    text = { Text(item.name) },
                                    onClick = {
                                        bouquetMenuExpanded = false
                                        onBouquetSelected(item)
                                    },
                                )
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = { if (onSectionStep != null) onSectionStep(-1) else bouquetOffset(bouquets, bouquet, -1)?.let(onBouquetSelected) },
                        enabled = !busy && (onSectionStep != null || bouquets.size > 1),
                    ) { Text(if (onSectionStep != null) "◀ Sekcja" else "◀ Bukiet") }
                    OutlinedButton(
                        onClick = { if (onSectionStep != null) onSectionStep(1) else bouquetOffset(bouquets, bouquet, 1)?.let(onBouquetSelected) },
                        enabled = !busy && (onSectionStep != null || bouquets.size > 1),
                    ) { Text(if (onSectionStep != null) "Sekcja ▶" else "Bukiet ▶") }
                    androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                    Text(
                        if (onSectionStep != null) "← → sekcja  •  ↑ ↓ pozycja"
                        else if (recordings.isEmpty()) "← → bukiet  •  ↑ ↓ kanał"
                        else "← → bukiet  •  ↑ ↓ nagranie",
                        modifier = Modifier.weight(1f),
                        color = secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    BackButton(onClick = onClose)
                }
                LazyColumn(Modifier.weight(3f), state = listState) {
                    items(if (carousel) channels.size * 3 else channels.size) { position ->
                        val index = if (carousel) position % channels.size else position
                        val channel = channels[index]
                        val recording = recordings[channel.ref]
                        val event = nowEvents[serviceKey(channel.ref)]?.takeIf { it.begin <= now && now < it.end }
                        val rowSubtitle = rowSubtitles[serviceKey(channel.ref)].orEmpty()
                        val isSelected = index == selected
                        val primaryText = if (isSelected) colors.onPrimaryContainer else colors.onSurface
                        val secondaryText = if (isSelected) colors.onPrimaryContainer else secondary
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .background(if (isSelected) colors.primaryContainer else Color.Transparent, RoundedCornerShape(6.dp))
                                .combinedClickable(
                                    onClick = {
                                        onSelectedChange(index)
                                        onPlay(channel)
                                    },
                                    onLongClick = onLongSelect?.let { { it(channel) } },
                                )
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (recording != null) {
                                Text(
                                    if (recording.isDir) "" else channel.number.toString(),
                                    modifier = Modifier.width(55.dp * fontScale),
                                    color = secondaryText,
                                    fontSize = 20.sp * fontScale,
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        if (recording.isDir && recording.path != "..") "▸ ${recording.title}" else recording.title,
                                        color = primaryText,
                                        fontSize = 22.sp * fontScale,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                    )
                                    if (!recording.isDir) {
                                        Text(recordingDetails(recording), color = secondaryText, fontSize = 16.sp * fontScale, maxLines = 1)
                                    }
                                }
                                return@Row
                            }
                            if (piconStyle != PiconStyle.OFF) {
                                ChannelIcon(piconFor(channel), piconStyle == PiconStyle.WITH_LOGO, 80.dp * iconScale, 48.dp * iconScale)
                                androidx.compose.foundation.layout.Spacer(Modifier.width(10.dp))
                            }
                            Text(channel.number.takeIf { it > 0 }?.toString().orEmpty(), modifier = Modifier.width(65.dp * fontScale), color = secondaryText, fontSize = 20.sp * fontScale)
                            Column(Modifier.weight(1f)) {
                                val key = serviceKey(channel.ref)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text((if (serviceKey(channel.ref) in blockedChannels) "⛔ " else "") + channel.name, modifier = Modifier.weight(1f, fill = false), color = primaryText, fontSize = 22.sp * fontScale, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    channelPlaybackBadge(key in buffered, pipChannels[key], key in recordingChannels)?.let {
                                        PlaybackBadgeView(it, fontScale)
                                    }
                                }
                                Text(
                                    listOfNotNull(rowSubtitle.takeIf { it.isNotBlank() }, event?.title ?: "Brak danych EPG").joinToString(" · "),
                                    color = secondaryText,
                                    fontSize = 16.sp * fontScale,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (event != null && event.end > event.begin) {
                                Text("${time(event.begin)}–${time(event.end)}", color = secondaryText, fontSize = 16.sp * fontScale)
                            }
                        }
                    }
                    if (channels.isEmpty()) {
                        item {
                            Text(
                                if (sectionName == HistorySections.label(HistorySections.HISTORY)) "Historia kanałów jest pusta."
                                else if (busy) "Wczytywanie…"
                                else "Brak pozycji.",
                                modifier = Modifier.fillMaxWidth().padding(24.dp),
                                color = secondary,
                            )
                        }
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(colors.outlineVariant))
                Column(
                    Modifier.weight(1f).fillMaxWidth().padding(8.dp)
                        .verticalScroll(remember(selected, channels) { androidx.compose.foundation.ScrollState(0) }),
                ) {
                    val channel = channels.getOrNull(selected)
                    val recording = channel?.let { recordings[it.ref] }
                    if (recording != null) {
                        Text(recording.title, color = accent, fontSize = 20.sp * fontScale, fontWeight = FontWeight.Bold, maxLines = 1)
                        Text(
                            if (recording.isDir) "Katalog — OK otwiera" else recording.description.ifBlank { recordingDetails(recording) },
                            color = colors.onSurface,
                            fontSize = 17.sp * fontScale,
                        )
                        return@Column
                    }
                    Text(channel?.name.orEmpty(), color = accent, fontSize = 20.sp * fontScale, fontWeight = FontWeight.Bold)
                    Text(
                        channel?.let { nowEvents[serviceKey(it.ref)]?.takeIf { event -> event.begin <= now && now < event.end }?.title }
                            ?: "Brak danych EPG",
                        color = colors.onSurface,
                        fontSize = 19.sp * fontScale,
                    )
                    rowSubtitles[channel?.let { serviceKey(it.ref) }]?.takeIf { it.isNotBlank() }?.let {
                        Text(it, color = secondary, fontSize = 15.sp * fontScale)
                    }
                    Text("Wybierz kanał myszą lub naciśnij Enter.", color = secondary)
                }
            }
        }
    }
}

/** Ikony kanałów: wyłączone, tylko picony, picony z logo E2Stream w miejscu brakujących. */
internal enum class PiconStyle { OFF, PICONS, WITH_LOGO }

internal fun piconStyle(config: DesktopConfig): PiconStyle = when {
    !config.picons -> PiconStyle.OFF
    config.missingPiconLogo -> PiconStyle.WITH_LOGO
    else -> PiconStyle.PICONS
}

@Composable
internal fun ChannelIcon(image: ImageBitmap?, logoFallback: Boolean, width: Dp, height: Dp) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.width(width).height(height), contentAlignment = Alignment.Center) {
        when {
            image != null -> Image(image, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            logoFallback -> Box(
                Modifier.fillMaxSize().background(colors.primaryContainer, RoundedCornerShape(6.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text("E2", color = colors.onPrimaryContainer, fontWeight = FontWeight.Bold, fontSize = (height.value * 0.4f).sp)
            }
        }
    }
}

internal fun formatStats(current: PlaybackStats, previous: PlaybackStats?): String {
    val fps = previous?.let { (current.displayed - it.displayed).coerceAtLeast(0) }
    val lost = previous?.let { (current.lost - it.lost).coerceAtLeast(0) }
    return buildString {
        append("Statystyki: ")
        if (current.width > 0) append("${current.width}×${current.height}  ")
        if (current.codec.isNotBlank()) append("${current.codec}  ")
        append("${current.inputKbps} kb/s")
        if (fps != null) append("  •  $fps kl./s")
        append("  •  utracone klatki: ${current.lost}")
        if (lost != null && lost > 0) append(" (+$lost)")
        append("  •  uszkodzone pakiety: ${current.corrupted}")
        append("  •  nieciągłości: ${current.discontinuities}")
        append("  •  utracony dźwięk: ${current.audioLost}")
    }
}
@Composable
private fun PlaybackBadgeView(badge: PlaybackBadge, scale: Float) {
    Text(
        badge.text,
        modifier = Modifier.padding(start = 8.dp)
            .background(if (badge.recording) Color(0xFFC62828) else Color(0xFF1565C0), RoundedCornerShape(3.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
        color = Color.White,
        fontWeight = FontWeight.Bold,
        fontSize = 16.sp * scale,
        maxLines = 1,
    )
}

/** Krótka lista wyboru w osobnym oknie — widoczna także nad obrazem VLC. */
internal data class QuickPick(
    val title: String,
    val options: List<String>,
    val selected: Int,
    /** Opcjonalny drugi wiersz pod pozycją (np. godziny audycji). */
    val subtitles: List<String?> = emptyList(),
    /** Opcjonalny dodatkowy wiersz pod opisem pozycji. */
    val details: List<String?> = emptyList(),
    /** Nagłówki sekcji wstawiane przed pozycją o danym indeksie. */
    val headers: Map<Int, String> = emptyMap(),
    /** Czy okno zamyka się samo po „Czasie okien akcji”. */
    val autoClose: Boolean = true,
    /** Akcja klawisza Wstecz (domyślnie samo zamknięcie). */
    val onBack: (() -> Unit)? = null,
    /** Identyfikator okna aktualizowanego w tle (np. odliczanie przełączenia). */
    val tag: String? = null,
    /** Dłuższy tekst nad listą (np. opis audycji). */
    val body: String? = null,
    /** Własny czas zamknięcia w sekundach (0 = nie zamykaj); null = „Czas okien akcji”. */
    val timeoutSec: Int? = null,
    /** Akcja klawisza Menu (domyślnie jak Wstecz). */
    val onMenu: (() -> Unit)? = null,
    /** Strzałki lewo/prawo (−1/+1) zamiast powrotu, np. zmiana godziny w EPG. */
    val onHorizontal: ((Int) -> Unit)? = null,
    val fontScale: Float = 1f,
    /** OK nie zamyka okna (wyjście klawiszem Wstecz) — np. przesunięcie dźwięku, ścieżka dźwięku. */
    val keepOpen: Boolean = false,
    val iconChannels: List<Channel> = emptyList(),
    val iconStyle: PiconStyle = PiconStyle.OFF,
    val iconScale: Float = 0.8f,
    val badges: List<PlaybackBadge?> = emptyList(),
    val onLongSelect: ((Int) -> Unit)? = null,
    /** Przezroczyste tło jak na pasku kanału — dla list nakładanych na obraz. */
    val translucentBackground: Boolean = false,
    /** Akcje EPG mogą się zawijać w wiersze zamiast zajmować osobne pozycje listy. */
    val wrapOptions: Boolean = false,
    val wideContent: Boolean = false,
    val carousel: Boolean = false,
    val eventScroll: ScrollState? = null,
    val onSelect: (Int) -> Unit,
)

internal fun eventDialogHint(scrollable: Boolean, wrapOptions: Boolean, optionCount: Int): String? {
    if (!scrollable) return null
    val parts = buildList {
        if (wrapOptions && optionCount > 1) add("← → wybór akcji")
        add("↑ ↓ przewijanie opisu")
    }
    return parts.joinToString("  •  ")
}

internal fun quickPickWidth(pick: QuickPick, titleWidth: Float, optionWidths: List<Float>): Float {
    val scale = pick.fontScale.coerceIn(0.7f, 1.6f)
    val detailedList = pick.subtitles.isNotEmpty() || pick.details.isNotEmpty() || pick.headers.isNotEmpty()
    val body = !pick.body.isNullOrBlank()
    val baseline = when {
        pick.wideContent || detailedList || (body && pick.options.size > 2) -> 960f * scale
        body -> 640f * scale
        else -> 460f
    }
    val optionsWidth = if (pick.wrapOptions) {
        optionWidths.sum() + optionWidths.size * 48f + (optionWidths.size - 1).coerceAtLeast(0) * 8f
    } else {
        (optionWidths.maxOrNull() ?: 0f) + if (pick.iconChannels.isNotEmpty()) 120f else 32f
    }
    return maxOf(baseline, titleWidth + 160f, optionsWidth + 48f).coerceAtMost(1280f)
}

/** Krótki wskaźnik głośności aplikacji w prawym górnym rogu okna; nie zabiera fokusu. */
@Composable
internal fun VolumeOsd(
    volume: Int,
    muted: Boolean,
    owner: java.awt.Window,
    colors: androidx.compose.material3.ColorScheme,
) {
    InWindowDialog(width = 300.dp, height = 84.dp, onDismiss = {}, alignment = Alignment.TopEnd, scrim = false, margin = 24.dp) {
        MaterialTheme(colorScheme = colors) {
            androidx.compose.material3.Surface(
                Modifier.fillMaxSize(),
                color = colors.surface,
                contentColor = colors.onSurface,
            ) {
                Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (muted) "Wyciszono ($volume%)" else "Głośność $volume%",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    LinearProgressIndicator(
                        progress = { if (muted) 0f else volume / DesktopConfig.MAX_VOLUME.toFloat() },
                        modifier = Modifier.fillMaxWidth().height(8.dp),
                    )
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun QuickPickDialog(
    pick: QuickPick,
    colors: androidx.compose.material3.ColorScheme,
    piconVersion: Int,
    onClose: () -> Unit,
    onSelect: (Int) -> Unit,
) {
    val scale = pick.fontScale.coerceIn(0.7f, 1.6f)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val typography = MaterialTheme.typography
    val titleWidth = remember(pick.title, measurer, density, typography) {
        with(density) { measurer.measure(pick.title, style = typography.titleLarge).size.width.toDp().value }
    }
    val optionWidths = remember(pick.options, scale, measurer, density, typography) {
        with(density) {
            pick.options.map {
                measurer.measure(it, style = typography.labelLarge.copy(fontSize = 16.sp * scale)).size.width.toDp().value
            }
        }
    }
    val width = quickPickWidth(pick, titleWidth, optionWidths).dp
    InWindowDialog(
        width = width,
        height = 720.dp,
        onDismiss = onClose,
        fitContentHeight = true,
        maxWidthFraction = 0.9f,
    ) {
        MaterialTheme(colorScheme = colors) {
            androidx.compose.material3.Surface(
                Modifier.fillMaxWidth(),
                color = colors.surface.copy(alpha = if (pick.translucentBackground) 0.92f else 1f),
                contentColor = colors.onSurface,
            ) {
                Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(pick.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = colors.primary)
                        BackButton(onClick = onClose)
                    }
                    eventDialogHint(
                        scrollable = pick.eventScroll?.maxValue?.let { it > 0 } == true,
                        wrapOptions = pick.wrapOptions,
                        optionCount = pick.options.size,
                    )?.let { hint ->
                        Text(
                            hint,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    if (pick.onHorizontal != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { pick.onHorizontal.invoke(-1) }) { Text("◀") }
                        OutlinedButton(onClick = { pick.onHorizontal.invoke(1) }) { Text("▶") }
                        pick.onMenu?.let { OutlinedButton(onClick = it) { Text("Menu") } }
                    }
                    pick.body?.takeIf { it.isNotBlank() }?.let { body ->
                        val scroll = pick.eventScroll ?: rememberScrollState()
                        Text(
                            body,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 250.dp).verticalScroll(scroll),
                            fontSize = 16.sp * scale,
                            color = colors.onSurface,
                        )
                    }
                    val listState = rememberLazyListState()
                    val listInfo = listState.layoutInfo
                    var carousel by remember(pick.tag, pick.options, pick.subtitles, pick.details, scale, listInfo.viewportSize) { mutableStateOf(false) }
                    LaunchedEffect(pick.carousel, pick.options, pick.subtitles, pick.details, listInfo.viewportSize, listInfo.totalItemsCount, listState.canScrollForward, listState.canScrollBackward) {
                        if (!carousel && pick.carousel && pick.headers.isEmpty() && listInfo.viewportSize.height > 0 &&
                            listInfo.visibleItemsInfo.isNotEmpty() &&
                            listInfo.totalItemsCount == pick.options.size &&
                            useCarousel(pick.options.size, listState.canScrollForward, listState.canScrollBackward)
                        ) {
                            carousel = true
                        }
                    }
                    val rowOf = remember(pick.headers) {
                        { index: Int -> index + pick.headers.keys.count { it <= index } }
                    }
                    LaunchedEffect(pick.selected, pick.wrapOptions, carousel) {
                        if (!pick.wrapOptions && pick.selected in pick.options.indices) {
                            if (carousel) {
                                val target = pick.options.size + pick.selected
                                listState.scrollToItem(target)
                                val info = listState.layoutInfo
                                info.visibleItemsInfo.firstOrNull { it.index == target }?.let {
                                    listState.scrollBy((it.offset - info.viewportStartOffset - (info.viewportSize.height - it.size) / 2).toFloat())
                                }
                            } else listState.animateScrollToItem((rowOf(pick.selected) - 2).coerceAtLeast(0))
                        }
                    }
                    if (pick.wrapOptions) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            pick.options.forEachIndexed { index, option ->
                                val onClick = { onSelect(index) }
                                if (index == pick.selected) {
                                    Button(onClick = onClick, modifier = Modifier.widthIn(max = 300.dp)) {
                                        Text(option, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 16.sp * scale)
                                    }
                                } else {
                                    OutlinedButton(onClick = onClick, modifier = Modifier.widthIn(max = 300.dp)) {
                                        Text(option, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 16.sp * scale)
                                    }
                                }
                            }
                        }
                    } else {
                        LazyColumn(
                            Modifier.weight(1f, fill = false),
                            state = listState,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            repeat(if (carousel) 3 else 1) { cycle ->
                                pick.options.forEachIndexed { index, option ->
                                    pick.headers[index]?.let { header ->
                                        item(key = "h$index") {
                                            Text(
                                                header,
                                                modifier = Modifier.padding(start = 8.dp, top = 10.dp),
                                                color = colors.primary,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 15.sp,
                                            )
                                        }
                                    }
                                    item(key = cycle * pick.options.size + index) {
                                        val isSelected = index == pick.selected
                                        val textColor = if (isSelected) colors.onPrimaryContainer else colors.onSurface
                                        Row(
                                            Modifier.fillMaxWidth()
                                                .background(if (isSelected) colors.primaryContainer else Color.Transparent, RoundedCornerShape(10.dp))
                                                .clickable { onSelect(index) }
                                                .padding(horizontal = 16.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            val iconChannel = pick.iconChannels.getOrNull(index)
                                            if (iconChannel != null && pick.iconStyle != PiconStyle.OFF) {
                                                val image by produceState<ImageBitmap?>(null, iconChannel, piconVersion) {
                                                    value = withContext(Dispatchers.IO) { Picons.image(iconChannel) }
                                                }
                                                ChannelIcon(image, pick.iconStyle == PiconStyle.WITH_LOGO, 80.dp * pick.iconScale, 48.dp * pick.iconScale)
                                                androidx.compose.foundation.layout.Spacer(Modifier.width(10.dp))
                                            }
                                            Column(Modifier.weight(1f)) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Text(option, modifier = Modifier.weight(1f, fill = false), color = textColor, fontSize = 20.sp * scale, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                                    pick.badges.getOrNull(index)?.let { PlaybackBadgeView(it, scale) }
                                                }
                                                pick.subtitles.getOrNull(index)?.let {
                                                    Text(it, color = textColor.copy(alpha = 0.75f), fontSize = 15.sp * scale, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                }
                                                pick.details.getOrNull(index)?.let {
                                                    Text(it, color = textColor.copy(alpha = 0.75f), fontSize = 15.sp * scale, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
}
/** Obraz VLC rysowany w oknie aplikacji, skalowany wg [mode] i proporcji wyświetlania strumienia. */
@Composable
internal fun VideoView(session: VlcSession, mode: VideoScaleMode, modifier: Modifier = Modifier) {
    var aspect by remember(session) { mutableStateOf(0f) }
    LaunchedEffect(session) {
        while (true) {
            aspect = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { session.displayAspect() } ?: 0f
            delay(1000)
        }
    }
    val frameState = session.frames.frame
    val yuvState = session.frames.yuvState
    androidx.compose.foundation.Canvas(modifier) {
        val yuv = yuvState.value
        if (yuv != null) {
            val ratio = if (aspect > 0f) aspect else yuv.width.toFloat() / yuv.height
            val place = videoPlacement(mode, size.width, size.height, yuv.width, yuv.height, ratio)
            YuvShader.draw(
                this, session.frames, yuv,
                place.srcX.toFloat(), place.srcY.toFloat(), place.srcW.toFloat(), place.srcH.toFloat(),
                place.dstX, place.dstY, place.dstW, place.dstH,
            )
            return@Canvas
        }
        val image = frameState.value ?: return@Canvas
        val ratio = if (aspect > 0f) aspect else image.width.toFloat() / image.height
        val place = videoPlacement(mode, size.width, size.height, image.width, image.height, ratio)
        drawImage(
            image,
            srcOffset = androidx.compose.ui.unit.IntOffset(place.srcX, place.srcY),
            srcSize = androidx.compose.ui.unit.IntSize(place.srcW, place.srcH),
            dstOffset = androidx.compose.ui.unit.IntOffset(Math.round(place.dstX), Math.round(place.dstY)),
            dstSize = androidx.compose.ui.unit.IntSize(Math.round(place.dstW), Math.round(place.dstH)),
            filterQuality = androidx.compose.ui.graphics.FilterQuality.Low,
        )
    }
}
