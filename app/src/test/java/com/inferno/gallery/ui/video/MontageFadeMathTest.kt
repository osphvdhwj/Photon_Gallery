package com.inferno.gallery.ui.video

import org.junit.Assert.assertEquals
import org.junit.Test

class MontageFadeMathTest {
    @Test
    fun fadesInAndOutThroughBlack() {
        assertEquals(255, MontageFadeMath.alphaAt(0L, 4_000L, 350L))
        assertEquals(0, MontageFadeMath.alphaAt(350L, 4_000L, 350L))
        assertEquals(0, MontageFadeMath.alphaAt(3_650L, 4_000L, 350L))
        assertEquals(255, MontageFadeMath.alphaAt(4_000L, 4_000L, 350L))
    }

    @Test
    fun handlesShortClipsWithoutOverlappingFadeWindows() {
        assertEquals(255, MontageFadeMath.alphaAt(0L, 400L, 500L))
        assertEquals(0, MontageFadeMath.alphaAt(200L, 400L, 500L))
        assertEquals(255, MontageFadeMath.alphaAt(400L, 400L, 500L))
    }

    @Test
    fun fadeAlphaIsLinearAndClampedToTheClipTimeline() {
        assertEquals(128, MontageFadeMath.alphaAt(175L, 4_000L, 350L))
        assertEquals(128, MontageFadeMath.alphaAt(3_825L, 4_000L, 350L))
        assertEquals(255, MontageFadeMath.alphaAt(-100L, 4_000L, 350L))
        assertEquals(255, MontageFadeMath.alphaAt(5_000L, 4_000L, 350L))
    }

    @Test
    fun disabledFadeIsTransparentAtEveryTimestamp() {
        assertEquals(0, MontageFadeMath.alphaAt(0L, 4_000L, 0L))
        assertEquals(0, MontageFadeMath.alphaAt(2_000L, 4_000L, 0L))
    }
}
