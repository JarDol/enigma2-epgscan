package pl.jardol.e2stream

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class EpgSearchActionsTest {
    private val io = Executors.newSingleThreadExecutor()
    private val server = ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))
    private lateinit var serverThread: Thread
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()
    private val ref = "1:0:1:123:456:789:0:0:0:0:"
    private val begin = System.currentTimeMillis() / 1000 + 3600
    @Volatile private var success = true
    private var currentChannel: Channel? = null
    private val messages = mutableListOf<Pair<String, Boolean>>()
    private lateinit var epg: EpgUi

    @Before fun setUp() {
        activity.getSharedPreferences("zaptimers", Context.MODE_PRIVATE).edit().clear().commit()
        serverThread = Thread {
            try {
                while (!server.isClosed) server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    val request = reader.readLine()
                    while (!reader.readLine().isNullOrEmpty()) { }
                    val body = if (request.contains("/api/epgsearch")) {
                        """{"events":[{"id":42,"begin_timestamp":$begin,"duration_sec":3600,"title":"Test programu","sref":"$ref","sname":"Kanał"}]}"""
                    } else {
                        """{"result":$success,"message":"${if (success) "Dodano timer" else "Błąd"}"}"""
                    }.toByteArray(Charsets.UTF_8)
                    val output = socket.getOutputStream()
                    output.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    output.write(body)
                    output.flush()
                }
            } catch (e: SocketException) {
                if (!server.isClosed) throw e
            }
        }
        serverThread.start()
        val prefs = Prefs(activity).apply { host = "127.0.0.1"; httpPort = server.localPort }
        val host = object : EpgUi.Host {
            override fun current(): Channel? = currentChannel
            override fun bouquetChannels(): List<Channel> = emptyList()
            override fun bouquetList(): List<Bouquet> = emptyList()
            override fun currentBouquet(): Bouquet? = null
            override fun zapTo(ref: String, onResult: ((Boolean, String) -> Unit)?) = Unit
            override fun message(t: String) { messages += t to (TvDialog.top() != null) }
        }
        epg = EpgUi(activity, OpenWebif(prefs), io, EpgStore(activity), host)
    }

    @After fun tearDown() {
        TvDialog.dismissAll()
        io.shutdownNow()
        server.close()
        serverThread.join(5000)
        controller.destroy()
    }

    private fun drain() {
        io.submit {}.get(10, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun searchAndOpenEvent() {
        EpgUi::class.java.getDeclaredMethod("search", String::class.java)
            .apply { isAccessible = true }.invoke(epg, "Test")
        drain()
        val list = findList(TvDialog.top()!!.window!!.decorView)!!
        list.performItemClick(list.adapter.getView(0, null, list), 0, list.adapter.getItemId(0))
    }

    private fun findList(view: View): ListView? {
        if (view is ListView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            findList(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun clickButton(text: String) {
        fun find(view: View): Button? {
            if (view is Button && view.text.toString() == text) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) {
                find(view.getChildAt(i))?.let { return it }
            }
            return null
        }
        val button = find(TvDialog.top()!!.window!!.decorView)
        assertNotNull("Missing button $text", button)
        button!!.performClick()
    }

    private fun record() {
        clickButton(activity.getString(R.string.epg_record_receiver))
        clickButton(activity.getString(R.string.epg_record))
        drain()
    }

    @Test fun successfulRecordingClosesSearchBeforeShowingResult() {
        searchAndOpenEvent()
        record()
        assertNull(TvDialog.top())
        assertTrue(messages.last().first.contains(activity.getString(R.string.epg_recording_set)))
        assertFalse(messages.last().second)
    }

    @Test fun failedRecordingKeepsSearchAndShowsError() {
        success = false
        searchAndOpenEvent()
        record()
        assertNotNull(TvDialog.top())
        assertTrue(messages.last().first.contains(activity.getString(R.string.epg_recording_failed)))
        assertTrue(messages.last().second)
    }

    @Test fun recordingFromOtherEpgViewsDoesNotCloseTheirList() {
        val parent = TvDialog.list(activity, "EPG", listOf(TvDialog.Item("Program"))) {}
        val event = EpgEvent(42, begin, 3600, "Test programu", "", "", ref, "Kanał")
        epg.showEvent(event, null)
        record()
        assertTrue(parent.isShowing)
        assertTrue(messages.last().second)
    }

    @Test fun currentEventOffersExtraActionsWithoutEpg() {
        epg.eitOnly = true
        var clicked = false
        val channel = Channel(1, "Kanał", "1:0:1:FFE:456:789:0:0:0:0:")
        epg.showCurrentEvent(channel) { event ->
            assertNull(event)
            listOf(TvDialog.Btn(activity.getString(R.string.pip_add_channel)) { clicked = true })
        }
        drain()
        clickButton(activity.getString(R.string.pip_add_channel))
        assertTrue(clicked)
    }

    @Test fun listDescriptionKeepsItsPlaceUnderChannelEpg() {
        epg.eitOnly = true
        val channel = Channel(1, "Kanał", ref)
        val start = System.currentTimeMillis() / 1000 - 60
        EpgStore(activity).write(ref, listOf(EpgEvent(1, start, 3600, "Program", "Opis", "", ref, channel.name)))
        epg.showCurrentEvent(channel, listContext = true)
        drain()
        val description = TvDialog.top()!!
        assertEquals(activity.getString(R.string.epg_switch_channel),
            description.window!!.decorView.findViewWithTag<Button>("chip_0").text.toString())
        assertEquals(activity.getString(R.string.epg_channel_button),
            description.window!!.decorView.findViewWithTag<Button>("chip_1").text.toString())
        clickButton(activity.getString(R.string.epg_channel_button))
        drain()
        val schedule = TvDialog.top()!!
        assertNotSame(description, schedule)
        assertTrue(description.isShowing)
        schedule.onBackPressed()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(description.isShowing)
        assertSame(description, TvDialog.top())
        description.dismiss()
        currentChannel = channel
        epg.showCurrentEvent(channel, listContext = true)
        drain()
        assertEquals(activity.getString(R.string.epg_channel_button),
            TvDialog.top()!!.window!!.decorView.findViewWithTag<Button>("chip_0").text.toString())
    }

    @Test fun listDescriptionWithNoEpgRetainsExtraActions() {
        epg.eitOnly = true
        val channel = Channel(1, "No EPG", "1:0:1:AABBCC:456:789:0:0:0:0:")
        epg.showCurrentEvent(channel, listContext = true) { listOf(TvDialog.Btn("PiP")) }
        drain()
        val root = TvDialog.top()!!.window!!.decorView
        assertEquals(activity.getString(R.string.epg_channel_button), root.findViewWithTag<Button>("chip_0").text.toString())
        assertEquals("PiP", root.findViewWithTag<Button>("chip_1").text.toString())
        clickButton(activity.getString(R.string.epg_channel_button))
        drain()
        assertTrue(TvDialog.top()!!.isShowing)
        assertTrue(messages.last().first.contains(activity.getString(R.string.epg_no_epg, channel.name)))
    }

    @Test fun receiverRecordingConfirmationUsesEpgTimeoutAndDoesNotRunAction() {
        Prefs(activity).apply { actionDialogSec = 5; confirmDialogSec = 0 }
        var returned = false
        val event = EpgEvent(42, begin, 3600, "Test programu", "", "", ref, "Kanał")
        val scheduled = ZapTimers.Timer(ref, "Kanał", event.title, begin, begin + 3600, 42)
        epg.showEvent(event, null, scheduledTimer = scheduled, onReturn = { returned = true })
        clickButton(activity.getString(R.string.epg_record_receiver))
        val dialog = TvDialog.top()!!
        dialog.onWindowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.SECONDS)
        assertFalse(dialog.isShowing)
        assertNull(TvDialog.top())
        assertFalse(returned)
        assertTrue(messages.isEmpty())
    }

    @Test fun currentEventKeepsRecordingAndExtraActions() {
        epg.eitOnly = true
        val channel = Channel(1, "Kanał", "1:0:1:FFD:456:789:0:0:0:0:")
        val start = System.currentTimeMillis() / 1000 - 60
        EpgStore(activity).write(channel.ref, listOf(EpgEvent(1, start, 3600, "Program", "", "", channel.ref, channel.name)))
        var clicked = false
        epg.showCurrentEvent(channel) { event ->
            assertNotNull(event)
            listOf(TvDialog.Btn(activity.getString(R.string.pip_add_channel)) { clicked = true })
        }
        drain()
        val dialog = TvDialog.top()!!
        val recording = dialog.window!!.decorView.findViewWithTag<View>("chip_1")
        val pip = dialog.window!!.decorView.findViewWithTag<View>("chip2_0")
        assertNotNull(recording)
        assertNotNull(pip)
        assertSame(recording.parent, pip.parent)
        clickButton(activity.getString(R.string.pip_add_channel))
        assertTrue(clicked)
    }

    @Test fun currentChannelDescriptionOmitsWatchAndBackReturnsToSchedule() {
        val channel = Channel(1, "Kanał", ref)
        currentChannel = channel
        val start = System.currentTimeMillis() / 1000 - 60
        val event = EpgEvent(1, start, 3600, "Program", "", "", ref.removeSuffix(":"), channel.name)
        val scheduled = ZapTimers.Timer(ref, channel.name, event.title, start, start + 3600, 1)
        var returned = false
        epg.showEvent(event, null, scheduledTimer = scheduled, onReturn = { returned = true })
        val dialog = TvDialog.top()!!
        val root = dialog.window!!.decorView
        assertEquals(activity.getString(R.string.epg_record_receiver),
            root.findViewWithTag<Button>("chip_0").text.toString())
        assertEquals(activity.getString(R.string.epg_remove_switch),
            root.findViewWithTag<Button>("chip_1").text.toString())
        assertNull(root.findViewWithTag<Button>("chip_2"))
        dialog.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(returned)
    }

    @Test
    @Config(qualifiers = "pl-w960dp-h540dp-land-tvdpi")
    fun eventDialogUsesLargerAreaAndWrapsActionsWhenNeeded() {
        val channel = Channel(1, "Kanał", ref)
        val start = System.currentTimeMillis() / 1000 - 60
        val event = EpgEvent(1, start, 3600, "Program", "Opis ".repeat(1000), "", ref, channel.name)
        epg.applyEit(channel, listOf(EitEvent(2, start, 3600, "Inny program", "EIT", "")), false) {}
        drain()
        val extras = listOf(R.string.player_bgrec_menu, R.string.epg_audio, R.string.epg_subtitles, R.string.epg_pip)
            .map { TvDialog.Btn(activity.getString(it)) }
        epg.showEvent(event, channel, extraBtns = extras)
        val dialog = TvDialog.top()!!
        val window = dialog.window!!
        val metrics = activity.resources.displayMetrics
        val margin = (24 * metrics.density + 0.5f).toInt() * 2
        assertEquals(metrics.widthPixels - margin, window.attributes.width)
        val first = window.decorView.findViewWithTag<Button>("chip_0")
        val bar = first.parent as ViewGroup
        val root = bar.parent as View
        val buttons = (0 until bar.childCount).map { bar.getChildAt(it) as Button }
        assertEquals(8, buttons.size)
        assertEquals(TvDialog.BACK_TAG, buttons.first().tag)
        assertTrue(buttons.first().hasFocus())

        fun layout(width: Int) {
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.AT_MOST))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        }
        layout(window.attributes.width)
        assertTrue(root.height <= metrics.heightPixels - margin)
        assertEquals(1, buttons.map { it.top }.distinct().size)
        layout((500 * metrics.density).toInt())
        assertTrue(buttons.map { it.top }.distinct().size > 1)
        assertTrue(buttons.all { it.left >= 0 && it.right <= bar.width && it.bottom <= bar.height })
    }

    @Test
    @Config(qualifiers = "pl-w960dp-h540dp-land-tvdpi")
    fun channelAndMultiEpgUseLargerAreaWithoutChangingSearch() {
        epg.eitOnly = true
        val channel = Channel(1, "Kanał", ref)
        val start = System.currentTimeMillis() / 1000 - 60
        EpgStore(activity).write(ref, (0 until 30).map {
            EpgEvent(it, start + it * 3600, 3600, "Program $it", "", "", ref, channel.name)
        })
        val metrics = activity.resources.displayMetrics
        fun assertDialogSize(expectedWidth: Int, expectedHeight: Int) {
            val window = TvDialog.top()!!.window!!
            assertEquals(expectedWidth, window.attributes.width)
            val list = findList(window.decorView)!!
            val root = list.parent as View
            root.measure(View.MeasureSpec.makeMeasureSpec(window.attributes.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.AT_MOST))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            assertTrue(root.height <= expectedHeight)
            assertTrue(list.adapter.count > 0)
        }

        epg.showChannelEpg(channel)
        drain()
        val margin = (24 * metrics.density + 0.5f).toInt() * 2
        assertDialogSize(metrics.widthPixels - margin, metrics.heightPixels - margin)
        TvDialog.dismissAll()
        val bouquet = Bouquet("Bukiet", "bouquet")
        EpgUi::class.java.declaredMethods.single { it.name == "openMulti" }
            .apply { isAccessible = true }.invoke(epg, listOf(channel), bouquet, listOf(bouquet))
        assertDialogSize(metrics.widthPixels - margin, metrics.heightPixels - margin)
        TvDialog.dismissAll()
        EpgUi::class.java.getDeclaredMethod("search", String::class.java)
            .apply { isAccessible = true }.invoke(epg, "Test")
        drain()
        assertDialogSize((metrics.widthPixels * 0.85f).toInt(), (metrics.heightPixels * 0.9f).toInt())
    }

    @Test fun eitPreviewMatchesEpgSizeShowsOnlyCloseAndReturnsToOriginalEvent() {
        epg.eitOnly = true
        val channel = Channel(1, "Kanał", ref)
        val start = System.currentTimeMillis() / 1000 - 60
        val base = EpgEvent(1, start, 3600, "Narciarstwo: Puchar Świata", "Pełny opis", "", ref, channel.name)
        EpgStore(activity).write(ref, listOf(base))
        epg.applyEit(channel, listOf(EitEvent(2, start, 3600, "Narciarstwo", "Opis EIT", "")), false) {}
        drain()
        epg.showCurrentEvent(channel) { listOf(TvDialog.Btn("Audio"), TvDialog.Btn("Napisy")) }
        drain()
        val original = TvDialog.top()!!
        val root = original.window!!.decorView
        val originalWidth = original.window!!.attributes.width
        assertEquals(activity.getString(R.string.epg_event_hint), root.findViewWithTag<TextView>("hint").text.toString())
        assertEquals(activity.getString(R.string.epg_switch_channel),
            root.findViewWithTag<Button>("chip_0").text.toString())
        assertEquals(activity.getString(R.string.epg_eit),
            root.findViewWithTag<Button>("chip_1").text.toString())
        assertEquals(activity.getString(R.string.epg_record_receiver),
            root.findViewWithTag<Button>("chip_2").text.toString())
        clickButton(activity.getString(R.string.epg_eit))
        val preview = TvDialog.top()!!
        assertNotSame(original, preview)
        assertNotEquals(View.VISIBLE, original.window!!.decorView.visibility)
        assertEquals(originalWidth, preview.window!!.attributes.width)
        fun containsText(view: View, text: String): Boolean =
            (view is TextView && view.text.toString() == text) ||
                (view is ViewGroup && (0 until view.childCount).any { containsText(view.getChildAt(it), text) })
        assertTrue(containsText(preview.window!!.decorView, "Narciarstwo"))
        assertTrue(containsText(preview.window!!.decorView, "Opis EIT"))
        val previewRoot = preview.window!!.decorView
        assertEquals(activity.getString(R.string.epg_eit_hint),
            previewRoot.findViewWithTag<TextView>("hint").text.toString())
        assertEquals(activity.getString(R.string.epg_close),
            previewRoot.findViewWithTag<Button>("chip_0").text.toString())
        assertNull(previewRoot.findViewWithTag<Button>("chip_1"))
        assertNull(previewRoot.findViewWithTag<Button>("chip2_0"))
        preview.cancel()
        assertTrue(original.isShowing)
        assertSame(original, TvDialog.top())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(root.findViewWithTag<Button>("chip_1").isFocused)

        root.findViewWithTag<Button>("chip_0").requestFocus()
        clickButton(activity.getString(R.string.epg_eit))
        clickButton(activity.getString(R.string.epg_close))
        assertTrue(original.isShowing)
        assertSame(original, TvDialog.top())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(root.findViewWithTag<Button>("chip_1").isFocused)
    }

    @Test fun eventArrowKeysScrollDescriptionAndKeepOptionFocus() {
        val channel = Channel(1, "Kanał", ref)
        currentChannel = channel
        val start = System.currentTimeMillis() / 1000 - 60
        val body = (1..100).joinToString("\n") { "Opis audycji, wiersz $it" }
        val event = EpgEvent(1, start, 3600, "Program", body, "", ref, channel.name)
        epg.showEvent(event, channel, extraBtns = listOf(TvDialog.Btn("Audio"), TvDialog.Btn("PiP")))
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = TvDialog.top()!!
        val root = dialog.window!!.decorView
        val scroll = root.findViewWithTag<ScrollView>("event-description-scroll")
        val action = root.findViewWithTag<Button>("chip_0")
        val audio = root.findViewWithTag<Button>("chip2_0")
        assertNotNull(scroll)
        assertNotNull(action)
        assertNotNull(audio)
        assertEquals(activity.getString(R.string.epg_event_hint), root.findViewWithTag<TextView>("hint").text.toString())
        action!!.requestFocus()
        val startY = scroll!!.scrollY

        action.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertTrue(scroll.scrollY > startY)
        assertTrue(action.hasFocus())

        action.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertTrue(audio!!.hasFocus())
        val movedY = scroll.scrollY
        audio.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP))
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertTrue(scroll.scrollY < movedY)
        assertTrue(audio.hasFocus())
        audio.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        assertTrue(action.hasFocus())
    }

    @Test fun eitButtonIsHiddenForIdenticalDataAndOtherChannels() {
        epg.eitOnly = true
        val channel = Channel(1, "Kanał", ref)
        val start = System.currentTimeMillis() / 1000 - 60
        val event = EpgEvent(1, start, 3600, "Program", "Opis", "", ref, channel.name)
        epg.applyEit(channel, listOf(EitEvent(1, start, 3600, "Program", "Opis", "")), false) {}
        drain()
        epg.showEvent(event, channel)
        var root = TvDialog.top()!!.window!!.decorView
        assertEquals(activity.getString(R.string.epg_record_receiver),
            root.findViewWithTag<Button>("chip_1").text.toString())
        TvDialog.top()!!.dismiss()
        val other = Channel(2, "Inny", "1:0:1:FFF:456:789:0:0:0:0:")
        epg.showEvent(event.copy(sref = other.ref), other)
        root = TvDialog.top()!!.window!!.decorView
        assertEquals(activity.getString(R.string.epg_record_receiver),
            root.findViewWithTag<Button>("chip_1").text.toString())
    }

    @Test fun eitTimingCorrectionKeepsDetailsAfterReceiverImport() {
        epg.eitOnly = true
        val channel = Channel(1, "Kanał", ref)
        val start = System.currentTimeMillis() / 1000 - 120
        val base = EpgEvent(1, start, 3600, "Narciarstwo: Puchar", "Opis", "", ref, channel.name)
        val store = EpgStore(activity)
        store.write(ref, listOf(base))
        val eit = EitEvent(2, start + 30, 3600, "Narciarstwo", "Krótko", "")
        var changed = false
        epg.applyEit(channel, listOf(eit), true) { changed = it }
        drain()
        assertTrue(changed)
        assertEquals(base.copy(begin = eit.begin), store.read(ref)!!.second.single())
        val imported = base.copy(title = "Narciarstwo: nowe informacje", shortDesc = "Nowy opis")
        store.write(ref, listOf(imported))
        epg.clearMemory()
        assertEquals(imported.copy(begin = eit.begin), epg.localNow(ref))
    }

    @Test fun eitDescriptionChangeRefreshesAndMissingEpgUsesEit() {
        epg.eitOnly = true
        val channel = Channel(1, "Kanał", "1:0:1:FFC:456:789:0:0:0:0:")
        val start = System.currentTimeMillis() / 1000 - 60
        val event = EitEvent(1, start, 3600, "Program", "Opis", "")
        epg.applyEit(channel, listOf(event), false) {}
        drain()
        assertEquals("Program", epg.localNow(channel.ref)?.title)
        var changed = false
        epg.applyEit(channel, listOf(event.copy(shortDesc = "Nowy opis")), false) { changed = it }
        drain()
        assertTrue(changed)
        assertEquals("Nowy opis", epg.localNow(channel.ref)?.shortDesc)
    }

    @Test fun removingScheduledSwitchFromSearchClosesResults() {
        ZapTimers.add(activity, ZapTimers.Timer(ref, "Kanał", "Test programu", begin, begin + 3600, 42))
        searchAndOpenEvent()
        clickButton(activity.getString(R.string.epg_remove_switch))
        clickButton(activity.getString(R.string.epg_remove))
        assertNull(TvDialog.top())
        assertFalse(ZapTimers.has(activity, ref, begin))
        assertTrue(messages.last().first.contains(activity.getString(R.string.epg_switch_removed)))
        assertFalse(messages.last().second)
    }
}
