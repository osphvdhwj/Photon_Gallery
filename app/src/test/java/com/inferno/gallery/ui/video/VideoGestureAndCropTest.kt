package com.inferno.gallery.ui.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoGestureAndCropTest {

    @Test
    fun gestureSensitivityReachesVolumeTargetsWithShorterSwipes() {
        assertEquals(0.125f, VideoGestureMath.adjustVolume(0.5f, 250f, 1000f), 0.001f)
    }

    @Test
    fun horizontalSwipesAreReservedForMediaPaging() {
        assertEquals(
            VideoGestureMath.GESTURE_NONE,
            VideoGestureMath.classifyVerticalGesture(120f, 20f, 100f, 300f)
        )
    }

    @Test
    fun verticalGestureZonesAreSeparatedIntoThreeAreas() {
        assertEquals(
            VideoGestureMath.GESTURE_BRIGHTNESS,
            VideoGestureMath.classifyVerticalGesture(0f, -80f, 40f, 300f)
        )
        assertEquals(
            VideoGestureMath.GESTURE_INFO,
            VideoGestureMath.classifyVerticalGesture(0f, -80f, 150f, 300f)
        )
        assertEquals(
            VideoGestureMath.GESTURE_VOLUME,
            VideoGestureMath.classifyVerticalGesture(0f, -80f, 260f, 300f)
        )
        assertEquals(
            VideoGestureMath.GESTURE_NONE,
            VideoGestureMath.classifyVerticalGesture(0f, 80f, 150f, 300f)
        )
    }

    @Test
    fun verticalDragUpIncreasesBrightnessAndVolume() {
        assertEquals(0.875f, VideoGestureMath.adjustBrightness(0.5f, -250f, 1000f), 0.001f)
        assertEquals(0.125f, VideoGestureMath.adjustVolume(0.5f, 250f, 1000f), 0.001f)
        assertEquals(1f, VideoGestureMath.adjustBrightness(0.9f, -1000f, 1000f), 0.001f)
        assertEquals(0f, VideoGestureMath.adjustVolume(0.1f, 1000f, 1000f), 0.001f)
    }

    @Test
    fun axisIntentPrefersLargerDelta() {
        assertTrue(VideoGestureMath.isHorizontalIntent(120f, 20f))
        assertFalse(VideoGestureMath.isHorizontalIntent(10f, 80f))
    }

    private fun frame(width: Int, height: Int, barPx: Int, active: Int = 0xFF4488CC.toInt()): IntArray {
        val pixels = IntArray(width * height) { active }
        for (y in 0 until height) {
            for (x in 0 until barPx) {
                pixels[y * width + x] = 0xFF000000.toInt()
                pixels[y * width + (width - 1 - x)] = 0xFF000000.toInt()
            }
        }
        return pixels
    }

    @Test
    fun detectsSymmetricDarkBarsWithSafetyMargin() {
        val width = 160
        val height = 90
        val bar = 50 // vertical video pillarboxed inside 16:9
        val detected = AutoCropDetector.detectFrame(frame(width, height, bar), width, height)
        assertTrue(detected.isSignificant)
        // Detected edge is the bar minus the small safety margin.
        assertEquals(50f / 160f - 0.005f, detected.left, 0.002f)
        assertEquals(detected.left, detected.right, 0.0001f)
        assertEquals(0f, detected.top, 0.0001f)
    }

    @Test
    fun darkSceneIsNotCropped() {
        val width = 80
        val height = 60
        val pixels = IntArray(width * height) { 0xFF080808.toInt() } // nearly black frame
        val detected = AutoCropDetector.detectFrame(pixels, width, height)
        assertTrue(detected.isNone)
    }

    @Test
    fun ordinaryFullFrameIsNotCropped() {
        val width = 80
        val height = 60
        val pixels = IntArray(width * height) { i ->
            val v = 60 + ((i * 7) % 150)
            (0xFF000000.toInt()) or (v shl 16) or (v shl 8) or v
        }
        val detected = AutoCropDetector.detectFrame(pixels, width, height)
        assertTrue(detected.isNone)
    }

    @Test
    fun combineSamplesRequiresConsistentBars() {
        val all = listOf(
            CropInsets(0.3f, 0f, 0.3f, 0f),
            CropInsets(0.28f, 0f, 0.28f, 0f),
            CropInsets(0.3f, 0f, 0.3f, 0f)
        )
        val combined = AutoCropDetector.combineSamples(all)
        assertEquals(0.28f, combined.left, 0.0001f)
        assertEquals(0.28f, combined.right, 0.0001f)

        val oneFrameWithoutBars = all + CropInsets.None
        assertEquals(CropInsets.None, AutoCropDetector.combineSamples(oneFrameWithoutBars))
    }

    @Test
    fun solidColourFrameIsNotCropped() {
        val width = 160
        val height = 90
        val pixels = IntArray(width * height) { 0xFF4488CC.toInt() }
        val detected = AutoCropDetector.detectFrame(pixels, width, height)
        assertTrue(detected.isNone)
    }

    @Test
    fun solidSideBarsAreCroppedButSolidPictureIsKept() {
        val width = 160
        val height = 90
        val bar = 30
        val barColour = 0xFF203040.toInt()
        val pixels = IntArray(width * height) { 0xFF4488CC.toInt() }
        for (y in 0 until height) {
            for (x in 0 until bar) {
                pixels[y * width + x] = barColour
                pixels[y * width + (width - 1 - x)] = barColour
            }
        }
        val detected = AutoCropDetector.detectFrame(pixels, width, height)
        assertTrue(detected.isSignificant)
        assertEquals(30f / 160f - 0.005f, detected.left, 0.002f)
        assertEquals(detected.left, detected.right, 0.0001f)
    }

    @Test
    fun cropAspectMultiplierMatchesVisibleRegion() {
        val crop = CropInsets(0.25f, 0.1f, 0.25f, 0.1f)
        assertEquals((0.5f / 0.8f), crop.aspectMultiplier, 0.0001f)
    }
}
