package pl.jardol.e2stream

import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryOrderTest {
    private val history = listOf("a:" to "A", "b:" to "B", "c:" to "C", "d:" to "D")

    @Test fun channelBouquetPrefersLastWatchedVisibleBouquetThenFirstVisibleWithChannel() {
        val members = mapOf("kino" to setOf("X"), "ogolny" to setOf("X", "Y"), "sport" to setOf("X"))
        val has = { b: String, k: String -> members[b]?.contains(k) == true }
        assertEquals("sport", HistoryOrder.bouquetOf("X", "sport", listOf("kino", "ogolny", "sport"), has))
        assertEquals("kino", HistoryOrder.bouquetOf("X", "sport", listOf("kino", "ogolny"), has))
        assertEquals("ogolny", HistoryOrder.bouquetOf("y:", "kino", listOf("kino", "ogolny"), has))
        assertEquals(null, HistoryOrder.bouquetOf("y:", "ogolny", listOf("kino", "sport"), has))
    }

    @Test fun hiddenBouquetChannelsLeaveHistoryExceptWatchedAndPip() {
        val visible = setOf("A", "C")
        val rows = HistoryOrder.visibleOnly(history, setOf("B")) { OpenWebif.key(it) in visible }
        assertEquals(listOf("a:", "b:", "c:"), rows.map { it.first })
    }

    @Test fun placesEarlierViewingAboveCurrentAndPipBelowInSlotOrder() {
        val watching = listOf(
            "current:" to "Current",
            "buffered:" to "Buffered",
            "older:" to "Older",
            "pip2:" to "PiP 2",
            "pip1:" to "PiP 1",
        )
        val display = HistoryOrder.display(
            watching,
            "current:" to "Current",
            listOf("pip1:" to "PiP 1", "pip2:" to "PiP 2"),
        )
        assertEquals(
            listOf("older:", "buffered:", "current:", "pip1:", "pip2:"),
            display.map { it.first },
        )
        assertEquals(2, HistoryOrder.selectedIndex(display.map { it.first }, "current:"))
    }

    @Test fun appendsOnlyNewPipChannelsAndRespectsHistoryLimit() {
        assertEquals(history, HistoryOrder.append(history, " B ", "renamed", 4))
        assertEquals(listOf("a:", "b:", "c:", "e:"),
            HistoryOrder.append(history, "e:", "E", 4).map { it.first })
        assertEquals(history, HistoryOrder.append(history, "", "empty", 4))
    }

    @Test fun keepsSelectedChannelAfterStateChanges() {
        val display = HistoryOrder.display(history, "b:" to "B", listOf("a:" to "A"))
        assertEquals(listOf("d:", "c:", "b:", "a:"), display.map { it.first })
        assertEquals(2, HistoryOrder.selectedIndex(display.map { it.first }, "B"))
        assertEquals(0, HistoryOrder.selectedIndex(display.map { it.first }, "missing"))
    }
}
