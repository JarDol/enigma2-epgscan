package pl.jardol.e2stream.desktop

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ListCarouselTest {
    @Test
    fun carouselOnlyWhenListExceedsViewport() {
        assertFalse(useCarousel(5, false, false))
        assertTrue(useCarousel(6, true, false))
        assertTrue(useCarousel(6, false, true))
        assertFalse(useCarousel(1, true, false))
    }
}
