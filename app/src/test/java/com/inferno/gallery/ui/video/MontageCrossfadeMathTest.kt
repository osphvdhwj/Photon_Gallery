package com.inferno.gallery.ui.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MontageCrossfadeMathTest {
    @Test
    fun buildsOverlappingTimelineWithoutNegativeClipOffsets() {
        val timeline = MontageCrossfadeMath.buildTimeline(
            clipDurationsMs = listOf(4_000L, 3_000L, 2_000L),
            requestedFadeDurationMs = 350L
        )

        assertEquals(listOf(0L, 3_650L, 6_300L), timeline.clipStartOffsetsMs)
        assertEquals(listOf(350L, 350L), timeline.transitionDurationsMs)
        assertEquals(8_300L, timeline.totalDurationMs)
    }

    @Test
    fun capsTransitionsToHalfOfTheShortestAdjacentClip() {
        val timeline = MontageCrossfadeMath.buildTimeline(
            clipDurationsMs = listOf(300L, 120L, 1_000L),
            requestedFadeDurationMs = 500L
        )

        assertEquals(listOf(0L, 240L, 300L), timeline.clipStartOffsetsMs)
        assertEquals(listOf(60L, 60L), timeline.transitionDurationsMs)
        assertEquals(1_300L, timeline.totalDurationMs)
    }

    @Test
    fun disabledCrossfadeProducesAContinuousNonOverlappingTimeline() {
        val timeline = MontageCrossfadeMath.buildTimeline(
            clipDurationsMs = listOf(1_000L, 2_000L, 500L),
            requestedFadeDurationMs = 0L
        )

        assertEquals(listOf(0L, 1_000L, 3_000L), timeline.clipStartOffsetsMs)
        assertEquals(listOf(0L, 0L), timeline.transitionDurationsMs)
        assertEquals(3_500L, timeline.totalDurationMs)
    }

    @Test
    fun compositorAlphaFadesOnlyAtTheEndOfEachClip() {
        assertEquals(0f, MontageCrossfadeMath.alphaScaleAt(999L, 1_000L, 4_000L, 350L), 0f)
        assertEquals(1f, MontageCrossfadeMath.alphaScaleAt(1_000L, 1_000L, 4_000L, 350L), 0f)
        assertEquals(1f, MontageCrossfadeMath.alphaScaleAt(4_650L, 1_000L, 4_000L, 350L), 0f)
        assertEquals(0.5f, MontageCrossfadeMath.alphaScaleAt(4_825L, 1_000L, 4_000L, 350L), 0.001f)
        assertEquals(0f, MontageCrossfadeMath.alphaScaleAt(5_000L, 1_000L, 4_000L, 350L), 0f)
        assertEquals(0f, MontageCrossfadeMath.alphaScaleAt(5_100L, 1_000L, 4_000L, 350L), 0f)
    }

    @Test
    fun audioEnvelopeFadesInAndOutAtTheClipBoundaries() {
        assertEquals(
            0f,
            MontageCrossfadeMath.audioGainAt(0L, 4_000L, 350L, 350L, 1f),
            0f
        )
        assertEquals(
            0.5f,
            MontageCrossfadeMath.audioGainAt(175L, 4_000L, 350L, 350L, 1f),
            0.001f
        )
        assertEquals(
            1f,
            MontageCrossfadeMath.audioGainAt(2_000L, 4_000L, 350L, 350L, 1f),
            0f
        )
        assertEquals(
            0.5f,
            MontageCrossfadeMath.audioGainAt(3_825L, 4_000L, 350L, 350L, 1f),
            0.001f
        )
        assertEquals(
            0f,
            MontageCrossfadeMath.audioGainAt(4_000L, 4_000L, 350L, 350L, 1f),
            0f
        )
    }

    @Test
    fun audioEnvelopeHonorsBaseVolumeAndNoTransitionMode() {
        assertEquals(
            0.65f,
            MontageCrossfadeMath.audioGainAt(1_000L, 4_000L, 0L, 0L, 0.65f),
            0f
        )
        assertEquals(
            0f,
            MontageCrossfadeMath.audioGainAt(0L, 0L, 350L, 350L, 1f),
            0f
        )
    }

    @Test
    fun timelineContainsOnlyNonNegativeDurations() {
        val timeline = MontageCrossfadeMath.buildTimeline(
            clipDurationsMs = listOf(1L, 1L, 1L),
            requestedFadeDurationMs = Long.MAX_VALUE
        )
        assertTrue(timeline.clipStartOffsetsMs.all { it >= 0L })
        assertTrue(timeline.transitionDurationsMs.all { it >= 0L })
    }
}
