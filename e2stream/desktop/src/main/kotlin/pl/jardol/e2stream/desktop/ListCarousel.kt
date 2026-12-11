package pl.jardol.e2stream.desktop

internal fun useCarousel(count: Int, canScrollForward: Boolean, canScrollBackward: Boolean): Boolean =
    count > 1 && (canScrollForward || canScrollBackward)
