package com.inferno.gallery.ui.video

import android.content.ContentValues
import android.content.Context
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.media.MediaMetadataRetriever
import android.media.MediaFormat
import android.net.Uri
import android.provider.MediaStore
import android.text.Spannable
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import androidx.media3.common.Effect
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.Brightness
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.Contrast
import androidx.media3.effect.ConvolutionFunction1D
import androidx.media3.effect.Crop
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SeparableConvolution
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextOverlay
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Effects
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Size
import androidx.media3.common.MediaItem
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import com.inferno.gallery.data.MediaSyncEngine
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/** Multi-clip Media3 export with optional audio/video crossfades. Source files are never modified. */
@OptIn(UnstableApi::class)
object VideoMontageEngine {
    @OptIn(UnstableApi::class)
    suspend fun concatenate(
        context: Context,
        sourceUris: List<Uri>,
        muteAudio: Boolean = false,
        speed: Float = 1f,
        rotationDegreesCw: Int = 0,
        straightenDegrees: Float = 0f,
        flipHorizontal: Boolean = false,
        flipVertical: Boolean = false,
        crop: VideoCropRect = VideoCropRect(),
        colorAdjustments: VideoColorAdjustments = VideoColorAdjustments(),
        audioVolume: Float = 1f,
        resolution: VideoExportResolution = VideoExportResolution.ORIGINAL,
        overlayText: String? = null,
        externalAudioUri: Uri? = null,
        externalAudioVolume: Float = 1f,
        drawingStrokes: List<VideoDrawStroke> = emptyList(),
        crossfadeDurationMs: Long = 0L,
        stabilizationStrength: Float = 0f,
        onProgress: (Float) -> Unit = {}
    ): Result<Uri> {
        if (sourceUris.size < 2) {
            return Result.failure(IllegalArgumentException("Select at least two videos"))
        }

        val resolver = context.contentResolver
        val uniqueUris = sourceUris.distinct()
        if (uniqueUris.size < 2) {
            return Result.failure(IllegalArgumentException("Select at least two different videos"))
        }
        val clipInfos = withContext(Dispatchers.IO) {
            uniqueUris.map { uri -> uri to readVideoInfo(context.applicationContext, uri) }
        }
        if (clipInfos.any { (_, info) -> info.durationMs <= 0L }) {
            return Result.failure(
                IllegalArgumentException("One or more selected clips have an unreadable duration")
            )
        }
        val firstDimensions = clipInfos.firstOrNull { (_, info) ->
            info.width > 0 && info.height > 0
        }?.second
        val outputDurationsMs = clipInfos.map { (_, info) ->
            VideoTrimMath.computeOutputDurationMs(info.durationMs, speed)
        }
        val montageTimeline = MontageCrossfadeMath.buildTimeline(
            clipDurationsMs = outputDurationsMs,
            requestedFadeDurationMs = crossfadeDurationMs
        )
        val transitionDurationsMs = montageTimeline.transitionDurationsMs
        val clipStartOffsetsMs = montageTimeline.clipStartOffsetsMs
        val totalOutputDurationMs = montageTimeline.totalDurationMs
        val outputSize = firstDimensions?.let { dimensions ->
            VideoTrimMath.computeTargetResolution(
                sourceWidth = dimensions.width,
                sourceHeight = dimensions.height,
                rotationDegreesCw = rotationDegreesCw,
                preset = resolution,
                crop = crop
            ) ?: VideoTrimMath.computeCroppedDimensions(
                dimensions.width,
                dimensions.height,
                rotationDegreesCw,
                crop
            )
        }
        val crossfadeRequested = transitionDurationsMs.any { it > 0L }
        if (crossfadeRequested && clipInfos.any { (_, info) -> info.isHdr }) {
            return Result.failure(
                IllegalArgumentException("Montage crossfade currently supports SDR clips only")
            )
        }
        if (crossfadeRequested && outputSize == null) {
            return Result.failure(
                IllegalArgumentException("Could not determine output dimensions for montage crossfade")
            )
        }
        val useCrossfade = crossfadeRequested
        val stabilizationEnabled = stabilizationStrength > 0.01f
        val stabilizationPlans = try {
            if (stabilizationEnabled) {
                clipInfos.mapIndexed { index, (uri, info) ->
                    VideoStabilizationAnalyzer.analyze(
                        context = context.applicationContext,
                        sourceUri = uri,
                        startMs = 0L,
                        endMs = info.durationMs,
                        strength = stabilizationStrength,
                        onProgress = { progress ->
                            onProgress(0.05f * (index + progress) / clipInfos.size.toFloat())
                        }
                    ).also {
                        onProgress(0.05f * (index + 1) / clipInfos.size.toFloat())
                    }
                }
            } else {
                List(clipInfos.size) { null }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return Result.failure(error)
        }
        var drawingOverlayBitmap: Bitmap? = null
        var gapPlaceholderFile: File? = null
        try {
            if (drawingStrokes.isNotEmpty() && outputSize != null) {
                // Assign inside the dispatched block so cancellation cannot lose the bitmap
                // reference before the cleanup path runs.
                withContext(Dispatchers.Default) {
                    val targetWidth = outputSize?.first?.takeIf { it > 0 } ?: 1920
                    val targetHeight = outputSize?.second?.takeIf { it > 0 } ?: 1080
                    val scale = minOf(1f, 1920f / maxOf(targetWidth, targetHeight).toFloat())
                    val bitmapWidth = (targetWidth * scale).roundToInt().coerceAtLeast(1)
                    val bitmapHeight = (targetHeight * scale).roundToInt().coerceAtLeast(1)
                    drawingOverlayBitmap = createDrawingOverlayBitmap(
                        drawingStrokes,
                        bitmapWidth,
                        bitmapHeight
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            drawingOverlayBitmap?.takeIf { !it.isRecycled }?.recycle()
            throw cancelled
        } catch (error: Throwable) {
            drawingOverlayBitmap?.takeIf { !it.isRecycled }?.recycle()
            return Result.failure(error)
        }

        val editedItems = try {
            withContext(Dispatchers.IO) {
                clipInfos.mapIndexed { index, (uri, _) ->
                    createEditedItem(
                        context = context.applicationContext,
                        uri = uri,
                        outputSize = outputSize,
                        muteAudio = muteAudio,
                        speed = speed,
                        rotationDegreesCw = rotationDegreesCw,
                        straightenDegrees = straightenDegrees,
                        flipHorizontal = flipHorizontal,
                        flipVertical = flipVertical,
                        crop = crop,
                        colorAdjustments = colorAdjustments,
                        audioVolume = audioVolume,
                        drawingOverlayBitmap = drawingOverlayBitmap,
                        outputDurationMs = outputDurationsMs[index],
                        stabilizationPlan = stabilizationPlans[index],
                        fadeInDurationMs = transitionDurationsMs.getOrElse(index - 1) { 0L },
                        fadeOutDurationMs = transitionDurationsMs.getOrNull(index) ?: 0L,
                        overlayText = overlayText
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            drawingOverlayBitmap?.takeIf { !it.isRecycled }?.recycle()
            throw cancelled
        } catch (error: Throwable) {
            drawingOverlayBitmap?.takeIf { !it.isRecycled }?.recycle()
            return Result.failure(error)
        }

        val exportSetup = try {
            val sequences = if (useCrossfade) {
                val placeholder = withContext(Dispatchers.IO) {
                    createBlackGapPlaceholder(context.cacheDir)
                }
                gapPlaceholderFile = placeholder
                clipInfos.indices.map { index ->
                    val sequenceItems = mutableListOf<EditedMediaItem>()
                    val offsetMs = clipStartOffsetsMs[index]
                    if (offsetMs > 0L) {
                        sequenceItems.add(createGapPlaceholderItem(placeholder, offsetMs, outputSize))
                    }
                    sequenceItems.add(editedItems[index])
                    // Keep the first real video stream as the compositor's primary clock for
                    // the entire export. The trailing transparent placeholder is hidden by its
                    // zero alpha after clip zero ends.
                    if (index == 0) {
                        val tailDurationMs = (totalOutputDurationMs - outputDurationsMs[0]).coerceAtLeast(0L)
                        if (tailDurationMs > 0L) {
                            sequenceItems.add(createGapPlaceholderItem(placeholder, tailDurationMs, outputSize))
                        }
                    }
                    EditedMediaItemSequence(sequenceItems)
                }.toMutableList()
            } else {
                mutableListOf(EditedMediaItemSequence(editedItems))
            }
            val externalAudioDurationMs = externalAudioUri?.let { uri ->
                withContext(Dispatchers.IO) { readVideoInfo(context.applicationContext, uri).durationMs }
            } ?: 0L
            val externalAudioClipDurationMs = if (externalAudioDurationMs > 0L) {
                minOf(totalOutputDurationMs, externalAudioDurationMs)
            } else {
                totalOutputDurationMs
            }
            if (externalAudioUri != null && externalAudioClipDurationMs > 0L) {
                val audioClipping = MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(0L)
                    .setEndPositionMs(externalAudioClipDurationMs)
                    .build()
                val audioItem = EditedMediaItem.Builder(
                    MediaItem.Builder()
                        .setUri(externalAudioUri)
                        .setClippingConfiguration(audioClipping)
                        .build()
                )
                    .setRemoveVideo(true)
                    .setEffects(
                        Effects(
                            if (abs(externalAudioVolume - 1f) > 0.01f) {
                                listOf(MontageVolumeAudioProcessor(externalAudioVolume.coerceIn(0f, 1.5f)))
                            } else {
                                emptyList()
                            },
                            emptyList()
                        )
                    )
                    .build()
                sequences.add(EditedMediaItemSequence(audioItem))
            }
            val compositionBuilder = Composition.Builder(ImmutableList.copyOf(sequences))
            if (useCrossfade) {
                compositionBuilder.setVideoCompositorSettings(
                    MontageCrossfadeCompositorSettings(
                        outputWidth = outputSize?.first,
                        outputHeight = outputSize?.second,
                        clipStartOffsetsMs = clipStartOffsetsMs,
                        clipDurationsMs = outputDurationsMs,
                        fadeOutDurationsMs = transitionDurationsMs + listOf(0L)
                    )
                )
            }
            val builtComposition = compositionBuilder.build()
            val builtTempFile = File.createTempFile("photon_montage_", ".mp4", context.cacheDir)
            builtComposition to builtTempFile
        } catch (cancelled: CancellationException) {
            drawingOverlayBitmap?.takeIf { !it.isRecycled }?.recycle()
            gapPlaceholderFile?.delete()
            throw cancelled
        } catch (error: Throwable) {
            drawingOverlayBitmap?.takeIf { !it.isRecycled }?.recycle()
            gapPlaceholderFile?.delete()
            return Result.failure(error)
        }
        val composition = exportSetup.first
        val tempFile = exportSetup.second
        val completion = CompletableDeferred<Result<File>>()

        var activeTransformer: Transformer? = null
        return try {
            val transformer = withContext(Dispatchers.Main.immediate) {
                Transformer.Builder(context.applicationContext)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            completion.complete(Result.success(tempFile))
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException
                        ) {
                            completion.complete(Result.failure(exportException))
                        }
                    })
                    .build()
                    .also {
                        activeTransformer = it
                        it.start(composition, tempFile.absolutePath)
                    }
            }
            val progressHolder = ProgressHolder()
            while (!completion.isCompleted) {
                val progressState = withContext(Dispatchers.Main.immediate) {
                    transformer.getProgress(progressHolder)
                }
                if (progressState == Transformer.PROGRESS_STATE_AVAILABLE) {
                    withContext(Dispatchers.Main.immediate) {
                        val transformerProgress = (progressHolder.progress / 100f).coerceIn(0f, 0.99f)
                        val analysisBase = if (stabilizationEnabled) 0.05f else 0f
                        onProgress(analysisBase + transformerProgress * (1f - analysisBase))
                    }
                }
                delay(250L)
            }
            val exported = completion.await().getOrElse { throw it }
            val destination = withContext(Dispatchers.IO) {
                check(exported.isFile && exported.length() > 0L) { "The montage export was empty" }
                val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "Photon_Montage_${System.currentTimeMillis()}.mp4")
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    "${android.os.Environment.DIRECTORY_MOVIES}/Photon Gallery/Montages/"
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
                val destination = resolver.insert(
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    values
                ) ?: throw IllegalStateException("Could not create montage in MediaStore")
                var isPublished = false
                try {
                    FileInputStream(exported).use { input ->
                        resolver.openOutputStream(destination, "w")?.use { output ->
                            input.copyTo(output)
                        } ?: throw IllegalStateException("Could not write montage to MediaStore")
                    }
                    val published = resolver.update(
                        destination,
                        ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                        null,
                        null
                    )
                    check(published > 0) { "Could not publish the montage" }
                    isPublished = true
                    try {
                        MediaSyncEngine.getInstance(context.applicationContext).syncDelta()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        // The exported file is already published; indexing can retry independently.
                    }
                    destination
                } catch (error: Throwable) {
                    if (!isPublished) {
                        runCatching { resolver.delete(destination, null, null) }
                    }
                    throw error
                }
            }
            onProgress(1f)
            Result.success(destination)
        } catch (cancelled: CancellationException) {
            // Cancellation is a control signal, not an export failure. Let the caller stop
            // its progress UI and release its job normally; finally still cancels Transformer.
            throw cancelled
        } catch (error: Throwable) {
            Result.failure(error)
        } finally {
            // The export may be cancelled while Transformer is being created or started.
            // Keep the reference before entering the cancellable UI dispatcher so every
            // partially-started export is still stopped and its cache file is removed.
            val runningTransformer = activeTransformer
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                if (runningTransformer != null && !completion.isCompleted) {
                    runningTransformer.cancel()
                }
            }
            withContext(NonCancellable + Dispatchers.IO) {
                tempFile.delete()
                gapPlaceholderFile?.delete()
            }
            drawingOverlayBitmap?.takeIf { !it.isRecycled }?.recycle()
        }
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
                        stroke.points.drop(1).forEach { point -> lineTo(point.x * width, point.y * height) }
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
    private fun createEditedItem(
        context: Context,
        uri: Uri,
        outputSize: Pair<Int, Int>?,
        muteAudio: Boolean,
        speed: Float,
        rotationDegreesCw: Int,
        straightenDegrees: Float,
        flipHorizontal: Boolean,
        flipVertical: Boolean,
        crop: VideoCropRect,
        colorAdjustments: VideoColorAdjustments,
        audioVolume: Float,
        drawingOverlayBitmap: Bitmap?,
        outputDurationMs: Long,
        stabilizationPlan: VideoStabilizationPlan?,
        fadeInDurationMs: Long,
        fadeOutDurationMs: Long,
        overlayText: String?
    ): EditedMediaItem {
        val videoEffects = mutableListOf<Effect>()
        val audioProcessors = mutableListOf<AudioProcessor>()
        stabilizationPlan?.let { plan ->
            videoEffects.add(VideoStabilizationTransformation(plan))
        }
        val normalizedRotation = ((rotationDegreesCw % 360) + 360) % 360
        val safeStraighten = straightenDegrees.coerceIn(-15f, 15f)

        if (normalizedRotation != 0 || abs(safeStraighten) > 0.01f || flipHorizontal || flipVertical) {
            val scaleX = if (flipHorizontal) -1f else 1f
            val scaleY = if (flipVertical) -1f else 1f
            val straightenScale = (1.0 / cos(kotlin.math.abs(Math.toRadians(safeStraighten.toDouble()))))
                .toFloat().coerceIn(1f, 1.12f)
            videoEffects.add(
                ScaleAndRotateTransformation.Builder()
                    .setScale(scaleX * straightenScale, scaleY * straightenScale)
                    .setRotationDegrees(VideoTrimMath.toMedia3RotationCcw(normalizedRotation) - safeStraighten)
                    .build()
            )
        }

        val safeCrop = crop.normalized()
        if (!safeCrop.isUncropped) {
            val ndc = VideoTrimMath.toMedia3CropNdc(safeCrop)
            videoEffects.add(Crop(ndc[0], ndc[1], ndc[2], ndc[3]))
        }

        val brightness = colorAdjustments.brightness.coerceIn(-0.8f, 0.8f)
        val contrast = colorAdjustments.contrast.coerceIn(-0.8f, 0.8f)
        val saturation = colorAdjustments.saturation.coerceIn(-1f, 1f)
        if (abs(brightness) >= 0.01f) videoEffects.add(Brightness(brightness * 0.5f))
        if (abs(contrast) >= 0.01f) videoEffects.add(Contrast(contrast))
        if (abs(saturation) >= 0.01f) {
            videoEffects.add(HslAdjustment.Builder().adjustSaturation(saturation * 100f).build())
        }

        val warmth = colorAdjustments.temperature.coerceIn(-0.5f, 0.5f)
        val tint = colorAdjustments.tint.coerceIn(-0.5f, 0.5f)
        if (abs(warmth) >= 0.01f || abs(tint) >= 0.01f) {
            videoEffects.add(
                RgbAdjustment.Builder()
                    .setRedScale((1f + warmth * 0.22f + tint * 0.10f).coerceAtLeast(0.1f))
                    .setGreenScale((1f + warmth * 0.015f - tint * 0.16f).coerceAtLeast(0.1f))
                    .setBlueScale((1f - warmth * 0.22f + tint * 0.10f).coerceAtLeast(0.1f))
                    .build()
            )
        }
        val sharpness = colorAdjustments.sharpness.coerceIn(0f, 1f)
        if (sharpness >= 0.01f) videoEffects.add(MontageSharpenConvolution(sharpness))

        if (outputSize != null && outputSize.first > 0 && outputSize.second > 0) {
            videoEffects.add(
                Presentation.createForWidthAndHeight(
                    outputSize.first,
                    outputSize.second,
                    Presentation.LAYOUT_SCALE_TO_FIT
                )
            )
        }

        // Draw annotations in output-frame coordinates so crop/rotation/flip do not
        // transform the user's strokes along with the source footage.
        drawingOverlayBitmap?.takeIf { !it.isRecycled }?.let { bitmap ->
            videoEffects.add(
                OverlayEffect(
                    ImmutableList.of<TextureOverlay>(BitmapOverlay.createStaticBitmapOverlay(bitmap))
                )
            )
        }

        val safeText = overlayText?.trim()?.take(80)
        if (!safeText.isNullOrEmpty()) {
            val styledText = SpannableString(safeText).apply {
                setSpan(ForegroundColorSpan(Color.WHITE), 0, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(BackgroundColorSpan(Color.argb(150, 0, 0, 0)), 0, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val settings = StaticOverlaySettings.Builder()
                .setOverlayFrameAnchor(0f, -0.82f)
                .setBackgroundFrameAnchor(0f, -0.82f)
                .setScale(0.65f, 0.65f)
                .build()
            videoEffects.add(OverlayEffect(ImmutableList.of<TextureOverlay>(TextOverlay.createStaticTextOverlay(styledText, settings))))
        }

        val safeSpeed = speed.coerceIn(0.25f, 4f)
        if (abs(safeSpeed - 1f) > 0.01f) {
            videoEffects.add(SpeedChangeEffect(safeSpeed))
            if (!muteAudio) {
                audioProcessors.add(SonicAudioProcessor().apply {
                    setSpeed(safeSpeed)
                    setPitch(1f)
                })
            }
        }
        val safeGain = audioVolume.coerceIn(0f, 1.5f)
        if (!muteAudio && (fadeInDurationMs > 0L || fadeOutDurationMs > 0L)) {
            audioProcessors.add(
                MontageEnvelopeAudioProcessor(
                    gain = safeGain,
                    durationMs = outputDurationMs,
                    fadeInDurationMs = fadeInDurationMs,
                    fadeOutDurationMs = fadeOutDurationMs
                )
            )
        } else if (!muteAudio && abs(safeGain - 1f) > 0.01f) {
            audioProcessors.add(MontageVolumeAudioProcessor(safeGain))
        }

        val effects = if (videoEffects.isEmpty() && audioProcessors.isEmpty()) {
            Effects.EMPTY
        } else {
            Effects(audioProcessors, videoEffects)
        }
        return EditedMediaItem.Builder(MediaItem.fromUri(uri))
            .setRemoveAudio(muteAudio)
            .setEffects(effects)
            .build()
    }

    private data class MontageVideoInfo(
        val width: Int,
        val height: Int,
        val durationMs: Long,
        val isHdr: Boolean
    )

    private fun readVideoInfo(context: Context, uri: Uri): MontageVideoInfo {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val rawWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val rawHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val colorTransfer = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER)?.toIntOrNull()
            val isHdr = colorTransfer == MediaFormat.COLOR_TRANSFER_ST2084 ||
                colorTransfer == MediaFormat.COLOR_TRANSFER_HLG
            val (width, height) = if (rotation == 90 || rotation == 270) rawHeight to rawWidth else rawWidth to rawHeight
            MontageVideoInfo(width, height, duration.coerceAtLeast(0L), isHdr)
        } catch (_: Throwable) {
            MontageVideoInfo(0, 0, 0L, false)
        } finally {
            try { retriever.release() } catch (_: Throwable) {}
        }
    }
}

internal object MontageCrossfadeMath {
    data class Timeline(
        val clipStartOffsetsMs: List<Long>,
        val transitionDurationsMs: List<Long>,
        val totalDurationMs: Long
    )

    fun buildTimeline(
        clipDurationsMs: List<Long>,
        requestedFadeDurationMs: Long
    ): Timeline {
        if (clipDurationsMs.isEmpty()) return Timeline(emptyList(), emptyList(), 0L)
        val transitions = if (requestedFadeDurationMs > 0L) {
            (0 until (clipDurationsMs.size - 1)).map { index ->
                minOf(
                    requestedFadeDurationMs,
                    clipDurationsMs[index].coerceAtLeast(0L) / 2L,
                    clipDurationsMs[index + 1].coerceAtLeast(0L) / 2L
                )
            }
        } else {
            List((clipDurationsMs.size - 1).coerceAtLeast(0)) { 0L }
        }
        val offsets = MutableList(clipDurationsMs.size) { 0L }
        for (index in 1 until clipDurationsMs.size) {
            offsets[index] = VideoTrimMath.safeAddDurationMs(
                offsets[index - 1],
                (clipDurationsMs[index - 1] - transitions[index - 1]).coerceAtLeast(0L)
            )
        }
        val total = VideoTrimMath.safeAddDurationMs(
            offsets.last(),
            clipDurationsMs.last().coerceAtLeast(0L)
        )
        return Timeline(offsets, transitions, total)
    }

    fun audioGainAt(
        timeMs: Long,
        clipDurationMs: Long,
        fadeInDurationMs: Long,
        fadeOutDurationMs: Long,
        baseGain: Float
    ): Float {
        if (clipDurationMs <= 0L || timeMs >= clipDurationMs) return 0f
        val time = timeMs.coerceAtLeast(0L)
        val fadeIn = if (fadeInDurationMs > 0L) {
            (time.toFloat() / fadeInDurationMs.toFloat()).coerceIn(0f, 1f)
        } else 1f
        val fadeOut = if (fadeOutDurationMs > 0L && time > clipDurationMs - fadeOutDurationMs) {
            ((clipDurationMs - time).toFloat() / fadeOutDurationMs.toFloat()).coerceIn(0f, 1f)
        } else 1f
        return baseGain.coerceIn(0f, 1.5f) * minOf(fadeIn, fadeOut)
    }

    fun alphaScaleAt(
        timeMs: Long,
        clipStartMs: Long,
        clipDurationMs: Long,
        fadeOutDurationMs: Long
    ): Float {
        if (clipDurationMs <= 0L || timeMs < clipStartMs) return 0f
        val clipEndMs = VideoTrimMath.safeAddDurationMs(clipStartMs, clipDurationMs)
        if (timeMs >= clipEndMs) return 0f
        if (fadeOutDurationMs <= 0L) return 1f
        val fadeOutStartMs = (clipEndMs - fadeOutDurationMs).coerceAtLeast(clipStartMs)
        if (timeMs <= fadeOutStartMs) return 1f
        return ((clipEndMs - timeMs).toFloat() / fadeOutDurationMs.toFloat()).coerceIn(0f, 1f)
    }
}

@OptIn(UnstableApi::class)
private class MontageCrossfadeCompositorSettings(
    private val outputWidth: Int?,
    private val outputHeight: Int?,
    private val clipStartOffsetsMs: List<Long>,
    private val clipDurationsMs: List<Long>,
    private val fadeOutDurationsMs: List<Long>
) : VideoCompositorSettings {
    override fun getOutputSize(inputSizes: List<Size>): Size {
        val width = outputWidth?.takeIf { it > 0 }
        val height = outputHeight?.takeIf { it > 0 }
        return if (width != null && height != null) {
            Size(width, height)
        } else {
            inputSizes.firstOrNull() ?: Size(1, 1)
        }
    }

    override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings {
        // Input IDs follow the clip sequence order. The first real video sequence remains
        // primary and is extended with an invisible image after its clip ends.
        val index = inputId.coerceIn(0, clipStartOffsetsMs.lastIndex)
        val alpha = MontageCrossfadeMath.alphaScaleAt(
            timeMs = (presentationTimeUs / 1_000L).coerceAtLeast(0L),
            clipStartMs = clipStartOffsetsMs[index],
            clipDurationMs = clipDurationsMs[index],
            fadeOutDurationMs = fadeOutDurationsMs.getOrElse(index) { 0L }
        )
        return StaticOverlaySettings.Builder().setAlphaScale(alpha).build()
    }
}

private fun createBlackGapPlaceholder(cacheDir: File): File {
    val file = File.createTempFile("photon_montage_gap_", ".png", cacheDir)
    val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    try {
        bitmap.eraseColor(Color.BLACK)
        FileOutputStream(file).use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                "Could not encode montage gap placeholder"
            }
        }
        return file
    } catch (error: Throwable) {
        file.delete()
        throw error
    } finally {
        if (!bitmap.isRecycled) bitmap.recycle()
    }
}

@OptIn(UnstableApi::class)
private fun createGapPlaceholderItem(
    file: File,
    durationMs: Long,
    outputSize: Pair<Int, Int>?
): EditedMediaItem {
    val mediaItem = MediaItem.Builder()
        .setUri(Uri.fromFile(file))
        .setImageDurationMs(durationMs)
        .build()
    val placeholderEffects = outputSize?.takeIf { it.first > 0 && it.second > 0 }?.let { size ->
        Effects(
            emptyList(),
            listOf(
                Presentation.createForWidthAndHeight(
                    size.first,
                    size.second,
                    Presentation.LAYOUT_SCALE_TO_FIT
                )
            )
        )
    }
    return EditedMediaItem.Builder(mediaItem)
        .setRemoveAudio(true)
        .apply { if (placeholderEffects != null) setEffects(placeholderEffects) }
        .build()
}

@OptIn(UnstableApi::class)
private class MontageEnvelopeAudioProcessor(
    private val gain: Float,
    private val durationMs: Long,
    private val fadeInDurationMs: Long,
    private val fadeOutDurationMs: Long
) : androidx.media3.common.audio.BaseAudioProcessor() {
    private var configuredEncoding: Int = androidx.media3.common.C.ENCODING_INVALID
    private var sampleRate = 0
    private var channelCount = 0
    private var processedSamples = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        configuredEncoding = inputAudioFormat.encoding
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        return if (
            configuredEncoding == androidx.media3.common.C.ENCODING_PCM_16BIT ||
            configuredEncoding == androidx.media3.common.C.ENCODING_PCM_FLOAT
        ) {
            inputAudioFormat
        } else {
            AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun onFlush() {
        processedSamples = 0L
    }

    private fun gainAtCurrentSample(): Float {
        if (sampleRate <= 0 || channelCount <= 0) return gain.coerceIn(0f, 1.5f)
        val frameIndex = processedSamples / channelCount
        val timeMs = frameIndex * 1_000L / sampleRate
        return MontageCrossfadeMath.audioGainAt(
            timeMs = timeMs,
            clipDurationMs = durationMs,
            fadeInDurationMs = fadeInDurationMs,
            fadeOutDurationMs = fadeOutDurationMs,
            baseGain = gain
        )
    }

    override fun queueInput(inputBuffer: java.nio.ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val output = replaceOutputBuffer(remaining)
        if (configuredEncoding == androidx.media3.common.C.ENCODING_PCM_FLOAT) {
            while (inputBuffer.remaining() >= Float.SIZE_BYTES) {
                val sampleGain = gainAtCurrentSample()
                output.putFloat((inputBuffer.getFloat() * sampleGain).coerceIn(-1f, 1f))
                processedSamples++
            }
        } else {
            while (inputBuffer.remaining() >= Short.SIZE_BYTES) {
                val sampleGain = gainAtCurrentSample()
                val sample = inputBuffer.getShort().toInt()
                output.putShort((sample * sampleGain).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
                processedSamples++
            }
        }
        output.flip()
    }
}

@OptIn(UnstableApi::class)
@androidx.annotation.RequiresApi(26)
private class MontageSharpenConvolution(private val amount: Float) : SeparableConvolution() {
    override fun getConvolution(presentationTimeUs: Long): ConvolutionFunction1D {
        val edge = amount.coerceIn(0f, 1f) * 0.075f
        val center = 1f + 2f * edge
        return object : ConvolutionFunction1D {
            override fun domainStart() = -1.5f
            override fun domainEnd() = 1.5f
            override fun value(samplePosition: Float) = when {
                kotlin.math.abs(samplePosition) < 0.5f -> center
                kotlin.math.abs(samplePosition) < 1.5f -> -edge
                else -> 0f
            }
        }
    }
}

@OptIn(UnstableApi::class)
private class MontageVolumeAudioProcessor(private val gain: Float) : androidx.media3.common.audio.BaseAudioProcessor() {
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

    override fun queueInput(inputBuffer: java.nio.ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val output = replaceOutputBuffer(remaining)
        if (configuredEncoding == androidx.media3.common.C.ENCODING_PCM_FLOAT) {
            while (inputBuffer.remaining() >= Float.SIZE_BYTES) {
                val sample = inputBuffer.getFloat()
                output.putFloat((sample * gain).coerceIn(-1f, 1f))
            }
        } else {
            while (inputBuffer.remaining() >= Short.SIZE_BYTES) {
                val sample = inputBuffer.getShort().toInt()
                output.putShort((sample * gain).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            }
        }
        output.flip()
    }
}
