package com.inferno.gallery.ui.video

import kotlin.math.abs

/**
 * Pure math helpers for full-screen video gestures. Keeping these independent from Media3 and
 * Android views makes the clamping and direction rules easy to unit test.
 */
object VideoGestureMath {
    const val LONG_PRESS_BOOST_MS = 450L
    const val TEMP_BOOST_SPEED = 2f
    const val GESTURE_SENSITIVITY = 1.5f

    /** Dragging up (negative dragY) raises brightness. */
    fun adjustBrightness(startFraction: Float, dragY: Float, heightPx: Float): Float {
        if (heightPx <= 0f) return startFraction.coerceIn(0f, 1f)
        return (startFraction - (dragY / heightPx) * GESTURE_SENSITIVITY).coerceIn(0f, 1f)
    }

    /** Dragging up (negative dragY) raises volume. */
    fun adjustVolume(startFraction: Float, dragY: Float, heightPx: Float): Float =
        adjustBrightness(startFraction, dragY, heightPx)

    const val GESTURE_NONE = 0
    const val GESTURE_BRIGHTNESS = 1
    const val GESTURE_VOLUME = 2
    const val GESTURE_INFO = 3

    fun isHorizontalIntent(dx: Float, dy: Float): Boolean = abs(dx) > abs(dy)

    /**
     * Horizontal intent is reserved for the media pager. Vertical controls occupy the outer
     * thirds, while an upward swipe in the center opens media information.
     */
    fun classifyVerticalGesture(dx: Float, dy: Float, startX: Float, width: Float): Int {
        if (isHorizontalIntent(dx, dy) || width <= 0f || dy >= 0f) {
            return if (isHorizontalIntent(dx, dy)) GESTURE_NONE else {
                when {
                    startX < width / 3f -> GESTURE_BRIGHTNESS
                    startX >= width * 2f / 3f -> GESTURE_VOLUME
                    else -> GESTURE_NONE
                }
            }
        }
        return when {
            startX < width / 3f -> GESTURE_BRIGHTNESS
            startX >= width * 2f / 3f -> GESTURE_VOLUME
            else -> GESTURE_INFO
        }
    }
}
