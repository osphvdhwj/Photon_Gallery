package com.inferno.gallery.data.cloud

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.inferno.gallery.data.MediaSyncEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Imports user-selected cloud photos through Android Photo Picker.
 * On supported Android versions the system picker can expose Google Photos as a cloud
 * media provider. This is user-selected import, not full-library background synchronization.
 */
object GooglePhotosImport {
    suspend fun importSelected(context: Context, sourceUris: List<Uri>): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching {
                val resolver = context.contentResolver
                var imported = 0
                sourceUris.distinct().forEachIndexed { index, sourceUri ->
                    var displayName: String? = null
                    var mimeType: String? = null
                    runCatching {
                        resolver.query(
                            sourceUri,
                            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE),
                            null, null, null
                        )?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                displayName = cursor.getString(0)
                                mimeType = cursor.getString(1)
                            }
                        }
                    }
                    val resolvedMime = mimeType?.takeIf { it.isNotBlank() }
                        ?: resolver.getType(sourceUri)
                        ?: "image/jpeg"
                    if (!resolvedMime.startsWith("image/") && !resolvedMime.startsWith("video/")) {
                        return@forEachIndexed
                    }
                    val isVideo = resolvedMime.startsWith("video/")
                    val collection = if (isVideo) {
                        MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    } else {
                        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    }
                    val extension = if (isVideo) "mp4" else "jpg"
                    val rawName = displayName?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                        ?: "GooglePhotos_\${System.currentTimeMillis()}_$index.$extension"
                    val safeName = rawName.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                    val relativePath = if (isVideo) {
                        "\${android.os.Environment.DIRECTORY_MOVIES}/Photon Gallery/Google Photos/"
                    } else {
                        "\${android.os.Environment.DIRECTORY_PICTURES}/Photon Gallery/Google Photos/"
                    }
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                        put(MediaStore.MediaColumns.MIME_TYPE, resolvedMime.lowercase(Locale.ROOT))
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val destination = resolver.insert(collection, values)
                        ?: throw IllegalStateException("Could not create destination for $safeName")
                    try {
                        val copiedBytes = resolver.openInputStream(sourceUri)?.use { input ->
                            resolver.openOutputStream(destination, "w")?.use { output -> input.copyTo(output) } ?: 0L
                        } ?: 0L
                        if (copiedBytes <= 0L) throw IllegalStateException("Could not read selected media: $safeName")
                        resolver.update(destination, ContentValues().apply {
                            put(MediaStore.MediaColumns.IS_PENDING, 0)
                        }, null, null)
                        imported++
                    } catch (error: Throwable) {
                        runCatching { resolver.delete(destination, null, null) }
                        throw error
                    }
                }
                if (imported > 0) {
                    MediaSyncEngine.getInstance(context.applicationContext).syncDelta()
                }
                imported
            }
        }
}
