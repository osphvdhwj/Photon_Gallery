package com.inferno.gallery.data

/**
 * Thread-safe signal used by thumbnail fetchers to choose a lower-cost decode path while the
 * gallery is moving. Requests are not artificially delayed: visible cells can load immediately,
 * while fast scrolling prefers cached MediaStore thumbnails over per-file sharp decodes.
 */
object ThumbnailScrollThrottle {
    @Volatile
    var isFastScrolling: Boolean = false
}
