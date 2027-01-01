package com.inferno.gallery.ui.video

import android.graphics.Bitmap
import kotlin.math.sqrt

enum class VideoFilterPreset(val title: String, val adjustments: VideoColorAdjustments) {
    NONE("Original", VideoColorAdjustments()),
    VIVID("Vivid", VideoColorAdjustments(brightness = 0.03f, contrast = 0.16f, saturation = 0.28f)),
    SOFT("Soft", VideoColorAdjustments(brightness = 0.04f, contrast = -0.12f, saturation = -0.05f)),
    FADED("Fade", VideoColorAdjustments(brightness = 0.08f, contrast = -0.22f, saturation = -0.12f)),
    MONO("Mono", VideoColorAdjustments(contrast = 0.12f, saturation = -1f)),
    CINEMA("Cinema", VideoColorAdjustments(brightness = -0.03f, contrast = 0.18f, saturation = -0.16f));

    fun atIntensity(intensity: Float): VideoColorAdjustments {
        val amount = intensity.coerceIn(0f, 1f)
        return VideoColorAdjustments(
            brightness = adjustments.brightness * amount,
            contrast = adjustments.contrast * amount,
            saturation = adjustments.saturation * amount
        )
    }
}

/** Lightweight, deterministic enhancement estimate; runs locally on a sampled frame. */
object VideoAutoEnhance {
    fun analyze(bitmap: Bitmap): VideoColorAdjustments {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return VideoColorAdjustments()

        val stepX = (width / 64).coerceAtLeast(1)
        val stepY = (height / 64).coerceAtLeast(1)
        val pixels = IntArray(((width + stepX - 1) / stepX) * ((height + stepY - 1) / stepY))
        var index = 0
        var lumaSum = 0.0
        var lumaSquaredSum = 0.0
        var saturationSum = 0.0
        var count = 0

        for (y in 0 until height step stepY) {
            for (x in 0 until width step stepX) {
                val color = bitmap.getPixel(x, y)
                val r = ((color shr 16) and 0xFF) / 255.0
                val g = ((color shr 8) and 0xFF) / 255.0
                val b = (color and 0xFF) / 255.0
                val luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
                val max = maxOf(r, g, b)
                val min = minOf(r, g, b)
                val saturation = if (max <= 0.0001) 0.0 else (max - min) / max
                lumaSum += luma
                lumaSquaredSum += luma * luma
                saturationSum += saturation
                count++
            }
        }

        if (count == 0) return VideoColorAdjustments()
        val mean = lumaSum / count
        val variance = (lumaSquaredSum / count - mean * mean).coerceAtLeast(0.0)
        val contrast = sqrt(variance)
        val saturation = saturationSum / count

        // Conservative corrections only; avoid trying to "fix" deliberately dark or flat scenes.
        val brightnessCorrection = ((0.46 - mean) * 0.85).coerceIn(-0.18, 0.18).toFloat()
        val contrastCorrection = ((0.20 - contrast) * 0.75).coerceIn(-0.16, 0.16).toFloat()
        val saturationCorrection = ((0.34 - saturation) * 0.35).coerceIn(-0.12, 0.12).toFloat()

        return VideoColorAdjustments(
            brightness = brightnessCorrection,
            contrast = contrastCorrection,
            saturation = saturationCorrection
        )
    }
}

/** Complete user-editable video state used by the editor's undo/redo history. */
data class VideoEditSnapshot(
    val startMs: Long,
    val endMs: Long,
    val muteAudio: Boolean,
    val playbackSpeed: Float,
    val rotationTurns: Int,
    val straightenDegrees: Float,
    val flipHorizontal: Boolean,
    val flipVertical: Boolean,
    val cropRect: VideoCropRect,
    val cropAspectPreset: Float?,
    val colorAdjustments: VideoColorAdjustments,
    val selectedFilter: VideoFilterPreset,
    val filterIntensity: Float,
    val overlayText: String,
    val audioVolume: Float,
    val selectedResolution: VideoExportResolution
)

/**
 * Lightweight frame-statistics auto-enhancement. It improves exposure, contrast and
 * saturation without uploading media or requiring another model.
 */
object VideoAutoEnhance {
    fun analyze(bitmap: android.graphics.Bitmap): VideoColorAdjustments {
        val stepX = (bitmap.width / 48).coerceAtLeast(1)
        val stepY = (bitmap.height / 48).coerceAtLeast(1)
        var count = 0
        var luminanceSum = 0.0
        var luminanceSquaredSum = 0.0
        var saturationSum = 0.0

        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                val pixel = bitmap.getPixel(x, y)
                val red = ((pixel shr 16) and 0xFF) / 255.0
                val green = ((pixel shr 8) and 0xFF) / 255.0
                val blue = (pixel and 0xFF) / 255.0
                val luminance = 0.2126 * red + 0.7152 * green + 0.0722 * blue
                val maximum = maxOf(red, green, blue)
                val minimum = minOf(red, green, blue)
                val saturation = if (maximum <= 0.001) 0.0 else (maximum - minimum) / maximum
                luminanceSum += luminance
                luminanceSquaredSum += luminance * luminance
                saturationSum += saturation
                count++
                x += stepX
            }
            y += stepY
        }

        if (count == 0) return VideoColorAdjustments()
        val mean = luminanceSum / count
        val variance = (luminanceSquaredSum / count - mean * mean).coerceAtLeast(0.0)
        val deviation = kotlin.math.sqrt(variance)
        val averageSaturation = saturationSum / count

        val brightness = ((0.48 - mean) * 0.35).toFloat().coerceIn(-0.12f, 0.12f)
        val contrast = ((0.28 - deviation) * 0.55).toFloat().coerceIn(-0.18f, 0.18f)
        val saturation = ((0.42 - averageSaturation) * 0.28).toFloat().coerceIn(-0.12f, 0.14f)
        return VideoColorAdjustments(
            brightness = brightness,
            contrast = contrast,
            saturation = saturation
        )
    }
}
