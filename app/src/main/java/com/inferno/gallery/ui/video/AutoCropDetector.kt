package com.inferno.gallery.ui.video

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri

/**
 * Fractions cropped from each edge of the decoded video frame.
 * Values are always symmetric (left == right, top == bottom) so a centered ZOOM crop in
 * PlayerView removes exactly the detected bars without moving the active image off-centre.
 */
data class CropInsets(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 0f,
    val bottom: Float = 0f
) {
    val isNone: Boolean get() = left <= 0f && top <= 0f && right <= 0f && bottom <= 0f

    /** Multiplier applied to the container aspect ratio to frame only the active region. */
    val aspectMultiplier: Float
        get() {
            val w = (1f - left - right).coerceIn(0.05f, 1f)
            val h = (1f - top - bottom).coerceIn(0.05f, 1f)
            return w / h
        }

    val isSignificant: Boolean
        get() = (left + right) >= MIN_TOTAL || (top + bottom) >= MIN_TOTAL

    companion object {
        const val MIN_TOTAL = 0.06f
        val None = CropInsets()
    }
}

/**
 * Conservative playback-time detector for dark or solid-colour bars around a video.
 *
 * It samples a few frames off the main thread and only crops a border that is present in every
 * sampled frame. It does not attempt to understand arbitrary static backgrounds; those remain
 * a documented limitation.
 */
object AutoCropDetector {
    private const val DARK_LUMA = 20
    private const val UNIFORM_CHANNEL_RANGE = 6
    private const val MIN_EDGE_FRACTION = 0.02f
    private const val MAX_EDGE_FRACTION = 0.45f
    private const val MIN_ACTIVE_FRACTION = 0.25f
    private const val SAFETY_MARGIN_FRACTION = 0.005f
    private const val MAX_FRAME_DARK_FRACTION = 0.85f
    private const val SAMPLE_WIDTH = 160
    private const val MAX_CACHE_ENTRIES = 64

    private val cache = object : LinkedHashMap<String, CropInsets>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CropInsets>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    fun clearCache() {
        synchronized(cache) { cache.clear() }
    }

    /**
     * Detects bars from a decoded ARGB frame. Returns symmetric insets with a small safety margin.
     */
    fun detectFrame(pixels: IntArray, width: Int, height: Int): CropInsets {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return CropInsets.None

        fun luma(color: Int): Int {
            val r = (color shr 16) and 0xFF
            val g = (color shr 8) and 0xFF
            val b = color and 0xFF
            return (r * 299 + g * 587 + b * 114) / 1000
        }

        var darkPixels = 0
        for (i in 0 until width * height) {
            if (luma(pixels[i]) <= DARK_LUMA) darkPixels++
        }
        // A legitimately dark scene must never be treated as bars on all sides.
        if (darkPixels.toFloat() / (width * height).toFloat() >= MAX_FRAME_DARK_FRACTION) {
            return CropInsets.None
        }

        fun columnIsBackground(x: Int): Boolean {
            var dark = 0
            var minR = 255; var maxR = 0
            var minG = 255; var maxG = 0
            var minB = 255; var maxB = 0
            for (y in 0 until height) {
                val c = pixels[y * width + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (luma(c) <= DARK_LUMA) dark++
                if (r < minR) minR = r; if (r > maxR) maxR = r
                if (g < minG) minG = g; if (g > maxG) maxG = g
                if (b < minB) minB = b; if (b > maxB) maxB = b
            }
            if (dark >= (height * 0.99f).toInt()) return true
            return (maxR - minR) <= UNIFORM_CHANNEL_RANGE &&
                (maxG - minG) <= UNIFORM_CHANNEL_RANGE &&
                (maxB - minB) <= UNIFORM_CHANNEL_RANGE
        }

        fun rowIsBackground(y: Int): Boolean {
            var dark = 0
            var minR = 255; var maxR = 0
            var minG = 255; var maxG = 0
            var minB = 255; var maxB = 0
            val rowStart = y * width
            for (x in 0 until width) {
                val c = pixels[rowStart + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (luma(c) <= DARK_LUMA) dark++
                if (r < minR) minR = r; if (r > maxR) maxR = r
                if (g < minG) minG = g; if (g > maxG) maxG = g
                if (b < minB) minB = b; if (b > maxB) maxB = b
            }
            if (dark >= (width * 0.99f).toInt()) return true
            return (maxR - minR) <= UNIFORM_CHANNEL_RANGE &&
                (maxG - minG) <= UNIFORM_CHANNEL_RANGE &&
                (maxB - minB) <= UNIFORM_CHANNEL_RANGE
        }

        val maxEdgePx = (width * MAX_EDGE_FRACTION).toInt().coerceAtLeast(1)
        val minEdgePx = (width * MIN_EDGE_FRACTION).toInt().coerceAtLeast(1)
        var leftPx = 0
        while (leftPx < maxEdgePx && columnIsBackground(leftPx)) leftPx++
        var rightPx = 0
        while (rightPx < maxEdgePx && columnIsBackground(width - 1 - rightPx)) rightPx++

        val maxTopPx = (height * MAX_EDGE_FRACTION).toInt().coerceAtLeast(1)
        val minTopPx = (height * MIN_EDGE_FRACTION).toInt().coerceAtLeast(1)
        var topPx = 0
        while (topPx < maxTopPx && rowIsBackground(topPx)) topPx++
        var bottomPx = 0
        while (bottomPx < maxTopPx && rowIsBackground(height - 1 - bottomPx)) bottomPx++

        val activeWidth = width - leftPx - rightPx
        if (activeWidth < width * MIN_ACTIVE_FRACTION) {
            leftPx = 0; rightPx = 0
        }
        val activeHeight = height - topPx - bottomPx
        if (activeHeight < height * MIN_ACTIVE_FRACTION) {
            topPx = 0; bottomPx = 0
        }

        // Center the crop: only the smaller of the two detected borders is removed on both sides.
        val sidePx = minOf(leftPx, rightPx).takeIf { it >= minEdgePx } ?: 0
        val verticalPx = minOf(topPx, bottomPx).takeIf { it >= minTopPx } ?: 0

        val sideFraction = (sidePx.toFloat() / width.toFloat() - SAFETY_MARGIN_FRACTION).coerceAtLeast(0f)
        val verticalFraction = (verticalPx.toFloat() / height.toFloat() - SAFETY_MARGIN_FRACTION).coerceAtLeast(0f)
        val result = CropInsets(sideFraction, verticalFraction, sideFraction, verticalFraction)
        return if (result.isSignificant) result else CropInsets.None
    }

    /** A border is used only when every sampled frame agrees on it (take the smallest). */
    fun combineSamples(samples: List<CropInsets>): CropInsets {
        if (samples.isEmpty()) return CropInsets.None
        val side = samples.minOf { it.left }
        val vertical = samples.minOf { it.top }
        val result = CropInsets(side, vertical, side, vertical)
        return if (result.isSignificant) result else CropInsets.None
    }

    fun detectVideo(context: Context, uri: Uri, sampleCount: Int = 3): CropInsets {
        val key = uri.toString()
        synchronized(cache) { cache[key]?.let { return it } }

        val result = runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val durationMs = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                val fractions = listOf(0.12f, 0.5f, 0.88f).take(sampleCount.coerceIn(1, 3))
                val samples = mutableListOf<CropInsets>()
                for (fraction in fractions) {
                    val timeUs = (durationMs * fraction * 1000L).toLong()
                    val frame = retriever.getFrameAtTime(
                        timeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    ) ?: continue
                    try {
                        val targetHeight = (SAMPLE_WIDTH * frame.height / frame.width.coerceAtLeast(1))
                            .coerceAtLeast(1)
                        val scaled = Bitmap.createScaledBitmap(frame, SAMPLE_WIDTH, targetHeight, true)
                        try {
                            val pixels = IntArray(scaled.width * scaled.height)
                            scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
                            samples += detectFrame(pixels, scaled.width, scaled.height)
                        } finally {
                            if (scaled !== frame) scaled.recycle()
                        }
                    } finally {
                        frame.recycle()
                    }
                }
                combineSamples(samples)
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrDefault(CropInsets.None)

        synchronized(cache) { cache[key] = result }
        return result
    }
}
