package com.inferno.gallery.ui.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.MatrixTransformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.roundToInt

data class VideoStabilizationKeyframe(
    val timeMs: Long,
    val translationX: Float,
    val translationY: Float
)

data class VideoStabilizationPlan(
    val keyframes: List<VideoStabilizationKeyframe>,
    val zoom: Float
)

/**
 * Estimates low-frequency camera movement from downsampled frames. All analysis stays on-device;
 * the resulting transform is applied by Media3 during export.
 */
object VideoStabilizationAnalyzer {
    private const val MAX_SAMPLES = 180
    private const val MIN_SAMPLE_INTERVAL_MS = 120L
    private const val SAMPLE_LONG_EDGE = 96

    suspend fun analyze(
        context: Context,
        sourceUri: Uri,
        startMs: Long,
        endMs: Long,
        strength: Float
    ): VideoStabilizationPlan? = withContext(Dispatchers.IO) {
        val safeStrength = strength.coerceIn(0f, 1f)
        val durationMs = (endMs - startMs).coerceAtLeast(0L)
        if (safeStrength <= 0.01f || durationMs < 500L) return@withContext null

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context.applicationContext, sourceUri)
            val sourceWidth = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
            )?.toIntOrNull() ?: 0
            val sourceHeight = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
            )?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
            )?.toIntOrNull() ?: 0
            if (sourceWidth <= 0 || sourceHeight <= 0) return@withContext null
            val (displayWidth, displayHeight) = if (rotation == 90 || rotation == 270) {
                sourceHeight to sourceWidth
            } else {
                sourceWidth to sourceHeight
            }

            val aspect = displayWidth.toFloat() / displayHeight.toFloat()
            val sampleWidth: Int
            val sampleHeight: Int
            if (aspect >= 1f) {
                sampleWidth = SAMPLE_LONG_EDGE
                sampleHeight = (SAMPLE_LONG_EDGE / aspect).roundToInt().coerceAtLeast(32)
            } else {
                sampleHeight = SAMPLE_LONG_EDGE
                sampleWidth = (SAMPLE_LONG_EDGE * aspect).roundToInt().coerceAtLeast(32)
            }

            val intervalMs = maxOf(
                MIN_SAMPLE_INTERVAL_MS,
                (durationMs / (MAX_SAMPLES - 1)).coerceAtLeast(1L)
            )
            val sampleTimes = buildList {
                var time = 0L
                while (time < durationMs && size < MAX_SAMPLES - 1) {
                    add(time)
                    time = safeAdd(time, intervalMs)
                }
                if (isEmpty() || last() != durationMs) add(durationMs)
            }

            val pathX = ArrayList<Float>(sampleTimes.size)
            val pathY = ArrayList<Float>(sampleTimes.size)
            val previousTimes = ArrayList<Long>(sampleTimes.size)
            var previousGray: IntArray? = null
            var cumulativeX = 0f
            var cumulativeY = 0f

            for (timeMs in sampleTimes) {
                coroutineContext.ensureActive()
                val frameTimeUs = safeAdd(startMs, timeMs).coerceAtMost(Long.MAX_VALUE / 1_000L) * 1_000L
                val frame = retriever.getFrameAtTime(
                    frameTimeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST
                ) ?: continue
                val scaled = try {
                    Bitmap.createScaledBitmap(frame, sampleWidth, sampleHeight, true)
                } catch (error: Throwable) {
                    if (!frame.isRecycled) frame.recycle()
                    throw error
                }
                if (scaled !== frame && !frame.isRecycled) frame.recycle()
                val gray = try {
                    val pixels = IntArray(sampleWidth * sampleHeight)
                    scaled.getPixels(pixels, 0, sampleWidth, 0, 0, sampleWidth, sampleHeight)
                    IntArray(pixels.size) { index ->
                        val pixel = pixels[index]
                        val red = (pixel shr 16) and 0xFF
                        val green = (pixel shr 8) and 0xFF
                        val blue = pixel and 0xFF
                        (red * 54 + green * 183 + blue * 19) shr 8
                    }
                } finally {
                    if (!scaled.isRecycled) scaled.recycle()
                }

                previousGray?.let { previous ->
                    val (dx, dy) = VideoStabilizationMath.estimateTranslation(
                        previous = previous,
                        current = gray,
                        width = sampleWidth,
                        height = sampleHeight
                    )
                    cumulativeX += dx
                    cumulativeY += dy
                }
                pathX.add(cumulativeX)
                pathY.add(cumulativeY)
                previousTimes.add(timeMs)
                previousGray = gray
            }

            if (previousTimes.size < 3) return@withContext null
            val smoothX = VideoStabilizationMath.smoothPath(pathX)
            val smoothY = VideoStabilizationMath.smoothPath(pathY)
            val keyframes = previousTimes.indices.map { index ->
                val correctionX = ((smoothX[index] - pathX[index]) / sampleWidth) * safeStrength
                val correctionY = ((smoothY[index] - pathY[index]) / sampleHeight) * safeStrength
                VideoStabilizationKeyframe(
                    timeMs = previousTimes[index],
                    translationX = correctionX.coerceIn(-0.04f, 0.04f),
                    translationY = correctionY.coerceIn(-0.04f, 0.04f)
                )
            }
            val maximumCorrection = keyframes.maxOfOrNull {
                maxOf(abs(it.translationX), abs(it.translationY))
            } ?: 0f
            if (maximumCorrection < 0.0015f) return@withContext null

            VideoStabilizationPlan(
                keyframes = keyframes,
                zoom = 1f + 0.06f * safeStrength
            )
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun safeAdd(left: Long, right: Long): Long =
        if (left > Long.MAX_VALUE - right) Long.MAX_VALUE else left + right
}

internal object VideoStabilizationMath {
    fun estimateTranslation(
        previous: IntArray,
        current: IntArray,
        width: Int,
        height: Int,
        maxShift: Int = 6
    ): Pair<Int, Int> {
        if (width <= maxShift * 2 + 4 || height <= maxShift * 2 + 4 ||
            previous.size != width * height || current.size != width * height
        ) return 0 to 0

        var bestDx = 0
        var bestDy = 0
        var bestError = Long.MAX_VALUE
        var zeroError = Long.MAX_VALUE
        var bestSamples = 0

        for (dy in -maxShift..maxShift) {
            for (dx in -maxShift..maxShift) {
                var error = 0L
                var samples = 0
                var y = maxShift + 1
                while (y < height - maxShift - 1) {
                    var x = maxShift + 1
                    while (x < width - maxShift - 1) {
                        error += abs(
                            previous[y * width + x] -
                                current[(y + dy) * width + x + dx]
                        )
                        samples++
                        x += 3
                    }
                    y += 3
                }
                if (samples == 0) continue
                val meanError = error / samples
                if (dx == 0 && dy == 0) zeroError = meanError
                if (meanError < bestError) {
                    bestError = meanError
                    bestDx = dx
                    bestDy = dy
                    bestSamples = samples
                }
            }
        }
        if (bestSamples == 0 || bestError > 48L || bestError >= zeroError) return 0 to 0
        return bestDx to bestDy
    }

    fun smoothPath(path: List<Float>, radius: Int = 4): List<Float> {
        if (path.size < 3 || radius <= 0) return path.toList()
        return path.indices.map { index ->
            val from = (index - radius).coerceAtLeast(0)
            val until = (index + radius).coerceAtMost(path.lastIndex)
            var sum = 0f
            for (sample in from..until) sum += path[sample]
            sum / (until - from + 1)
        }
    }
}

@OptIn(UnstableApi::class)
class VideoStabilizationTransformation(
    private val plan: VideoStabilizationPlan
) : MatrixTransformation {
    override fun configure(inputWidth: Int, inputHeight: Int): Size = Size(inputWidth, inputHeight)

    override fun getMatrix(presentationTimeUs: Long): Matrix {
        val timeMs = (presentationTimeUs / 1_000L).coerceAtLeast(0L)
        val frames = plan.keyframes
        val correction = when {
            frames.isEmpty() -> 0f to 0f
            timeMs <= frames.first().timeMs -> frames.first().translationX to frames.first().translationY
            timeMs >= frames.last().timeMs -> frames.last().translationX to frames.last().translationY
            else -> {
                val upperIndex = frames.indexOfFirst { it.timeMs >= timeMs }.coerceAtLeast(1)
                val lower = frames[upperIndex - 1]
                val upper = frames[upperIndex]
                val span = (upper.timeMs - lower.timeMs).coerceAtLeast(1L)
                val fraction = ((timeMs - lower.timeMs).toFloat() / span).coerceIn(0f, 1f)
                (lower.translationX + (upper.translationX - lower.translationX) * fraction) to
                    (lower.translationY + (upper.translationY - lower.translationY) * fraction)
            }
        }
        return Matrix().apply {
            setScale(plan.zoom, plan.zoom)
            postTranslate(correction.first * 2f, -correction.second * 2f)
        }
    }

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean =
        plan.keyframes.isEmpty() || plan.zoom <= 1.0001f
}
