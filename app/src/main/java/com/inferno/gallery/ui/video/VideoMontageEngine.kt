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
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import com.inferno.gallery.data.MediaSyncEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean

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
        val sequence = EditedMediaItemSequence.Builder(editedItems).build()
        val composition = Composition.Builder(ImmutableList.of(sequence)).build()
        val completion = CompletableDeferred<Result<File>>()
        val cancelled = AtomicBoolean(false)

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
                .also { it.start(composition, tempFile.absolutePath) }
        }

        try {
            val exported = completion.await().getOrElse { throw it }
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
                withContext(Dispatchers.IO) {
                    MediaSyncEngine.getInstance(context.applicationContext).syncDelta()
                }
                onProgress(1f)
                Result.success(destination)
            } catch (error: Throwable) {
                runCatching { resolver.delete(destination, null, null) }
                throw error
            }
        } catch (error: Throwable) {
            Result.failure(error)
        } finally {
            cancelled.set(true)
            withContext(Dispatchers.IO) { tempFile.delete() }
            if (!completion.isCompleted) {
                withContext(Dispatchers.Main.immediate) { transformer.cancel() }
            }
        }
    }
}
