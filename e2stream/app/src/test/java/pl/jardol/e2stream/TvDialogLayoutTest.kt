package pl.jardol.e2stream

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSettings
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "w1280dp-h720dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TvDialogLayoutTest {
    private fun layoutActions(bar: ViewGroup, width: Int) {
        val root = bar.parent as View
        root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.AT_MOST),
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    private fun assertReadable(bar: ViewGroup, buttons: List<Button>) {
        for (button in buttons) {
            assertTrue("Clipped button: ${button.text}",
                button.left >= 0 && button.right <= bar.width && button.bottom <= bar.height)
            assertEquals("Wrapped label: ${button.text}", 1, button.lineCount)
            assertTrue("Clipped text: ${button.text}",
                button.layout.getEllipsisCount(0) == 0 &&
                    button.paint.measureText(button.text.toString()) <=
                    button.width - button.compoundPaddingLeft - button.compoundPaddingRight)
        }
        for ((left, right) in buttons.zipWithNext()) {
            assertTrue("Overlapping buttons", left.bottom <= right.top || left.right <= right.left)
        }
    }

    @Test
    fun confirmScrollsTextWithoutMovingButtonFocusAndKeepsHorizontalActionNavigation() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val dialog = TvDialog.confirm(
            activity, "Długi opis", "Opis do przewijania. ".repeat(300),
            listOf(TvDialog.Btn("Anuluj"), TvDialog.Btn("OK")), timeoutSec = 0, onBack = {},
        )
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val decor = dialog.window!!.decorView
            val first = decor.findViewWithTag<Button>("chip_0")
            val second = decor.findViewWithTag<Button>("chip_1")
            val scroll = decor.findViewWithTag<ScrollView>("dialog-scroll")
            val hint = decor.findViewWithTag<TextView>("hint")
            assertEquals(
                listOf(
                    activity.getString(R.string.dialog_hint_options),
                    activity.getString(R.string.dialog_hint_scroll),
                    activity.getString(R.string.epg_hint_actions),
                ).joinToString("  •  "),
                hint.text.toString(),
            )
            scroll.measure(
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(220, View.MeasureSpec.EXACTLY),
            )
            scroll.layout(0, 0, scroll.measuredWidth, scroll.measuredHeight)
            assertTrue(scroll.getChildAt(0).height > scroll.height)
            assertTrue(first.requestFocusFromTouch())

            assertTrue(dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
            shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
            assertTrue("Down should scroll the message", scroll.scrollY > 0)
            assertTrue("Scrolling must not steal focus from the selected action", first.hasFocus())

            assertTrue(dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)))
            shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
            assertEquals(0, scroll.scrollY)
            assertTrue(first.hasFocus())

            assertEquals(second, first.focusSearch(View.FOCUS_RIGHT))
            assertTrue(second.requestFocusFromTouch())
            assertTrue(second.hasFocus())
        } finally {
            dialog.dismiss()
            controller.destroy()
        }
    }

    @Test
    fun longSingleActionCountsSafeBackButtonAsOptionAndShortTextKeepsOldHint() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val longDialog = TvDialog.confirm(
            activity, "Długi opis", "Opis do przewijania. ".repeat(300),
            listOf(TvDialog.Btn("OK")), timeoutSec = 0, onBack = {},
        )
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val decor = longDialog.window!!.decorView
            val hint = decor.findViewWithTag<TextView>("hint").text.toString()
            assertEquals(
                listOf(
                    activity.getString(R.string.dialog_hint_options),
                    activity.getString(R.string.dialog_hint_scroll),
                    activity.getString(R.string.epg_hint_actions),
                ).joinToString("  •  "),
                hint,
            )
        } finally {
            longDialog.dismiss()
        }

        val singleDialog = TvDialog.confirm(
            activity, "Długi opis", "Opis do przewijania. ".repeat(300),
            listOf(TvDialog.Btn("OK")), cancelable = false, timeoutSec = 0,
        )
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val decor = singleDialog.window!!.decorView
            assertEquals(null, decor.findViewWithTag<Button>(TvDialog.BACK_TAG))
            val hint = decor.findViewWithTag<TextView>("hint").text.toString()
            assertTrue(hint.startsWith(activity.getString(R.string.dialog_hint_scroll)))
            assertFalse(hint.contains(activity.getString(R.string.dialog_hint_options)))
        } finally {
            singleDialog.dismiss()
        }

        val shortDialog = TvDialog.confirm(
            activity, "Krótki komunikat", "Tekst.",
            listOf(TvDialog.Btn("Anuluj"), TvDialog.Btn("OK")),
            timeoutSec = 0, hintOverride = "Dotychczasowa podpowiedź",
        )
        try {
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(
                "Dotychczasowa podpowiedź",
                shortDialog.window!!.decorView.findViewWithTag<TextView>("hint").text.toString(),
            )
        } finally {
            shortDialog.dismiss()
            controller.destroy()
        }
    }

    @Test
    fun okHeldFromBeforeOpeningOrBouncingRightAfterItDoesNotTriggerActions() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val heldSince = android.os.SystemClock.uptimeMillis()
        shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS)
        var clicked = 0
        val dialog = TvDialog.confirm(activity, "Akcje", "Tekst.",
            listOf(TvDialog.Btn("Akcja") { clicked++ }), timeoutSec = 0)
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val decor = dialog.window!!.decorView
            val action = decor.findViewWithTag<Button>("chip_0")
            assertTrue(action.requestFocusFromTouch())
            fun press(downTime: Long) {
                val now = android.os.SystemClock.uptimeMillis()
                dialog.dispatchKeyEvent(KeyEvent(downTime, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
                dialog.dispatchKeyEvent(KeyEvent(downTime, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 1))
                dialog.dispatchKeyEvent(KeyEvent(downTime, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
                shadowOf(Looper.getMainLooper()).idle()
            }
            press(heldSince)
            press(android.os.SystemClock.uptimeMillis())
            assertEquals("OK from before opening or within the guard must be ignored", 0, clicked)
            assertTrue(dialog.isShowing)

            shadowOf(Looper.getMainLooper()).idleFor(TvDialog.OK_GUARD_MS, TimeUnit.MILLISECONDS)
            press(android.os.SystemClock.uptimeMillis())
            assertEquals(1, clicked)
        } finally {
            dialog.dismiss()
            controller.destroy()
        }
    }

    @Test
    fun dialogListUsesConfiguredLongOkTime() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        Prefs(activity).okLongMs = 1500
        // pilot: tryb bez dotyku (jak na telewizorze), lista ma zaznaczony wiersz
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val picked = mutableListOf<String>()
        val dialog = TvDialog.list(activity, "Lista", listOf(TvDialog.Item("A"), TvDialog.Item("B")), selected = 0,
            onLongPick = { picked += "long$it"; true }) { picked += "short$it" }
        try {
            shadowOf(Looper.getMainLooper()).idleFor(TvDialog.OK_GUARD_MS, TimeUnit.MILLISECONDS)
            val list = findListView(dialog.window!!.decorView)!!
            assertTrue(list.requestFocus())
            assertEquals(list, dialog.currentFocus)
            assertEquals(0, list.selectedItemPosition)
            val down = android.os.SystemClock.uptimeMillis()
            dialog.dispatchKeyEvent(KeyEvent(down, down, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
            shadowOf(Looper.getMainLooper()).idleFor(1000, TimeUnit.MILLISECONDS)
            assertTrue("Below the configured time nothing happens yet", picked.isEmpty())
            shadowOf(Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS)
            assertEquals(listOf("long0"), picked)
            dialog.dispatchKeyEvent(KeyEvent(down, android.os.SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Releasing after a long press must not also pick", listOf("long0"), picked)
        } finally {
            dialog.dismiss()
        }

        picked.clear()
        val shortDialog = TvDialog.list(activity, "Lista", listOf(TvDialog.Item("A"), TvDialog.Item("B")), selected = 1,
            onLongPick = { picked += "long$it"; true }) { picked += "short$it" }
        try {
            shadowOf(Looper.getMainLooper()).idleFor(TvDialog.OK_GUARD_MS, TimeUnit.MILLISECONDS)
            assertTrue(findListView(shortDialog.window!!.decorView)!!.requestFocus())
            val down = android.os.SystemClock.uptimeMillis()
            shortDialog.dispatchKeyEvent(KeyEvent(down, down, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
            shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
            shortDialog.dispatchKeyEvent(KeyEvent(down, android.os.SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
            shadowOf(Looper.getMainLooper()).idleFor(2000, TimeUnit.MILLISECONDS)
            assertEquals(listOf("short1"), picked)
        } finally {
            shortDialog.dismiss()
            controller.destroy()
        }
    }

    private fun findListView(v: View): ListView? {
        if (v is ListView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findListView(v.getChildAt(i))?.let { return it }
        return null
    }

    @Test
    @Config(qualifiers = "pl-w1280dp-h720dp-land-mdpi")
    fun epgActionsFitOneRowAndWrapWithLargerTextWithoutLosingFocusOrActions() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val variants = listOf(
            listOf(R.string.epg_switch_channel, R.string.epg_record_receiver,
                R.string.player_bg_close, R.string.player_bgrec_menu, R.string.pip_add_channel),
            listOf(R.string.epg_watch, R.string.epg_record_receiver,
                R.string.epg_audio, R.string.epg_subtitles, R.string.epg_pip),
        )
        try {
            for (labels in variants) {
                var clicked = -1
                val actions = labels.mapIndexed { index, label ->
                    TvDialog.Btn(activity.getString(label)) { clicked = index }
                }
                val dialog = TvDialog.panel(activity, null, null, actions.take(2),
                    chips2 = actions.drop(2), wrapChips = true, focusChip = true) { ctx, _ ->
                    TvDialog.scrollText(ctx, "EPG", 18f)
                }
                try {
                    shadowOf(Looper.getMainLooper()).idle()
                    val first = dialog.window!!.decorView.findViewWithTag<Button>("chip_0")
                    val bar = first.parent as ViewGroup
                    val buttons = (0 until bar.childCount).map { bar.getChildAt(it) as Button }
                    assertEquals(TvDialog.BACK_TAG, buttons.first().tag)
                    layoutActions(bar, 800)
                    assertEquals(1, buttons.map { it.top }.distinct().size)
                    assertReadable(bar, buttons)
                    assertTrue(first.requestFocusFromTouch())
                    assertTrue(first.hasFocus())
                    assertEquals(buttons[buttons.indexOf(first) + 1], first.focusSearch(View.FOCUS_RIGHT))
                    assertTrue(buttons.last().requestFocusFromTouch())
                    buttons.forEach { it.textSize = 30f }
                    layoutActions(bar, 720)
                    assertEquals(2, buttons.map { it.top }.distinct().size)
                    assertReadable(bar, buttons)
                    assertTrue(buttons.last().hasFocus())
                    assertTrue(buttons.last().focusSearch(View.FOCUS_UP) in buttons)
                    buttons.last().performClick()
                    assertEquals(4, clicked)
                    assertFalse(dialog.isShowing)
                } finally { dialog.dismiss() }
            }
        } finally { controller.destroy() }
    }

    @Test
    fun epgActionRowsReflowOnResizeWithoutRebuildingButtons() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val actions = listOf(R.string.epg_switch_channel, R.string.epg_record_receiver,
            R.string.player_bg_close, R.string.player_bgrec_menu, R.string.pip_add_channel)
            .map { TvDialog.Btn(activity.getString(it)) }
        val dialog = TvDialog.panel(activity, null, null, actions.take(2),
            chips2 = actions.drop(2), wrapChips = true, focusChip = true) { ctx, _ ->
            TvDialog.scrollText(ctx, "EPG", 18f)
        }
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val first = dialog.window!!.decorView.findViewWithTag<Button>("chip_0")
            val bar = first.parent as ViewGroup
            val buttons = (0 until bar.childCount).map { bar.getChildAt(it) as Button }
            assertTrue(buttons.last().requestFocusFromTouch())
            for (width in listOf(720, 440, 720)) {
                layoutActions(bar, width)
                assertEquals(if (width == 720) 1 else 2, buttons.map { it.top }.distinct().size)
                assertReadable(bar, buttons)
                assertTrue(buttons.last().hasFocus())
            }
        } finally {
            dialog.dismiss()
            controller.destroy()
        }
    }

    @Test
    fun scheduleOverlayButtonsStayReadableAtDifferentWidths() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val now = System.currentTimeMillis() / 1000
        val timer = ZapTimers.Timer("1:0:1:123:456:", "Kanał", "Audycja", now + 120, now + 720)
        context.getSharedPreferences("zaptimers", Context.MODE_PRIVATE).edit().clear().commit()
        ShadowSettings.setCanDrawOverlays(true)
        ZapTimers.add(context, timer)
        try {
            assertTrue(ZapOverlayMonitor.show(context, timer))
            val active = ZapOverlayMonitor::class.java.getDeclaredField("active").apply { isAccessible = true }
                .get(ZapOverlayMonitor) as Map<*, *>
            val overlay = active[timer.key()]!!
            val root = overlay.javaClass.getDeclaredField("root").apply { isAccessible = true }.get(overlay) as ViewGroup
            val buttons = root.getChildAt(root.childCount - 1) as LinearLayout
            assertEquals(3, buttons.childCount)
            val labels = (0 until buttons.childCount).map { (buttons.getChildAt(it) as Button).text.toString() }
            assertTrue(labels == listOf("Przełącz", "Dekoder", "Anuluj") ||
                labels == listOf("Switch", "Receiver", "Cancel"))

            for (width in listOf(520, 390, 300, 520)) {
                root.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.AT_MOST),
                )
                root.layout(0, 0, root.measuredWidth, root.measuredHeight)
                assertEquals(LinearLayout.HORIZONTAL, buttons.orientation)
                assertEquals(root.width - root.paddingLeft - root.paddingRight, buttons.width)
                for (i in 0 until buttons.childCount) {
                    val button = buttons.getChildAt(i) as Button
                    assertEquals("Button wraps at width $width: ${button.text}", 1, button.lineCount)
                    assertTrue("Button clipped at width $width: ${button.text}",
                        button.left >= 0 && button.right <= buttons.width && button.bottom <= buttons.height)
                    assertTrue("Text clipped at width $width: ${button.text}",
                        button.layout.getEllipsisCount(0) == 0 &&
                            button.paint.measureText(button.text.toString()) <=
                            button.width - button.compoundPaddingLeft - button.compoundPaddingRight)
                }
            }
        } finally {
            ZapOverlayMonitor.dismissAll()
            ShadowSettings.setCanDrawOverlays(false)
        }
    }

    @Test
    fun receiverRowsKeepAddressesVisibleAndDescriptionsCompact() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val items = listOf(
            TvDialog.Item(
                "192.0.2.33:80",
                "Potwierdzony dekoder  ·  Odbiornik 4K  ·  openpli 9.2-release  ·  EPG Scan 2.18.0-beta.12  ·  mDNS",
            ),
            TvDialog.Item("198.51.100.99:80", "Wymaga logowania — Enigma2 niepotwierdzona"),
            TvDialog.Item("223.255.255.254:65535", "mDNS"),
        )
        var chosen = -1
        val dialog = TvDialog.list(activity, "Znalezione urządzenia", items, stacked = true) { chosen = it }
        try {
            val list = findList(dialog.window!!.decorView)!!
            for (width in listOf(520, 300)) {
                for ((position, item) in items.withIndex()) {
                    val row = list.adapter.getView(position, null, list)
                    row.measure(
                        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST),
                    )
                    row.layout(0, 0, row.measuredWidth, row.measuredHeight)
                    val title = row.findViewWithTag<TextView>("t")
                    val subtitle = row.findViewWithTag<TextView>("s")
                    assertEquals(item.title, title.text.toString())
                    assertEquals(item.sub, subtitle.text.toString())
                    assertEquals(View.VISIBLE, subtitle.visibility)
                    assertEquals("Address must stay on one line at width $width", 1, title.lineCount)
                    assertTrue("Address must have room at width $width", title.measuredWidth >= width - 100)
                    assertTrue("Description must appear below the address", title.bottom <= subtitle.top)
                    assertTrue("Receiver row too tall at width $width: ${row.measuredHeight}", row.measuredHeight <= 140)
                }
            }
            list.performItemClick(list.adapter.getView(1, null, list), 1, list.adapter.getItemId(1))
            assertEquals(1, chosen)
            assertFalse(dialog.isShowing)
        } finally {
            dialog.dismiss()
            controller.destroy()
        }
    }

    @Test
    fun chapterRowsLimitLongTitlesAndDescriptionsAndKeepSelection() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val items = listOf(
            TvDialog.Item("00:00   " + "Długi tytuł audycji ".repeat(20), "Opis audycji ".repeat(100), mark = 3),
            TvDialog.Item("12:34   Kolejna audycja", "Drugi opis"),
        )
        var chosen = -1
        val dialog = TvDialog.list(activity, "Audycje", items, 0, stacked = true, compact = true) { chosen = it }
        try {
            val list = findList(dialog.window!!.decorView)!!
            for (width in listOf(520, 300)) {
                val row = list.adapter.getView(0, null, list)
                row.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST),
                )
                row.layout(0, 0, row.measuredWidth, row.measuredHeight)
                val title = row.findViewWithTag<TextView>("t")
                val subtitle = row.findViewWithTag<TextView>("s")
                assertTrue(title.measuredWidth >= width - 100)
                assertTrue(title.lineCount <= 2)
                assertTrue(subtitle.lineCount <= 2)
                assertTrue(title.bottom <= subtitle.top)
                assertTrue("Chapter row too tall at width $width: ${row.measuredHeight}", row.measuredHeight <= 140)
            }
            list.performItemClick(list.adapter.getView(1, null, list), 1, list.adapter.getItemId(1))
            assertEquals(1, chosen)
            assertFalse(dialog.isShowing)
        } finally {
            dialog.dismiss()
            controller.destroy()
        }
    }

    private fun findList(view: View): ListView? {
        if (view is ListView) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findList(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }
}
