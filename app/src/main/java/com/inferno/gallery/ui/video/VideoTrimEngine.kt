package com.inferno.gallery.ui.video

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Color
import android.text.Spannable
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Brightness
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.Contrast
import androidx.media3.effect.Crop
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextOverlay
import androidx.media3.effect.TextureOverlay
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.ConvolutionFunction1D
import androidx.media3.effect.SeparableConvolution
import java.nio.ByteBuffer
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.inferno.gallery.data.MediaSyncEngine
import com.google.common.collect.ImmutableList
import com.inferno.gallery.ui.utils.ImageCacheEvictor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt

enum class FrameExportFormat(
    val label: String,
    val extension: String,
    val mimeType: String,
    val compressFormat: Bitmap.CompressFormat,
    val quality: Int
) {
    JPEG("JPEG", "jpg", "image/jpeg", Bitmap.CompressFormat.JPEG, 100),
    PNG("PNG", "png", "image/png", Bitmap.CompressFormat.PNG, 100)
}

enum class VideoExportResolution(
    val label: String,
    val maxShortSide: Int?
) {
    ORIGINAL("Original", null),
    P1080("1080p", 1080),
    P720("720p", 720),
    P480("480p", 480)
}

/**
 * Display-space normalized crop bounds in `[0f, 1f]` where `(0, 0)` is top-left and
 * `(1, 1)` is bottom-right after any UI rotation/flip.
 */
data class VideoCropRect(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f
) {
    val isUncropped: Boolean
        get() = abs(left) < 0.005f && abs(top) < 0.005f && abs(1f - right) < 0.005f && abs(1f - bottom) < 0.005f

    fun normalized(minSpan: Float = 0.1f): VideoCropRect {
        val l = left.coerceIn(0f, 1f - minSpan)
        val t = top.coerceIn(0f, 1f - minSpan)
        val r = right.coerceIn(l + minSpan, 1f)
        val b = bottom.coerceIn(t + minSpan, 1f)
        return VideoCropRect(l, t, r, b)
    }
}

/**
 * Color & exposure adjustments in `[-1f, 1f]` (where `0f` is neutral/unchanged).
 */
data class VideoColorAdjustments(
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    /** Warm/cool balance in [-0.5, 0.5]. Positive values warm the image. */
    val temperature: Float = 0f,
    /** Green/magenta balance in [-0.5, 0.5]. Positive values shift toward magenta. */
    val tint: Float = 0f,
    /** Spatial edge enhancement in [0, 1]. */
    val sharpness: Float = 0f
) {
    val isNeutral: Boolean
        get() = abs(brightness) < 0.01f &&
            abs(contrast) < 0.01f &&
            abs(saturation) < 0.01f &&
            abs(temperature) < 0.01f &&
            abs(tint) < 0.01f &&
            abs(sharpness) < 0.01f
}

/**
 * Pure Kotlin math and formatting helpers for offline video trimming & quick editing.
 * Kept free of Android framework classes so every edge case is unit-testable.
 */
object VideoTrimMath {
    const val MIN_TRIM_DURATION_MS = 500L

    val SPEED_PRESETS = listOf(0.5f, 0.75f, 1.0f, 1.5f, 2.0f)

    fun effectiveMinDuration(totalDurationMs: Long, minDurationMs: Long = MIN_TRIM_DURATION_MS): Long {
        if (totalDurationMs <= 0L) return 0L
        return minOf(minDurationMs.coerceAtLeast(1L), totalDurationMs)
    }

    fun clampRange(
        startMs: Long,
        endMs: Long,
        totalDurationMs: Long,
        minDurationMs: Long = MIN_TRIM_DURATION_MS
    ): Pair<Long, Long> {
        if (totalDurationMs <= 0L) return 0L to 0L
        val minGap = effectiveMinDuration(totalDurationMs, minDurationMs)
        val clampedStart = startMs.coerceIn(0L, (totalDurationMs - minGap).coerceAtLeast(0L))
        val clampedEnd = endMs.coerceIn((clampedStart + minGap).coerceAtMost(totalDurationMs), totalDurationMs)
        return clampedStart to clampedEnd
    }

    fun dragStartHandle(
        newStartMs: Long,
        currentEndMs: Long,
        totalDurationMs: Long,
        minDurationMs: Long = MIN_TRIM_DURATION_MS
    ): Long {
        if (totalDurationMs <= 0L) return 0L
        val minGap = effectiveMinDuration(totalDurationMs, minDurationMs)
        val safeEnd = currentEndMs.coerceIn(minGap, totalDurationMs)
        return newStartMs.coerceIn(0L, (safeEnd - minGap).coerceAtLeast(0L))
    }

    fun dragEndHandle(
        currentStartMs: Long,
        newEndMs: Long,
        totalDurationMs: Long,
        minDurationMs: Long = MIN_TRIM_DURATION_MS
    ): Long {
        if (totalDurationMs <= 0L) return 0L
        val minGap = effectiveMinDuration(totalDurationMs, minDurationMs)
        val safeStart = currentStartMs.coerceIn(0L, (totalDurationMs - minGap).coerceAtLeast(0L))
        return newEndMs.coerceIn((safeStart + minGap).coerceAtMost(totalDurationMs), totalDurationMs)
    }

    fun computeOutputDurationMs(trimmedDurationMs: Long, speed: Float): Long {
        if (trimmedDurationMs <= 0L) return 0L
        val safeSpeed = speed.coerceIn(0.25f, 4.0f)
        return (trimmedDurationMs.toDouble() / safeSpeed.toDouble()).toLong().coerceAtLeast(1L)
    }

    fun safeAddDurationMs(startMs: Long, durationMs: Long): Long {
        val safeStart = startMs.coerceAtLeast(0L)
        val safeDuration = durationMs.coerceAtLeast(0L)
        return if (safeStart > Long.MAX_VALUE - safeDuration) {
            Long.MAX_VALUE
        } else {
            safeStart + safeDuration
        }
    }

    fun canApplyResolution(
        sourceWidth: Int,
        sourceHeight: Int,
        preset: VideoExportResolution
    ): Boolean {
        val targetShort = preset.maxShortSide ?: return true
        if (sourceWidth <= 0 || sourceHeight <= 0) return true
        val shortSide = minOf(sourceWidth, sourceHeight)
        return shortSide > targetShort
    }

    fun computeCroppedDimensions(
        sourceWidth: Int,
        sourceHeight: Int,
        rotationDegreesCw: Int,
        crop: VideoCropRect = VideoCropRect()
    ): Pair<Int, Int> {
        if (sourceWidth <= 0 || sourceHeight <= 0) return 0 to 0
        val normalizedRot = ((rotationDegreesCw % 360) + 360) % 360
        val effectiveW = if (normalizedRot == 90 || normalizedRot == 270) sourceHeight else sourceWidth
        val effectiveH = if (normalizedRot == 90 || normalizedRot == 270) sourceWidth else sourceHeight
        val safeCrop = crop.normalized()
        if (safeCrop.isUncropped) return effectiveW to effectiveH
        val croppedW = roundToEven((effectiveW * (safeCrop.right - safeCrop.left)).roundToInt())
        val croppedH = roundToEven((effectiveH * (safeCrop.bottom - safeCrop.top)).roundToInt())
        return croppedW to croppedH
    }

    /**
     * Converts display-space `[0, 1]` top-down crop bounds into Media3 OpenGL NDC `[left, right, bottom, top]`
     * in `[-1, 1]` where `bottom < top`.
     */
    fun toMedia3CropNdc(crop: VideoCropRect): FloatArray {
        val c = crop.normalized()
        val ndcLeft = (c.left * 2f - 1f).coerceIn(-1f, 1f)
        val ndcRight = (c.right * 2f - 1f).coerceIn(-1f, 1f)
        val ndcTop = (1f - c.top * 2f).coerceIn(-1f, 1f)
        val ndcBottom = (1f - c.bottom * 2f).coerceIn(-1f, 1f)
        return floatArrayOf(ndcLeft, ndcRight, ndcBottom, ndcTop)
    }

    /**
     * Computes even-aligned target `(width, height)` after applying [rotationDegreesCw], [crop], and
     * downscaling to [preset]. Returns `null` if no scaling is needed (original or source is already smaller).
     */
    fun computeTargetResolution(
        sourceWidth: Int,
        sourceHeight: Int,
        rotationDegreesCw: Int,
        preset: VideoExportResolution,
        crop: VideoCropRect = VideoCropRect()
    ): Pair<Int, Int>? {
        val targetShort = preset.maxShortSide ?: return null
        val (effectiveW, effectiveH) = computeCroppedDimensions(sourceWidth, sourceHeight, rotationDegreesCw, crop)
        if (effectiveW <= 0 || effectiveH <= 0) return null
        val shortSide = minOf(effectiveW, effectiveH)
        if (shortSide <= targetShort) return null

        val scale = targetShort.toDouble() / shortSide.toDouble()
        val outW = roundToEven((effectiveW * scale).roundToInt())
        val outH = roundToEven((effectiveH * scale).roundToInt())
        return outW to outH
    }

    private fun roundToEven(value: Int): Int {
        val clamped = value.coerceAtLeast(2)
        return if (clamped % 2 == 0) clamped else clamped - 1
    }

    /**
     * Converts clockwise UI rotation degrees (0, 90, 180, 270) to Media3 OpenGL counterclockwise degrees.
     */
    fun toMedia3RotationCcw(rotationDegreesCw: Int): Float {
        val normalizedCw = ((rotationDegreesCw % 360) + 360) % 360
        return ((360 - normalizedCw) % 360).toFloat()
    }

    fun estimateTrimmedSizeBytes(
        originalSizeBytes: Long,
        trimmedDurationMs: Long,
        totalDurationMs: Long
    ): Long {
        if (originalSizeBytes <= 0L || totalDurationMs <= 0L || trimmedDurationMs <= 0L) return 0L
        val ratio = (trimmedDurationMs.toDouble() / totalDurationMs.toDouble()).coerceIn(0.0, 1.0)
        return (originalSizeBytes * ratio).toLong().coerceAtLeast(1L)
    }

    fun estimateEditedSizeBytes(
        originalSizeBytes: Long,
        trimmedDurationMs: Long,
        totalDurationMs: Long,
        speed: Float = 1.0f,
        sourceWidth: Int = 0,
        sourceHeight: Int = 0,
        rotationDegreesCw: Int = 0,
        resolution: VideoExportResolution = VideoExportResolution.ORIGINAL,
        muteAudio: Boolean = false,
        crop: VideoCropRect = VideoCropRect()
    ): Long {
        if (originalSizeBytes <= 0L || totalDurationMs <= 0L || trimmedDurationMs <= 0L) return 0L
        val safeSpeed = speed.coerceIn(0.25f, 4.0f)
        val durationRatio = (trimmedDurationMs.toDouble() / totalDurationMs.toDouble()).coerceIn(0.0, 1.0)
        val speedFactor = 1.0 / safeSpeed.toDouble()
        val safeCrop = crop.normalized()
        val cropAreaFactor = if (safeCrop.isUncropped) 1.0 else {
            ((safeCrop.right - safeCrop.left) * (safeCrop.bottom - safeCrop.top)).toDouble().coerceIn(0.05, 1.0)
        }
        val targetRes = computeTargetResolution(sourceWidth, sourceHeight, rotationDegreesCw, resolution, safeCrop)
        val resolutionFactor = if (targetRes != null && sourceWidth > 0 && sourceHeight > 0) {
            val srcPixels = sourceWidth.toDouble() * sourceHeight.toDouble()
            val dstPixels = targetRes.first.toDouble() * targetRes.second.toDouble()
            (dstPixels / srcPixels).coerceIn(0.05, 1.0).pow(0.75)
        } else {
            cropAreaFactor.pow(0.75)
        }
        val audioFactor = if (muteAudio) 0.95 else 1.0
        return (originalSizeBytes * durationRatio * speedFactor * resolutionFactor * audioFactor)
            .toLong()
            .coerceAtLeast(1L)
    }

    fun buildTrimmedDisplayName(
        originalName: String?,
        timestampMs: Long = System.currentTimeMillis()
    ): String {
        val trimmedOrig = originalName?.trim().orEmpty()
        if (trimmedOrig.isEmpty()) return "VID_TRIM_$timestampMs.mp4"
        val base = if (trimmedOrig.contains('.')) trimmedOrig.substringBeforeLast('.') else trimmedOrig
        val cleanBase = base.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('_').ifEmpty { "VID" }
        val suffixBase = if (cleanBase.endsWith("_trimmed")) cleanBase else "${cleanBase}_trimmed"
        return "${suffixBase}_$timestampMs.mp4"
    }

    fun formatTrimTime(ms: Long): String {
        val safeMs = ms.coerceAtLeast(0L)
        val totalSeconds = safeMs / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        val tenths = (safeMs % 1000L) / 100L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d.%d", hours, minutes, seconds, tenths)
        } else {
            String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, tenths)
        }
    }

    fun formatSpeedLabel(speed: Float): String {
        return when {
            abs(speed - 0.5f) < 0.01f -> "0.5×"
            abs(speed - 0.75f) < 0.01f -> "0.75×"
            abs(speed - 1.0f) < 0.01f -> "1×"
            abs(speed - 1.5f) < 0.01f -> "1.5×"
            abs(speed - 2.0f) < 0.01f -> "2×"
            else -> String.format(Locale.US, "%.2g×", speed)
        }
    }

    fun isTrimModified(
        startMs: Long,
        endMs: Long,
        totalDurationMs: Long,
        muteAudio: Boolean
    ): Boolean {
        if (muteAudio) return true
        if (totalDurationMs <= 0L) return false
        return startMs > 50L || (totalDurationMs - endMs) > 50L
    }

    fun isEditModified(
        startMs: Long,
        endMs: Long,
        totalDurationMs: Long,
        muteAudio: Boolean,
        speed: Float = 1.0f,
        rotationDegreesCw: Int = 0,
        straightenDegrees: Float = 0f,
        stabilizationStrength: Float = 0f,
        flipHorizontal: Boolean = false,
        flipVertical: Boolean = false,
        resolution: VideoExportResolution = VideoExportResolution.ORIGINAL,
        sourceWidth: Int = 0,
        sourceHeight: Int = 0,
        crop: VideoCropRect = VideoCropRect(),
        colorAdjustments: VideoColorAdjustments = VideoColorAdjustments(),
        audioVolume: Float = 1.0f
    ): Boolean {
        if (isTrimModified(startMs, endMs, totalDurationMs, muteAudio)) return true
        if (abs(speed - 1.0f) > 0.01f) return true
        if (stabilizationStrength > 0.01f) return true
        if (((rotationDegreesCw % 360) + 360) % 360 != 0) return true
        if (flipHorizontal || flipVertical) return true
        if (!crop.normalized().isUncropped) return true
        if (!colorAdjustments.isNeutral) return true
        if (!muteAudio && abs(audioVolume - 1.0f) > 0.01f) return true
        if (resolution != VideoExportResolution.ORIGINAL &&
            computeTargetResolution(sourceWidth, sourceHeight, rotationDegreesCw, resolution, crop) != null
        ) {
            return true
        }
        return false
    }
}

/**
 * Shared full-resolution offline frame extraction helper used by the Frame Extractor screen.
 */
object VideoFrameExportHelper {

    suspend fun exportFrameAtPosition(
        context: Context,
        videoUri: Uri,
        positionMs: Long,
        format: FrameExportFormat = FrameExportFormat.JPEG
    ): Result<Uri> = withContext(Dispatchers.IO) {
        runCatching {
            val retriever = MediaMetadataRetriever()
            val fullBitmap = try {
                retriever.setDataSource(context, videoUri)
                retriever.getFrameAtTime(
                    positionMs.coerceAtLeast(0L) * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST
                ) ?: retriever.getFrameAtTime(
                    positionMs.coerceAtLeast(0L) * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                )
            } finally {
                try {
                    retriever.release()
                } catch (_: Throwable) {}
            } ?: throw IllegalStateException("Could not decode frame at ${positionMs}ms")

            try {
                val nowMs = System.currentTimeMillis()
                val fileName = "FRAME_$nowMs.${format.extension}"
                val contentValues = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, format.mimeType)
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Photon Gallery")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                    put(MediaStore.Images.Media.DATE_ADDED, nowMs / 1000L)
                    put(MediaStore.Images.Media.DATE_TAKEN, nowMs)
                }

                val insertUri = context.contentResolver.insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    contentValues
                ) ?: throw IllegalStateException("MediaStore insert failed")

                try {
                    val outputStream = context.contentResolver.openOutputStream(insertUri)
                        ?: throw IllegalStateException("Failed to open output stream for $insertUri")
                    outputStream.use { out ->
                        if (!fullBitmap.compress(format.compressFormat, format.quality, out)) {
                            throw IllegalStateException("Bitmap compression failed")
                        }
                    }

                    contentValues.clear()
                    contentValues.put(MediaStore.Images.Media.IS_PENDING, 0)
                    val published = context.contentResolver.update(insertUri, contentValues, null, null)
                    check(published > 0) { "Could not publish the extracted frame" }

                    // Immediately pull the new frame into Room via the fast delta lane
                    try {
                        MediaSyncEngine.getInstance(context.applicationContext).syncDelta()
                    } catch (_: Throwable) {}

                    insertUri
                } catch (error: Throwable) {
                    runCatching { context.contentResolver.delete(insertUri, null, null) }
                    throw error
                }
            } finally {
                if (!fullBitmap.isRecycled) fullBitmap.recycle()
            }
        }
    }

    /**
     * Decodes a full-resolution frame at [positionMs] into an app-private cache file suitable for
     * sharing via FileProvider without cluttering the user's gallery.
     */
    suspend fun exportFrameToCacheFile(
        context: Context,
        videoUri: Uri,
        positionMs: Long,
        format: FrameExportFormat = FrameExportFormat.JPEG
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val retriever = MediaMetadataRetriever()
            val fullBitmap = try {
                retriever.setDataSource(context, videoUri)
                retriever.getFrameAtTime(
                    positionMs.coerceAtLeast(0L) * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST
                ) ?: retriever.getFrameAtTime(
                    positionMs.coerceAtLeast(0L) * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                )
            } finally {
                try {
                    retriever.release()
                } catch (_: Throwable) {}
            } ?: throw IllegalStateException("Could not decode frame at ${positionMs}ms")

            try {
                val shareDir = File(context.cacheDir, "shared_images").also { it.mkdirs() }
                try {
                    val oneDayAgo = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
                    shareDir.listFiles()?.forEach { old ->
                        if (old.name.startsWith("frame_") && old.lastModified() < oneDayAgo) {
                            old.delete()
                        }
                    }
                } catch (_: Throwable) {}

                val outFile = File(shareDir, "frame_${System.currentTimeMillis()}.${format.extension}")
                FileOutputStream(outFile).use { out ->
                    if (!fullBitmap.compress(format.compressFormat, format.quality, out)) {
                        throw IllegalStateException("Bitmap compression failed")
                    }
                }
                outFile
            } finally {
                if (!fullBitmap.isRecycled) fullBitmap.recycle()
            }
        }
    }
}

data class VideoSourceMeta(
    val durationMs: Long,
    val sizeBytes: Long,
    val displayName: String?,
    val width: Int = 0,
    val height: Int = 0,
    val frameRate: Float = 30f
)

/**
 * Hardware-accelerated offline video trimming & quick-edit engine powered by Media3 Transformer.
 * Supports non-destructive "Save as Copy" and in-place "Replace Original", plus speed, rotation,
 * flip, audio mute, and resolution downscaling.
 */
object VideoTrimEngine {

    suspend fun inspectSource(context: Context, uri: Uri): VideoSourceMeta = withContext(Dispatchers.IO) {
        var durationMs = 0L
        var sizeBytes = 0L
        var displayName: String? = null
        var width = 0
        var height = 0
        var frameRate = 30f

        if (uri.scheme == "content") {
            try {
                context.contentResolver.query(
                    uri,
                    arrayOf(
                        MediaStore.Video.Media.DURATION,
                        MediaStore.Video.Media.SIZE,
                        MediaStore.Video.Media.DISPLAY_NAME
                    ),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val durIdx = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)
                        val sizeIdx = cursor.getColumnIndex(MediaStore.Video.Media.SIZE)
                        val nameIdx = cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                        if (durIdx >= 0) durationMs = cursor.getLong(durIdx)
                        if (sizeIdx >= 0) sizeBytes = cursor.getLong(sizeIdx)
                        if (nameIdx >= 0) displayName = cursor.getString(nameIdx)
                    }
                }
            } catch (_: Throwable) {}
        } else if (uri.scheme == "file" || uri.scheme == null) {
            val file = File(uri.path ?: uri.toString())
            if (file.exists()) {
                sizeBytes = file.length()
                displayName = file.name
            }
        }

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            if (durationMs <= 0L) {
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            }
            val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) {
                width = rawH
                height = rawW
            } else {
                width = rawW
                height = rawH
            }
            val captureFps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull()
            val frameCount = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull()
            val computedFps = if (frameCount != null && frameCount > 0L && durationMs > 0L) {
                frameCount.toFloat() / (durationMs / 1000f)
            } else null
            val detected = captureFps?.takeIf { it in 1f..240f }
                ?: computedFps?.takeIf { it in 1f..240f }
            if (detected != null) frameRate = detected
        } catch (_: Throwable) {
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {}
        }

        if (sizeBytes <= 0L) {
            try {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    if (afd.length > 0L) sizeBytes = afd.length
                }
            } catch (_: Throwable) {}
        }

        VideoSourceMeta(
            durationMs = durationMs.coerceAtLeast(0L),
            sizeBytes = sizeBytes.coerceAtLeast(0L),
            displayName = displayName,
            width = width.coerceAtLeast(0),
            height = height.coerceAtLeast(0),
            frameRate = frameRate.coerceIn(1f, 240f)
        )
    }

    @OptIn(UnstableApi::class)
    suspend fun trimVideo(
        context: Context,
        sourceUri: Uri,
        startMs: Long,
        endMs: Long,
        muteAudio: Boolean = false,
        speed: Float = 1.0f,
        rotationDegreesCw: Int = 0,
        straightenDegrees: Float = 0f,
        stabilizationStrength: Float = 0f,
        flipHorizontal: Boolean = false,
        flipVertical: Boolean = false,
        resolution: VideoExportResolution = VideoExportResolution.ORIGINAL,
        sourceWidth: Int = 0,
        sourceHeight: Int = 0,
        crop: VideoCropRect = VideoCropRect(),
        colorAdjustments: VideoColorAdjustments = VideoColorAdjustments(),
        audioVolume: Float = 1.0f,
        overlayText: String? = null,
        externalAudioUri: Uri? = null,
        externalAudioVolume: Float = 1.0f,
        externalAudioStartMs: Long = 0L,
        drawingStrokes: List<VideoDrawStroke> = emptyList(),
        overwrite: Boolean = false,
        originalDisplayName: String? = null,
        onProgress: (Float) -> Unit = {}
    ): Result<Uri> {
        val appContext = context.applicationContext
        val tempFile = File(appContext.cacheDir, "photon_trim_${System.currentTimeMillis()}.mp4")
        val outputDurationMs = VideoTrimMath.computeOutputDurationMs(
            trimmedDurationMs = (endMs - startMs).coerceAtLeast(0L),
            speed = speed
        )
        var drawingOverlay: Bitmap? = null
        var committedUri: Uri? = null
        return try {
            val stabilizationEnabled = stabilizationStrength > 0.01f
            val stabilizationPlan = if (stabilizationEnabled) {
                VideoStabilizationAnalyzer.analyze(
                    context = appContext,
                    sourceUri = sourceUri,
                    startMs = startMs,
                    endMs = endMs,
                    strength = stabilizationStrength,
                    onProgress = { progress -> onProgress(progress * 0.05f) }
                ).also { onProgress(0.05f) }
            } else {
                null
            }
            if (drawingStrokes.isNotEmpty() && sourceWidth > 0 && sourceHeight > 0) {
                // Assign inside the dispatched block so finally can still recycle the bitmap if
                // cancellation races with the return from withContext.
                withContext(Dispatchers.Default) {
                    drawingOverlay = createDrawingOverlayBitmap(drawingStrokes, sourceWidth, sourceHeight)
                }
            }
            // 1. Execute hardware-accelerated trim + effects via Media3 Transformer on Main Looper
            runTransformerOnMain(
                context = appContext,
                sourceUri = sourceUri,
                startMs = startMs,
                endMs = endMs,
                muteAudio = muteAudio,
                speed = speed,
                rotationDegreesCw = rotationDegreesCw,
                straightenDegrees = straightenDegrees,
                flipHorizontal = flipHorizontal,
                flipVertical = flipVertical,
                resolution = resolution,
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                crop = crop,
                colorAdjustments = colorAdjustments,
                audioVolume = audioVolume,
                overlayText = overlayText,
                externalAudioUri = externalAudioUri,
                externalAudioVolume = externalAudioVolume,
                externalAudioStartMs = externalAudioStartMs,
                drawingOverlay = drawingOverlay,
                stabilizationPlan = stabilizationPlan,
                outputDurationMs = outputDurationMs,
                outputPath = tempFile.absolutePath,
                onProgress = { progress ->
                    val analysisBase = if (stabilizationEnabled) 0.05f else 0f
                    onProgress(analysisBase + progress * (1f - analysisBase))
                }
            )

            // 2. Commit output MP4 into MediaStore (Save as Copy or Replace Original)
            val destUri = withContext(Dispatchers.IO) {
                commitTrimmedFile(
                    context = appContext,
                    tempFile = tempFile,
                    sourceUri = sourceUri,
                    overwrite = overwrite,
                    originalDisplayName = originalDisplayName,
                    trimmedDurationMs = outputDurationMs
                ).also { committedUri = it }
            }
            Result.success(destUri)
        } catch (ce: CancellationException) {
            if (!overwrite) {
                committedUri?.let { uri ->
                    runCatching { appContext.contentResolver.delete(uri, null, null) }
                }
            }
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            try {
                if (tempFile.exists()) tempFile.delete()
            } catch (_: Throwable) {}
            drawingOverlay?.takeIf { !it.isRecycled }?.recycle()
        }
    }

    suspend fun splitVideo(
        context: Context,
        sourceUri: Uri,
        startMs: Long,
        splitAtMs: Long,
        endMs: Long,
        muteAudio: Boolean = false,
        speed: Float = 1.0f,
        rotationDegreesCw: Int = 0,
        straightenDegrees: Float = 0f,
        stabilizationStrength: Float = 0f,
        flipHorizontal: Boolean = false,
        flipVertical: Boolean = false,
        resolution: VideoExportResolution = VideoExportResolution.ORIGINAL,
        sourceWidth: Int = 0,
        sourceHeight: Int = 0,
        crop: VideoCropRect = VideoCropRect(),
        colorAdjustments: VideoColorAdjustments = VideoColorAdjustments(),
        audioVolume: Float = 1.0f,
        overlayText: String? = null,
        externalAudioUri: Uri? = null,
        externalAudioVolume: Float = 1.0f,
        externalAudioStartMs: Long = 0L,
        drawingStrokes: List<VideoDrawStroke> = emptyList(),
        originalDisplayName: String? = null,
        onProgress: (Float) -> Unit = {}
    ): Result<List<Uri>> {
        if (splitAtMs <= startMs + 500L || splitAtMs >= endMs - 500L) {
            return Result.failure(IllegalArgumentException("Choose a split point away from the trim edges"))
        }
        val baseName = originalDisplayName?.substringBeforeLast('.', originalDisplayName) ?: "PhotonVideo"
        val first = trimVideo(
            context = context,
            sourceUri = sourceUri,
            startMs = startMs,
            endMs = splitAtMs,
            muteAudio = muteAudio,
            speed = speed,
            rotationDegreesCw = rotationDegreesCw,
            straightenDegrees = straightenDegrees,
            stabilizationStrength = stabilizationStrength,
            flipHorizontal = flipHorizontal,
            flipVertical = flipVertical,
            resolution = resolution,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            crop = crop,
            colorAdjustments = colorAdjustments,
            audioVolume = audioVolume,
            overlayText = overlayText,
            externalAudioUri = externalAudioUri,
            externalAudioVolume = externalAudioVolume,
            externalAudioStartMs = externalAudioStartMs,
            drawingStrokes = drawingStrokes,
            overwrite = false,
            originalDisplayName = "${baseName}_Part1.mp4",
            onProgress = { onProgress(it * 0.5f) }
        )
        val firstUri = first.getOrElse { return Result.failure(it) }
        val second = try {
            trimVideo(
                context = context,
            sourceUri = sourceUri,
            startMs = splitAtMs,
            endMs = endMs,
            muteAudio = muteAudio,
            speed = speed,
            rotationDegreesCw = rotationDegreesCw,
            straightenDegrees = straightenDegrees,
            stabilizationStrength = stabilizationStrength,
            flipHorizontal = flipHorizontal,
            flipVertical = flipVertical,
            resolution = resolution,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            crop = crop,
            colorAdjustments = colorAdjustments,
            audioVolume = audioVolume,
            overlayText = overlayText,
            externalAudioUri = externalAudioUri,
            externalAudioVolume = externalAudioVolume,
            externalAudioStartMs = VideoTrimMath.safeAddDurationMs(
                externalAudioStartMs,
                VideoTrimMath.computeOutputDurationMs((splitAtMs - startMs).coerceAtLeast(0L), speed)
            ),
            drawingStrokes = drawingStrokes,
            overwrite = false,
            originalDisplayName = "${baseName}_Part2.mp4",
                onProgress = { onProgress(0.5f + it * 0.5f) }
            )
        } catch (cancelled: CancellationException) {
            runCatching { context.contentResolver.delete(firstUri, null, null) }
            throw cancelled
        } catch (error: Throwable) {
            runCatching { context.contentResolver.delete(firstUri, null, null) }
            return Result.failure(error)
        }
        val secondUri = second.getOrElse {
            runCatching { context.contentResolver.delete(firstUri, null, null) }
            return Result.failure(it)
        }
        return Result.success(listOf(firstUri, secondUri))
    }

    private fun createDrawingOverlayBitmap(
        strokes: List<VideoDrawStroke>,
        width: Int,
        height: Int
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            strokes.forEach { stroke ->
                if (stroke.points.isEmpty()) return@forEach
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = stroke.colorArgb
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    strokeWidth = maxOf(4f, stroke.widthFraction * minOf(width, height))
                }
                if (stroke.points.size == 1) {
                    canvas.drawCircle(
                        stroke.points.first().x * width,
                        stroke.points.first().y * height,
                        paint.strokeWidth / 2f,
                        paint
                    )
                } else {
                    val path = Path().apply {
                        val first = stroke.points.first()
                        moveTo(first.x * width, first.y * height)
                        stroke.points.drop(1).forEach { point ->
                            lineTo(point.x * width, point.y * height)
                        }
                    }
                    canvas.drawPath(path, paint)
                }
            }
            return bitmap
        } catch (error: Throwable) {
            if (!bitmap.isRecycled) bitmap.recycle()
            throw error
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun runTransformerOnMain(
        context: Context,
        sourceUri: Uri,
        startMs: Long,
        endMs: Long,
        muteAudio: Boolean,
        speed: Float,
        rotationDegreesCw: Int,
        straightenDegrees: Float,
        flipHorizontal: Boolean,
        flipVertical: Boolean,
        resolution: VideoExportResolution,
        sourceWidth: Int,
        sourceHeight: Int,
        crop: VideoCropRect,
        colorAdjustments: VideoColorAdjustments,
        audioVolume: Float,
        overlayText: String?,
        externalAudioUri: Uri?,
        externalAudioVolume: Float,
        externalAudioStartMs: Long,
        drawingOverlay: Bitmap?,
        stabilizationPlan: VideoStabilizationPlan?,
        outputDurationMs: Long,
        outputPath: String,
        onProgress: (Float) -> Unit
    ) = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine<Unit> { cont ->
            var progressJob: kotlinx.coroutines.Job? = null
            val transformer = Transformer.Builder(context)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        progressJob?.cancel()
                        onProgress(1f)
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        progressJob?.cancel()
                        if (cont.isActive) cont.resumeWithException(exportException)
                    }
                })
                .build()

            val clipping = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(startMs.coerceAtLeast(0L))
                .setEndPositionMs(endMs.coerceAtLeast(startMs + 1L))
                .build()

            val mediaItem = MediaItem.Builder()
                .setUri(sourceUri)
                .setClippingConfiguration(clipping)
                .build()

            val videoEffects = mutableListOf<Effect>()
            val audioProcessors = mutableListOf<AudioProcessor>()

            stabilizationPlan?.let { plan ->
                videoEffects.add(VideoStabilizationTransformation(plan))
            }

            // Drawings are composited in source-frame coordinates before transforms, so
            // rotation, crop and export sizing affect the annotation and video together.
            drawingOverlay?.takeIf { !it.isRecycled }?.let { bitmap ->
                videoEffects.add(
                    OverlayEffect(ImmutableList.of<TextureOverlay>(BitmapOverlay.createStaticBitmapOverlay(bitmap)))
                )
            }

            // 1. Rotate / Flip (GPU matrix transformation)
            val normalizedCw = ((rotationDegreesCw % 360) + 360) % 360
            if (normalizedCw != 0 || abs(straightenDegrees) > 0.01f || flipHorizontal || flipVertical) {
                val scaleX = if (flipHorizontal) -1f else 1f
                val scaleY = if (flipVertical) -1f else 1f
                val safeStraighten = straightenDegrees.coerceIn(-15f, 15f)
                val ccwDegrees = VideoTrimMath.toMedia3RotationCcw(normalizedCw) - safeStraighten
                // Compensate for corner loss after a small straighten rotation.
                val straightenScale = (1.0 / cos(Math.toRadians(safeStraighten.toDouble()).let { kotlin.math.abs(it) }))
                    .toFloat().coerceIn(1f, 1.12f)
                videoEffects.add(
                    ScaleAndRotateTransformation.Builder()
                        .setScale(scaleX * straightenScale, scaleY * straightenScale)
                        .setRotationDegrees(ccwDegrees)
                        .build()
                )
            }

            // 2. Crop (GPU NDC crop after rotation/flip)
            val safeCrop = crop.normalized()
            if (!safeCrop.isUncropped) {
                val ndc = VideoTrimMath.toMedia3CropNdc(safeCrop)
                videoEffects.add(Crop(ndc[0], ndc[1], ndc[2], ndc[3]))
            }

            // 3. Color & exposure adjustments (GPU RGB/HSL shaders)
            val safeBri = colorAdjustments.brightness.coerceIn(-0.8f, 0.8f)
            val safeCon = colorAdjustments.contrast.coerceIn(-0.8f, 0.8f)
            val safeSat = colorAdjustments.saturation.coerceIn(-1f, 1f)
            if (abs(safeBri) >= 0.01f) {
                videoEffects.add(Brightness(safeBri * 0.5f))
            }
            if (abs(safeCon) >= 0.01f) {
                videoEffects.add(Contrast(safeCon))
            }
            if (abs(safeSat) >= 0.01f) {
                videoEffects.add(
                    HslAdjustment.Builder()
                        .adjustSaturation(safeSat * 100f)
                        .build()
                )
            }

            // 3b. White balance. Use channel scaling rather than a hue rotation so
            // neutrals remain neutral when both controls are at zero.
            val warmth = colorAdjustments.temperature.coerceIn(-0.5f, 0.5f)
            val tint = colorAdjustments.tint.coerceIn(-0.5f, 0.5f)
            if (abs(warmth) >= 0.01f || abs(tint) >= 0.01f) {
                val redScale = (1f + warmth * 0.22f + tint * 0.10f).coerceAtLeast(0.1f)
                val greenScale = (1f + warmth * 0.015f - tint * 0.16f).coerceAtLeast(0.1f)
                val blueScale = (1f - warmth * 0.22f + tint * 0.10f).coerceAtLeast(0.1f)
                videoEffects.add(
                    RgbAdjustment.Builder()
                        .setRedScale(redScale)
                        .setGreenScale(greenScale)
                        .setBlueScale(blueScale)
                        .build()
                )
            }

            // 3c. Spatial unsharp-mask convolution. A normalized three-tap kernel
            // boosts local edges without changing overall brightness.
            val sharpness = colorAdjustments.sharpness.coerceIn(0f, 1f)
            if (sharpness >= 0.01f && android.os.Build.VERSION.SDK_INT >= 26) {
                videoEffects.add(SharpenConvolution(sharpness))
            }

            // 4. Resolution downscale (never upscales; preserves cropped aspect ratio with even dimensions)
            val targetRes = VideoTrimMath.computeTargetResolution(
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                rotationDegreesCw = normalizedCw,
                preset = resolution,
                crop = safeCrop
            )
            if (targetRes != null) {
                videoEffects.add(
                    Presentation.createForWidthAndHeight(
                        targetRes.first,
                        targetRes.second,
                        Presentation.LAYOUT_SCALE_TO_FIT
                    )
                )
            }

            // 5. Text overlay (rendered into the exported video by Media3).
            val safeOverlayText = overlayText?.trim()?.take(80)
            if (!safeOverlayText.isNullOrEmpty()) {
                val styledText = SpannableString(safeOverlayText).apply {
                    setSpan(
                        ForegroundColorSpan(Color.WHITE),
                        0,
                        length,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    setSpan(
                        BackgroundColorSpan(Color.argb(150, 0, 0, 0)),
                        0,
                        length,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
                val overlaySettings = StaticOverlaySettings.Builder()
                    .setOverlayFrameAnchor(0f, -0.82f)
                    .setBackgroundFrameAnchor(0f, -0.82f)
                    .setScale(0.65f, 0.65f)
                    .build()
                val textOverlay = TextOverlay.createStaticTextOverlay(styledText, overlaySettings)
                videoEffects.add(OverlayEffect(ImmutableList.of<TextureOverlay>(textOverlay)))
            }

            // 3. Playback speed (video timestamp scaling + pitch-preserved Sonic audio)
            val safeSpeed = speed.coerceIn(0.25f, 4.0f)
            if (abs(safeSpeed - 1.0f) > 0.01f) {
                videoEffects.add(SpeedChangeEffect(safeSpeed))
                if (!muteAudio) {
                    val sonic = SonicAudioProcessor().apply {
                        setSpeed(safeSpeed)
                        setPitch(1.0f)
                    }
                    audioProcessors.add(sonic)
                }
            }

            // 6. Audio volume scaling (when not muted)
            val safeGain = audioVolume.coerceIn(0f, 1.5f)
            if (!muteAudio && abs(safeGain - 1.0f) > 0.01f) {
                audioProcessors.add(VolumeGainAudioProcessor(safeGain))
            }

            val effects = if (videoEffects.isEmpty() && audioProcessors.isEmpty()) {
                Effects.EMPTY
            } else {
                Effects(audioProcessors, videoEffects)
            }

            val editedItem = EditedMediaItem.Builder(mediaItem)
                .setRemoveAudio(muteAudio)
                .setEffects(effects)
                .build()

            cont.invokeOnCancellation {
                progressJob?.cancel()
                try {
                    transformer.cancel()
                } catch (_: Throwable) {}
            }

            val videoSequence = EditedMediaItemSequence(editedItem)
            val composition = if (externalAudioUri != null) {
                val audioStart = externalAudioStartMs.coerceIn(0L, Long.MAX_VALUE - 1L)
                val audioEnd = VideoTrimMath.safeAddDurationMs(audioStart, outputDurationMs.coerceAtLeast(1L))
                val audioClipping = MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(audioStart)
                    .setEndPositionMs(audioEnd)
                    .build()
                val audioMediaItem = MediaItem.Builder()
                    .setUri(externalAudioUri)
                    .setClippingConfiguration(audioClipping)
                    .build()
                val externalAudioProcessors = if (abs(externalAudioVolume - 1f) > 0.01f) {
                    listOf(VolumeGainAudioProcessor(externalAudioVolume.coerceIn(0f, 1.5f)))
                } else {
                    emptyList()
                }
                val audioItem = EditedMediaItem.Builder(audioMediaItem)
                    .setRemoveVideo(true)
                    .setEffects(Effects(externalAudioProcessors, emptyList()))
                    .build()
                Composition.Builder(
                    ImmutableList.of(videoSequence, EditedMediaItemSequence(audioItem))
                ).build()
            } else {
                Composition.Builder(videoSequence).build()
            }
            transformer.start(composition, outputPath)

            val holder = ProgressHolder()
            progressJob = launch(Dispatchers.Main) {
                while (isActive && cont.isActive) {
                    val state = transformer.getProgress(holder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress((holder.progress / 100f).coerceIn(0f, 0.99f))
                    }
                    delay(100L)
                }
            }
        }
    }

    private suspend fun commitTrimmedFile(
        context: Context,
        tempFile: File,
        sourceUri: Uri,
        overwrite: Boolean,
        originalDisplayName: String?,
        trimmedDurationMs: Long
    ): Uri {
        if (!tempFile.exists() || tempFile.length() == 0L) {
            throw IllegalStateException("Trimmed output file is empty")
        }

        return if (overwrite) {
            // Back up the original before opening it for truncating writes. If the export copy
            // fails or the provider disconnects, restore the original bytes before returning.
            val backupFile = File.createTempFile("photon_overwrite_backup_", ".mp4", context.cacheDir)
            try {
                if (sourceUri.scheme == "file" || sourceUri.scheme == null) {
                    val sourceFile = File(sourceUri.path ?: sourceUri.toString())
                    FileInputStream(sourceFile).use { input ->
                        FileOutputStream(backupFile).use { output ->
                            input.copyTo(output, bufferSize = 64 * 1024)
                            output.fd.sync()
                        }
                    }
                } else {
                    val input = context.contentResolver.openInputStream(sourceUri)
                        ?: throw IllegalStateException("Cannot back up the original video before replacing it")
                    input.use { source ->
                        FileOutputStream(backupFile).use { output ->
                            source.copyTo(output, bufferSize = 64 * 1024)
                            output.fd.sync()
                        }
                    }
                }

                try {
                    val outStream = if (sourceUri.scheme == "file" || sourceUri.scheme == null) {
                        FileOutputStream(File(sourceUri.path ?: sourceUri.toString()), false)
                    } else {
                        try {
                            context.contentResolver.openOutputStream(sourceUri, "wt")
                        } catch (_: Exception) {
                            context.contentResolver.openOutputStream(sourceUri, "w")
                        }
                    } ?: throw IllegalStateException("Cannot open destination for overwrite: $sourceUri")

                    outStream.use { out ->
                        FileInputStream(tempFile).use { input ->
                            input.copyTo(out, bufferSize = 64 * 1024)
                            out.flush()
                        }
                    }
                } catch (writeError: Throwable) {
                    try {
                        val restoreStream = if (sourceUri.scheme == "file" || sourceUri.scheme == null) {
                            FileOutputStream(File(sourceUri.path ?: sourceUri.toString()), false)
                        } else {
                            try {
                                context.contentResolver.openOutputStream(sourceUri, "wt")
                            } catch (_: Exception) {
                                context.contentResolver.openOutputStream(sourceUri, "w")
                            }
                        } ?: throw IllegalStateException("Could not reopen the original video for recovery")

                        restoreStream.use { out ->
                            FileInputStream(backupFile).use { input ->
                                input.copyTo(out, bufferSize = 64 * 1024)
                                out.flush()
                            }
                        }
                    } catch (restoreError: Throwable) {
                        writeError.addSuppressed(restoreError)
                    }
                    throw writeError
                }

                if (sourceUri.scheme == "content") {
                    try {
                        val cv = ContentValues().apply {
                            put(MediaStore.Video.Media.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
                            put(MediaStore.Video.Media.DURATION, trimmedDurationMs)
                        }
                        context.contentResolver.update(sourceUri, cv, null, null)
                    } catch (_: Throwable) {}
                }

                ImageCacheEvictor.evictMedia(context, sourceUri)
                try {
                    MediaSyncEngine.getInstance(context).syncDelta()
                } catch (_: Throwable) {}
                sourceUri
            } finally {
                backupFile.delete()
            }
        } else {
            val nowMs = System.currentTimeMillis()
            val displayName = VideoTrimMath.buildTrimmedDisplayName(originalDisplayName, nowMs)
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Photon Gallery")
                put(MediaStore.Video.Media.DURATION, trimmedDurationMs)
                put(MediaStore.Video.Media.DATE_ADDED, nowMs / 1000L)
                put(MediaStore.Video.Media.DATE_TAKEN, nowMs)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }

            val destUri = context.contentResolver.insert(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                values
            ) ?: throw IllegalStateException("MediaStore video insert failed")

            try {
                val outStream = context.contentResolver.openOutputStream(destUri)
                    ?: throw IllegalStateException("Cannot open output stream for $destUri")
                outStream.use { out ->
                    FileInputStream(tempFile).use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                    }
                }

                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                val published = context.contentResolver.update(destUri, values, null, null)
                check(published > 0) { "Could not publish the exported video" }

                try {
                    MediaSyncEngine.getInstance(context).syncDelta()
                } catch (_: Throwable) {}
                destUri
            } catch (error: Throwable) {
                // Never leave a broken or permanently pending video in the user's gallery.
                runCatching { context.contentResolver.delete(destUri, null, null) }
                throw error
            }
        }
    }
}

@OptIn(UnstableApi::class)
@androidx.annotation.RequiresApi(26)
private class SharpenConvolution(
    private val amount: Float
) : SeparableConvolution() {
    override fun getConvolution(presentationTimeUs: Long): ConvolutionFunction1D {
        val edgeWeight = amount.coerceIn(0f, 1f) * 0.075f
        val centerWeight = 1f + 2f * edgeWeight
        return object : ConvolutionFunction1D {
            override fun domainStart(): Float = -1.5f
            override fun domainEnd(): Float = 1.5f
            override fun value(samplePosition: Float): Float = when {
                kotlin.math.abs(samplePosition) < 0.5f -> centerWeight
                kotlin.math.abs(samplePosition) < 1.5f -> -edgeWeight
                else -> 0f
            }
        }
    }
}

@OptIn(UnstableApi::class)
private class VolumeGainAudioProcessor(
    private val gain: Float
) : BaseAudioProcessor() {
    private var configuredEncoding: Int = androidx.media3.common.C.ENCODING_INVALID

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        configuredEncoding = inputAudioFormat.encoding
        return if (
            configuredEncoding == androidx.media3.common.C.ENCODING_PCM_16BIT ||
            configuredEncoding == androidx.media3.common.C.ENCODING_PCM_FLOAT
        ) {
            inputAudioFormat
        } else {
            AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val out = replaceOutputBuffer(remaining)
        if (configuredEncoding == androidx.media3.common.C.ENCODING_PCM_FLOAT) {
            while (inputBuffer.remaining() >= Float.SIZE_BYTES) {
                val sample = inputBuffer.getFloat()
                out.putFloat((sample * gain).coerceIn(-1f, 1f))
            }
        } else {
            while (inputBuffer.remaining() >= Short.SIZE_BYTES) {
                val sample = inputBuffer.getShort().toInt()
                val scaled = (sample * gain).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                out.putShort(scaled.toShort())
            }
        }
        out.flip()
    }
}
