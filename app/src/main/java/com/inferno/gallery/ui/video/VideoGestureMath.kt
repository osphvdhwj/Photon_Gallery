package com.inferno.gallery.ui.video

import kotlin.math.abs
import kotlin.math.min

/**
 * Pure math helpers for full-screen video gestures. Keeping these independent from Media3 and
 * Android views makes the clamping and direction rules easy to unit test.
 */
object VideoGestureMath {
    const val LONG_PRESS_BOOST_MS = 450L
    const val TEMP_BOOST_SPEED = 2f
    const val MAX_SEEK_SPAN_MS = 120_000L
    const val GESTURE_SENSITIVITY = 1.5f

    /** Full-width horizontal swipe seeks at most two minutes, never more than the video length. */
    fun seekDeltaMs(durationMs: Long, dragFraction: Float): Long {
        val span = min(durationMs.coerceAtLeast(0L), MAX_SEEK_SPAN_MS)
        return (dragFraction.coerceIn(-1f, 1f) * GESTURE_SENSITIVITY * span)
            .coerceIn(-span.toFloat(), span.toFloat()).toLong()
    }

    fun seekPreviewMs(startPositionMs: Long, durationMs: Long, dragFraction: Float): Long {
        val safeDuration = durationMs.coerceAtLeast(0L)
        val start = startPositionMs.coerceIn(0L, safeDuration)
        return (start + seekDeltaMs(safeDuration, dragFraction)).coerceIn(0L, safeDuration)
    }

    /** Dragging up (negative dragY) raises brightness. */
    fun adjustBrightness(startFraction: Float, dragY: Float, heightPx: Float): Float {
        if (heightPx <= 0f) return startFraction.coerceIn(0f, 1f)
        return (startFraction - (dragY / heightPx) * GESTURE_SENSITIVITY).coerceIn(0f, 1f)
    }

    /** Dragging up (negative dragY) raises volume. */
    fun adjustVolume(startFraction: Float, dragY: Float, heightPx: Float): Float =
        adjustBrightness(startFraction, dragY, heightPx)

    fun isHorizontalIntent(dx: Float, dy: Float): Boolean = abs(dx) > abs(dy)
}
