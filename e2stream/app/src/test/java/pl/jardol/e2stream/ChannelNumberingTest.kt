package pl.jardol.e2stream

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ChannelNumberingTest {
    private lateinit var prefs: Prefs

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("e2stream", Context.MODE_PRIVATE).edit().clear().commit()
        prefs = Prefs(context)
    }

    private fun channels(n: Int, prefix: String = "c") = (1..n).map { Channel(it + 500, "$prefix$it", "1:0:1:$it:0:0:0:0:0:0:") }

    @Test
    fun savedOrderKeepsNewItemsAfterTheirNaturalPredecessor() {
        val decoder = listOf("A", "B", "C", "D")
        assertEquals(decoder, ChannelNumbering.ordered(decoder, emptyList()) { it })
        assertEquals(listOf("C", "A", "B", "D"), ChannelNumbering.ordered(decoder, listOf("C", "A", "B", "D")) { it })
        // „D” nowy na dekoderze: zostaje za „C”, nie trafia na koniec za bukiety wirtualne
        assertEquals(listOf("C", "D", "A", HIST_BOUQUET, "B"),
            ChannelNumbering.ordered(listOf("A", "B", "C", "D", HIST_BOUQUET), listOf("C", "A", HIST_BOUQUET, "B")) { it })
        // bukiet usunięty z dekodera znika z listy
        assertEquals(listOf("B", "A"), ChannelNumbering.ordered(listOf("A", "B"), listOf("X", "B", "A")) { it })
    }

    @Test
    fun virtualBouquetsCanMoveButHaveNoNumber() {
        val order = ChannelNumbering.orderedRefs(listOf("A", "B", "C"), listOf(HIST_BOUQUET, "C", REC_BOUQUET, "A", "B"))
        assertEquals(listOf(HIST_BOUQUET, "C", REC_BOUQUET, REC_LOCAL_BOUQUET, "A", "B"), order)
        assertEquals(mapOf("C" to 1, "A" to 2, "B" to 3), ChannelNumbering.bouquetNumbers(order))
    }

    @Test
    fun stepFollowsModeAndLargestBouquet() {
        assertEquals(100, ChannelNumbering.step(ChannelNumbering.AUTO, listOf(30, 99)))
        assertEquals(1000, ChannelNumbering.step(ChannelNumbering.AUTO, listOf(30, 100)))
        assertEquals(100, ChannelNumbering.step(ChannelNumbering.AUTO, emptyList()))
        assertEquals(100, ChannelNumbering.step(ChannelNumbering.RANGE_100, listOf(500)))
        assertEquals(1000, ChannelNumbering.step(ChannelNumbering.RANGE_1000, listOf(5)))
        assertEquals(0, ChannelNumbering.step(ChannelNumbering.DECODER, listOf(5)))
    }

    @Test
    fun numbersAndLookupRoundTrip() {
        assertEquals(101, ChannelNumbering.number(1, 1, 100))
        assertEquals(130, ChannelNumbering.number(1, 30, 100))
        assertEquals(2001, ChannelNumbering.number(2, 1, 1000))
        assertEquals(0, ChannelNumbering.number(1, 100, 100))      // poza zakresem — bez numeru
        assertEquals(0, ChannelNumbering.number(0, 1, 100))
        assertEquals(1 to 30, ChannelNumbering.lookup(130, 100))
        assertEquals(12 to 5, ChannelNumbering.lookup(12005, 1000))
        assertNull(ChannelNumbering.lookup(100, 100))
        assertNull(ChannelNumbering.lookup(99, 100))
        assertNull(ChannelNumbering.lookup(130, 0))
    }

    @Test
    fun applyNumbersByConfiguredBouquetOrderIncludingHiddenOnes() {
        prefs.knownBouquets = listOf("A", "B", "C")
        prefs.bouquetOrder = listOf("C", HIST_BOUQUET, "A", "B")
        prefs.hiddenBouquets = setOf("C")
        val a = ChannelNumbering.apply(prefs, "A", channels(30))
        assertEquals(201, a.first().num)
        assertEquals(230, a.last().num)
        assertEquals("230   c30", ChannelNumbering.title(a.last()))
        assertEquals("C", ChannelNumbering.bouquetRef(prefs, 1))
        assertEquals("B", ChannelNumbering.bouquetRef(prefs, 3))
        assertNull(ChannelNumbering.bouquetRef(prefs, 4))
    }

    @Test
    fun autoModeSwitchesAllBouquetsToThousandsWhenOneHasMoreThan99Channels() {
        prefs.knownBouquets = listOf("A", "B")
        val a = ChannelNumbering.apply(prefs, "A", channels(30))
        assertEquals(101, a.first().num)
        ChannelNumbering.apply(prefs, "B", channels(120))
        assertEquals(1000, ChannelNumbering.step(prefs))
        ChannelNumbering.apply(prefs, "A", a)
        assertEquals(1001, a.first().num)
        // liczby kanałów bukietów spoza dekodera nie zmieniają zakresu
        prefs.knownBouquets = listOf("A")
        assertEquals(100, ChannelNumbering.step(prefs))
    }

    @Test
    fun autoModeUsesOnlyVisibleBouquetCounts() {
        prefs.knownBouquets = listOf("A", "B", "C")
        prefs.setBouquetCount("A", 50)
        prefs.setBouquetCount("B", 128)
        prefs.setBouquetCount("C", 25)
        prefs.hiddenBouquets = setOf("B")
        assertEquals(100, ChannelNumbering.step(prefs))

        prefs.hiddenBouquets = emptySet()
        assertEquals(1000, ChannelNumbering.step(prefs))

        prefs.hiddenBouquets = setOf("A", "B", "C")
        assertEquals(1000, ChannelNumbering.step(prefs))
    }

    @Test
    fun decoderModeRestoresReceiverNumbersAndVirtualListsStayUnnumbered() {
        prefs.knownBouquets = listOf("A")
        val a = ChannelNumbering.apply(prefs, "A", channels(3))
        assertEquals(101, a.first().num)
        prefs.channelNumbering = ChannelNumbering.DECODER
        ChannelNumbering.apply(prefs, "A", a)
        assertEquals(listOf(501, 502, 503), a.map { it.num })
        val history = listOf(Channel(0, "h", "1:0:1:9:0:0:0:0:0:0:"))
        ChannelNumbering.apply(prefs, HIST_BOUQUET, history)
        assertEquals("", ChannelNumbering.label(history.first()))
        assertEquals("h", ChannelNumbering.title(history.first()))
    }
}
