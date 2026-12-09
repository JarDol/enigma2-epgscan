package pl.jardol.e2stream

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PrefsHistoryTest {
    @Test fun pipAppendDoesNotReorderHistoryButWatchingDoes() {
        val prefs = Prefs(RuntimeEnvironment.getApplication())
        prefs.history = listOf("a:" to "A", "b:" to "B")
        prefs.historyAppend("B", "B renamed")
        prefs.historyAppend("c:", "C")
        assertEquals(listOf("a:", "b:", "c:"), prefs.history.map { it.first })
        prefs.historyPush("B", "B renamed")
        assertEquals(listOf("B", "a:", "c:"), prefs.history.map { it.first })
    }

    @Test fun historyRemembersLastRealBouquetPerChannel() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("e2stream", Context.MODE_PRIVATE).edit().clear().commit()
        val prefs = Prefs(context)
        prefs.historyPush("1:0:1:AB:", "TVP1", "ogolny")
        prefs.historyPush("1:0:1:ab", "TVP1", HIST_BOUQUET)
        assertEquals("ogolny", Prefs(context).historyBouquet("1:0:1:AB:"))
        prefs.historyPush("1:0:1:ab", "TVP1", "kino")
        assertEquals("kino", prefs.historyBouquet("1:0:1:AB"))
    }

    @Test fun historySectionsPersistOrderAndNeverHideHistory() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("e2stream", Context.MODE_PRIVATE).edit().clear().commit()
        val prefs = Prefs(context)
        assertEquals(HistorySections.DEFAULT_ORDER, prefs.historySectionsOrder)
        prefs.hiddenBouquets = setOf(HIST_BOUQUET, "tv")
        assertEquals(setOf("tv"), Prefs(context).hiddenBouquets)
        prefs.historySectionsOrder = listOf(REC_LOCAL_BOUQUET, HIST_BOUQUET, REC_BOUQUET)
        prefs.historySectionsHidden = setOf(HIST_BOUQUET, REC_BOUQUET)

        assertEquals(listOf(REC_LOCAL_BOUQUET, HIST_BOUQUET, REC_BOUQUET), Prefs(context).historySectionsOrder)
        assertEquals(setOf(REC_BOUQUET), Prefs(context).historySectionsHidden)
    }

    @Test fun loweringHistoryLimitTrimsStoredHistoryAndBouquets() {
        val context = RuntimeEnvironment.getApplication()
        val sp = context.getSharedPreferences("e2stream", Context.MODE_PRIVATE)
        sp.edit().clear().commit()
        val prefs = Prefs(context)
        assertEquals(HISTORY_DEFAULT, prefs.historyLimit)
        (1..12).forEach { prefs.historyPush("1:0:1:$it:", "C$it", "b$it") }
        prefs.historyLimit = 10
        assertEquals(10, org.json.JSONArray(sp.getString("history", "[]")).length())
        prefs.historyLimit = 5
        val kept = (12 downTo 8).map { "1:0:1:$it:" }
        assertEquals(kept, Prefs(context).history.map { it.first })
        assertEquals(5, org.json.JSONArray(sp.getString("history", "[]")).length())
        assertEquals(kept.map { OpenWebif.key(it) }.toSet(), prefs.historyBouquets.keys)
        prefs.historyAppend("1:0:1:99:", "X")
        assertEquals(kept.take(4) + "1:0:1:99:", prefs.history.map { it.first })
        prefs.historyLimit = 7
        assertEquals(5, prefs.historyLimit)
    }

    @Test fun blockedChannelsPersistTheirSourceBouquetAndMatchNormalizedRefs() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("e2stream", Context.MODE_PRIVATE).edit().clear().commit()
        val prefs = Prefs(context)
        val channel = BlockedChannel("1:0:1:ABC:", "News", "bouquet:one", "One")
        prefs.blockChannel(channel)

        assertTrue(prefs.isChannelBlocked("1:0:1:abc"))
        assertEquals(listOf(channel), Prefs(context).blockedChannels)

        prefs.unblockChannel("1:0:1:abc")
        assertEquals(emptyList<BlockedChannel>(), prefs.blockedChannels)
    }
}
