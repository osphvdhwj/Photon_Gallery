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
 * Playback-time detector for conventional bars and static side panels around a video.
 *
 * Sampling and temporal comparison run off the main thread. A crop is accepted only when the
 * edge is consistently inactive across the sampled frames; a quiet centre is rejected so a
 * genuinely static scene is not mistaken for a background panel.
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

    private data class LineStats(
        val darkFraction: Float,
        val minR: Int,
        val maxR: Int,
        val minG: Int,
        val maxG: Int,
        val minB: Int,
        val maxB: Int,
        val avgR: Int,
        val avgG: Int,
        val avgB: Int
    ) {
        /**
         * A line is background when it is almost fully dark, or when it is a solid colour that
         * matches the colour at the outer edge of the frame. Matching the edge colour stops the
         * scan from swallowing a solid-coloured active picture as a "side background".
         */
        fun isBackground(refR: Int, refG: Int, refB: Int): Boolean {
            if (darkFraction >= 0.99f) return true
            val solid = (maxR - minR) <= UNIFORM_CHANNEL_RANGE &&
                (maxG - minG) <= UNIFORM_CHANNEL_RANGE &&
                (maxB - minB) <= UNIFORM_CHANNEL_RANGE
            if (!solid) return false
            return kotlin.math.abs(avgR - refR) <= UNIFORM_CHANNEL_RANGE &&
                kotlin.math.abs(avgG - refG) <= UNIFORM_CHANNEL_RANGE &&
                kotlin.math.abs(avgB - refB) <= UNIFORM_CHANNEL_RANGE
        }
    }

    private fun luma(color: Int): Int {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }

    private fun columnStats(pixels: IntArray, width: Int, height: Int, x: Int, sampleStep: Int): LineStats {
        var dark = 0
        var minR = 255; var maxR = 0
        var minG = 255; var maxG = 0
        var minB = 255; var maxB = 0
        var sumR = 0; var sumG = 0; var sumB = 0
        var count = 0
        var y = 0
        while (y < height) {
            val c = pixels[y * width + x]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            if (luma(c) <= DARK_LUMA) dark++
            if (r < minR) minR = r; if (r > maxR) maxR = r
            if (g < minG) minG = g; if (g > maxG) maxG = g
            if (b < minB) minB = b; if (b > maxB) maxB = b
            sumR += r; sumG += g; sumB += b
            count++
            y += sampleStep
        }
        val safeCount = count.coerceAtLeast(1)
        return LineStats(
            darkFraction = dark.toFloat() / safeCount.toFloat(),
            minR = minR, maxR = maxR,
            minG = minG, maxG = maxG,
            minB = minB, maxB = maxB,
            avgR = sumR / safeCount, avgG = sumG / safeCount, avgB = sumB / safeCount
        )
    }

    private fun rowStats(pixels: IntArray, width: Int, y: Int, sampleStep: Int): LineStats {
        var dark = 0
        var minR = 255; var maxR = 0
        var minG = 255; var maxG = 0
        var minB = 255; var maxB = 0
        var sumR = 0; var sumG = 0; var sumB = 0
        var count = 0
        val rowStart = y * width
        var x = 0
        while (x < width) {
            val c = pixels[rowStart + x]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            if (luma(c) <= DARK_LUMA) dark++
            if (r < minR) minR = r; if (r > maxR) maxR = r
            if (g < minG) minG = g; if (g > maxG) maxG = g
            if (b < minB) minB = b; if (b > maxB) maxB = b
            sumR += r; sumG += g; sumB += b
            count++
            x += sampleStep
        }
        val safeCount = count.coerceAtLeast(1)
        return LineStats(
            darkFraction = dark.toFloat() / safeCount.toFloat(),
            minR = minR, maxR = maxR,
            minG = minG, maxG = maxG,
            minB = minB, maxB = maxB,
            avgR = sumR / safeCount, avgG = sumG / safeCount, avgB = sumB / safeCount
        )
    }

    /**
     * Detects bars from a decoded ARGB frame. Returns symmetric insets with a small safety margin.
     */
    fun detectFrame(pixels: IntArray, width: Int, height: Int): CropInsets {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return CropInsets.None

        var darkPixels = 0
        for (i in 0 until width * height) {
            if (luma(pixels[i]) <= DARK_LUMA) darkPixels++
        }
        // A legitimately dark scene must never be treated as bars on all sides.
        if (darkPixels.toFloat() / (width * height).toFloat() >= MAX_FRAME_DARK_FRACTION) {
            return CropInsets.None
        }

        val columnStep = (height / 45).coerceAtLeast(1)
        val rowStep = (width / 80).coerceAtLeast(1)

        val maxEdgePx = (width * MAX_EDGE_FRACTION).toInt().coerceAtLeast(1)
        val minEdgePx = (width * MIN_EDGE_FRACTION).toInt().coerceAtLeast(1)
        val leftRef = columnStats(pixels, width, height, 0, columnStep)
        val rightRef = columnStats(pixels, width, height, width - 1, columnStep)
        var leftPx = 0
        while (leftPx < maxEdgePx &&
            columnStats(pixels, width, height, leftPx, columnStep)
                .isBackground(leftRef.avgR, leftRef.avgG, leftRef.avgB)
        ) leftPx++
        var rightPx = 0
        while (rightPx < maxEdgePx &&
            columnStats(pixels, width, height, width - 1 - rightPx, columnStep)
                .isBackground(rightRef.avgR, rightRef.avgG, rightRef.avgB)
        ) rightPx++

        val maxTopPx = (height * MAX_EDGE_FRACTION).toInt().coerceAtLeast(1)
        val minTopPx = (height * MIN_EDGE_FRACTION).toInt().coerceAtLeast(1)
        val topRef = rowStats(pixels, width, 0, rowStep)
        val bottomRef = rowStats(pixels, width, height - 1, rowStep)
        var topPx = 0
        while (topPx < maxTopPx &&
            rowStats(pixels, width, topPx, rowStep)
                .isBackground(topRef.avgR, topRef.avgG, topRef.avgB)
        ) topPx++
        var bottomPx = 0
        while (bottomPx < maxTopPx &&
            rowStats(pixels, width, height - 1 - bottomPx, rowStep)
                .isBackground(bottomRef.avgR, bottomRef.avgG, bottomRef.avgB)
        ) bottomPx++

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

    private data class TemporalFrame(val width: Int, val height: Int, val pixels: IntArray)

    /**
     * Finds static side panels by comparing the same edge pixels across time. This covers
     * embedded vertical-video layouts whose side panels contain artwork or text rather than
     * black/solid bars. A quiet centre is deliberately rejected to avoid cropping still scenes.
     */
    private fun detectTemporalStaticBorders(frames: List<TemporalFrame>): CropInsets {
        if (frames.size < 3) return CropInsets.None
        val width = frames.first().width
        val height = frames.first().height
        if (width <= 0 || height <= 0 || frames.any { it.width != width || it.height != height || it.pixels.size < width * height }) {
            return CropInsets.None
        }

        fun rgbDifference(a: Int, b: Int): Float {
            val dr = kotlin.math.abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF))
            val dg = kotlin.math.abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF))
            val db = kotlin.math.abs((a and 0xFF) - (b and 0xFF))
            return (dr + dg + db) / 3f
        }

        fun columnVariation(x: Int): Float {
            val step = (height / 48).coerceAtLeast(1)
            var total = 0f
            var count = 0
            for (frameIndex in 1 until frames.size) {
                val before = frames[frameIndex - 1].pixels
                val after = frames[frameIndex].pixels
                var y = 0
                while (y < height) {
                    total += rgbDifference(before[y * width + x], after[y * width + x])
                    count++
                    y += step
                }
            }
            return if (count == 0) 0f else total / count
        }

        fun rowVariation(y: Int): Float {
            val step = (width / 80).coerceAtLeast(1)
            var total = 0f
            var count = 0
            for (frameIndex in 1 until frames.size) {
                val before = frames[frameIndex - 1].pixels
                val after = frames[frameIndex].pixels
                var x = 0
                while (x < width) {
                    total += rgbDifference(before[y * width + x], after[y * width + x])
                    count++
                    x += step
                }
            }
            return if (count == 0) 0f else total / count
        }

        fun symmetricBorder(values: FloatArray, centerStart: Int, centerEnd: Int, maxEdge: Int): Int {
            if (values.isEmpty()) return 0
            val safeStart = centerStart.coerceIn(0, values.lastIndex)
            val safeEnd = centerEnd.coerceIn(safeStart + 1, values.size)
            val centre = values.copyOfRange(safeStart, safeEnd).sortedArray()
            if (centre.isEmpty()) return 0
            val centreMotion = centre[centre.size / 2]
            if (centreMotion < 2.5f) return 0
            val staticThreshold = maxOf(1.5f, centreMotion * 0.28f)
            var leading = 0
            while (leading < maxEdge && values[leading] <= staticThreshold) leading++
            var trailing = 0
            while (trailing < maxEdge && values[values.size - 1 - trailing] <= staticThreshold) trailing++
            return minOf(leading, trailing).takeIf { it >= (values.size * MIN_EDGE_FRACTION).toInt().coerceAtLeast(2) } ?: 0
        }

        val columnMotion = FloatArray(width) { columnVariation(it) }
        val rowMotion = FloatArray(height) { rowVariation(it) }
        val sidePx = symmetricBorder(
            columnMotion,
            (width * 0.30f).toInt().coerceAtLeast(1),
            (width * 0.70f).toInt().coerceAtMost(width),
            (width * MAX_EDGE_FRACTION).toInt().coerceAtLeast(1)
        )
        val verticalPx = symmetricBorder(
            rowMotion,
            (height * 0.30f).toInt().coerceAtLeast(1),
            (height * 0.70f).toInt().coerceAtMost(height),
            (height * MAX_EDGE_FRACTION).toInt().coerceAtLeast(1)
        )
        val side = (sidePx.toFloat() / width - SAFETY_MARGIN_FRACTION).coerceAtLeast(0f)
        val vertical = (verticalPx.toFloat() / height - SAFETY_MARGIN_FRACTION).coerceAtLeast(0f)
        val result = CropInsets(side, vertical, side, vertical)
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

    fun detectVideo(
        context: Context,
        uri: Uri,
        httpHeaders: Map<String, String> = emptyMap(),
        sampleCount: Int = 5
    ): CropInsets {
        // File-backed media can be replaced in place while keeping the same URI. Include its
        // current version in the cache key so a previous detection is never reused blindly.
        val fileVersion = if (uri.scheme == "file") {
            runCatching { java.io.File(uri.path.orEmpty()).let { "${it.length()}-${it.lastModified()}" } }.getOrDefault("")
        } else ""
        val headerVersion = httpHeaders.toSortedMap().entries.joinToString("\n") { "${it.key}:${it.value}" }.hashCode()
        val key = "${uri}|${fileVersion}|${headerVersion}"
        synchronized(cache) { cache[key]?.let { return it } }

        val result = runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                if (uri.scheme == "http" || uri.scheme == "https") {
                    // Authenticated cloud providers need the same request headers as playback.
                    retriever.setDataSource(uri.toString(), httpHeaders)
                } else {
                    retriever.setDataSource(context, uri)
                }
                val durationMs = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                val fractions = listOf(0.08f, 0.27f, 0.48f, 0.70f, 0.92f).take(sampleCount.coerceIn(3, 5))
                val samples = mutableListOf<CropInsets>()
                val temporalFrames = mutableListOf<TemporalFrame>()
                for (fraction in fractions) {
                    val timeUs = (durationMs * fraction * 1000L).toLong()
                    val frame = retriever.getFrameAtTime(
                        timeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST
                    ) ?: continue
                    try {
                        val targetHeight = (SAMPLE_WIDTH * frame.height / frame.width.coerceAtLeast(1))
                            .coerceAtLeast(1)
                        val scaled = Bitmap.createScaledBitmap(frame, SAMPLE_WIDTH, targetHeight, true)
                        try {
                            val pixels = IntArray(scaled.width * scaled.height)
                            scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
                            samples += detectFrame(pixels, scaled.width, scaled.height)
                            temporalFrames += TemporalFrame(scaled.width, scaled.height, pixels)
                        } finally {
                            if (scaled !== frame) scaled.recycle()
                        }
                    } finally {
                        frame.recycle()
                    }
                }
                val conservative = combineSamples(samples)
                val temporal = detectTemporalStaticBorders(temporalFrames)
                val combined = CropInsets(
                    maxOf(conservative.left, temporal.left),
                    maxOf(conservative.top, temporal.top),
                    maxOf(conservative.right, temporal.right),
                    maxOf(conservative.bottom, temporal.bottom)
                )
                if (combined.isSignificant) combined else CropInsets.None
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrDefault(CropInsets.None)

        // Cache only positive detections. A transient extractor/permission failure must not
        // permanently suppress a later retry when the same viewer item is reopened.
        if (result.isSignificant) synchronized(cache) { cache[key] = result }
        return result
    }
}
