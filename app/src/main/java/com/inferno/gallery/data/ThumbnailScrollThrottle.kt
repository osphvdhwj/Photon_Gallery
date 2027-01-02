package com.inferno.gallery.data

/**
 * Thread-safe signal set by the native fast scroller.
 *
 * While the user is scrubbing, thumbnail requests use the MediaStore provider cache instead
 * of performing an additional per-file ImageDecoder pass. Visible requests are never delayed;
 * normal sharp decoding resumes after fast scrolling settles.
 */
object ThumbnailScrollThrottle {
    @Volatile
    var isFastScrolling: Boolean = false
}
