package pl.jardol.e2stream.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

class BouquetOrderTest {
    private val a = Bouquet("A", "a")
    private val b = Bouquet("B", "b")
    private val c = Bouquet("C", "c")

    @Test
    fun savedOrderRetainsNewBouquetsNearTheirNaturalPredecessor() {
        assertEquals(listOf(c, a, b), BouquetOrder.arrange(listOf(a, b, c), listOf("c", "a", "missing")))
        assertEquals(listOf(a, b, c), BouquetOrder.arrange(listOf(a, b, c), emptyList()))
    }

    @Test
    fun movesRespectBoundariesAndPersistAcrossBackup() {
        val moved = BouquetOrder.move(listOf(a, b, c), "b", -1)
        assertEquals(listOf("b", "a", "c"), moved)
        assertEquals(moved, BouquetOrder.move(listOf(b, a, c), "b", -1))
        val config = SettingsBackup.restore(DesktopConfig(), SettingsBackup.backup(DesktopConfig(bouquetOrder = moved))).config
        assertEquals(moved, config.bouquetOrder)
    }

    @Test
    fun numberingUsesVisibleCountsAndCanBeReversed() {
        val small = listOf(Channel(31, "A", "a"), Channel(42, "B", "b"))
        assertEquals(small, ChannelNumbering.apply(small, 0, 0))
        assertEquals(100, ChannelNumbering.step("auto", listOf(99, 2)))
        assertEquals(1000, ChannelNumbering.step("auto", listOf(100, 2)))
        assertEquals(listOf(201, 202), ChannelNumbering.apply(small, 1, 100).map { it.number })
        assertEquals(1 to 1, ChannelNumbering.target(202, 100))
        assertEquals(null, ChannelNumbering.target(200, 100))
        assertEquals(0, ChannelNumbering.apply(List(100) { Channel(it + 1, "A", "$it") }, 0, 100).last().number)
    }
}
