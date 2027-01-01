package com.inferno.gallery.ui.video

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import java.io.File
import java.io.FileInputStream

/** Sequential multi-clip export using Media3 Composition. No source files are modified. */
object VideoMontageEngine {
    suspend fun concatenate(
        context: Context,
        sourceUris: List<Uri>,
        onProgress: (Float) -> Unit = {}
    ): Result<Uri> {
        if (sourceUris.size < 2) {
            return Result.failure(IllegalArgumentException("Select at least two videos"))
        }

        val resolver = context.contentResolver
        val tempFile = File(context.cacheDir, "photon_montage_${System.currentTimeMillis()}.mp4")
        val editedItems = sourceUris.distinct().map { uri ->
            EditedMediaItem.Builder(MediaItem.fromUri(uri)).build()
        }
        if (editedItems.size < 2) {
            return Result.failure(IllegalArgumentException("Select at least two different videos"))
        }
        // Media3 1.3 exposes constructors for EditedMediaItemSequence (not a Builder).
        val sequence = EditedMediaItemSequence(editedItems)
        val composition = Composition.Builder(ImmutableList.of(sequence)).build()
        val completion = CompletableDeferred<Result<File>>()

        var activeTransformer: Transformer? = null
        try {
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
                        onProgress((progressHolder.progress / 100f).coerceIn(0f, 0.99f))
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
                try {
                    FileInputStream(exported).use { input ->
                        resolver.openOutputStream(destination, "w")?.use { output ->
                            input.copyTo(output)
                        } ?: throw IllegalStateException("Could not write montage to MediaStore")
                    }
                    resolver.update(
                        destination,
                        ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                        null,
                        null
                    )
                    MediaSyncEngine.getInstance(context.applicationContext).syncDelta()
                    destination
                } catch (error: Throwable) {
                    runCatching { resolver.delete(destination, null, null) }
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
            withContext(NonCancellable + Dispatchers.IO) { tempFile.delete() }
        }
    }
}
