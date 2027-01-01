package com.inferno.gallery.ui.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoStabilizationMathTest {
    @Test
    fun estimatesGlobalTranslationBetweenFrames() {
        val width = 48
        val height = 32
        val previous = IntArray(width * height) { index ->
            val x = index % width
            val y = index / width
            (x * 31 + y * 17 + x * y * 3) and 0xFF
        }
        val current = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val sourceX = x - 2
                current[y * width + x] =
                    if (sourceX in 0 until width) previous[y * width + sourceX] else 0
            }
        }

        val translation = VideoStabilizationMath.estimateTranslation(
            previous = previous,
            current = current,
            width = width,
            height = height,
            maxShift = 4
        )
        assertEquals(2, translation.first)
        assertEquals(0, translation.second)
    }

    @Test
    fun identicalFramesHaveNoEstimatedMovement() {
        val frame = IntArray(64 * 36) { (it * 13) and 0xFF }
        assertEquals(
            0 to 0,
            VideoStabilizationMath.estimateTranslation(frame, frame.copyOf(), 64, 36)
        )
    }

    @Test
    fun movingAverageReducesAHighFrequencyShakeSpike() {
        val smoothed = VideoStabilizationMath.smoothPath(
            listOf(0f, 0f, 12f, 0f, 0f),
            radius = 1
        )
        assertEquals(4f, smoothed[2], 0.001f)
        assertTrue(smoothed[2] < 12f)
    }
}
