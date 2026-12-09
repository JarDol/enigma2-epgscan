package pl.jardol.e2stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistorySectionsTest {
    @Test fun historyIsAlwaysVisibleAndRecordingsFollowSavedOrderAndVisibility() {
        assertEquals(
            listOf(REC_LOCAL_BOUQUET, HIST_BOUQUET),
            HistorySections.visible(
                listOf(REC_LOCAL_BOUQUET, HIST_BOUQUET, REC_BOUQUET),
                setOf(HIST_BOUQUET, REC_BOUQUET),
            ),
        )
    }

    @Test fun sectionNavigationWrapsAndSkipsHiddenSections() {
        val visible = HistorySections.visible(HistorySections.DEFAULT_ORDER, setOf(REC_BOUQUET))
        assertEquals(REC_LOCAL_BOUQUET, HistorySections.next(visible, HIST_BOUQUET, -1))
        assertEquals(HIST_BOUQUET, HistorySections.next(visible, REC_LOCAL_BOUQUET, 1))
    }

    @Test fun bouquetVisibilityCannotHideTheLastTvBouquet() {
        val entries = listOf(
            Bouquet("TV", "tv"),
            Bouquet("Movies", "movies"),
            Bouquet("Recordings", REC_BOUQUET),
        )
        assertFalse(HistorySections.canHideLastTvBouquet(entries, setOf("movies"), "tv"))
        assertTrue(HistorySections.canHideLastTvBouquet(entries, emptySet(), "tv"))
        assertTrue(HistorySections.canHideLastTvBouquet(entries, emptySet(), REC_BOUQUET))
    }
}
