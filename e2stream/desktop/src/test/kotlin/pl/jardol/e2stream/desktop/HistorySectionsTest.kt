package pl.jardol.e2stream.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

class HistorySectionsTest {
    @Test
    fun historyRemainsVisibleAndStepsWrap() {
        val order = listOf(LOCAL_REC_BOUQUET, HistorySections.HISTORY, REC_BOUQUET)
        val hidden = setOf(HistorySections.HISTORY, REC_BOUQUET)
        assertEquals(listOf(LOCAL_REC_BOUQUET, HistorySections.HISTORY), HistorySections.visible(order, hidden))
        assertEquals(HistorySections.HISTORY, HistorySections.next(order, hidden, LOCAL_REC_BOUQUET, -1))
        assertEquals(LOCAL_REC_BOUQUET, HistorySections.next(order, hidden, HistorySections.HISTORY, 1))
    }
}
