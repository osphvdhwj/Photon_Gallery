package com.inferno.gallery.data.metadata

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import com.inferno.gallery.data.MediaSyncEngine
import com.inferno.gallery.data.db.DatabaseProvider
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Connects the metadata editor with the existing gallery index after a new copy is saved.
 * It scans the copy, runs one existing quick sync, and updates the indexed row with the
 * edited capture date and GPS values. OCR/search results are cleared only for the new copy
 * so stale text never stays in the search index. Album relationships of the original are
 * untouched because the original file is never modified.
 */
object MetadataIndexSync {
    private const val TAG = "MetadataIndexSync"
    private val DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

    suspend fun onCopySaved(context: Context, outputUri: Uri, edited: EditableMetadata): Boolean =
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val path = resolveDocumentPath(appContext, outputUri)
            try {
                if (path == null) return@withContext false
                scanAndWait(appContext, path)
                // Index only the new copy through the existing targeted engine path. This is
                // idempotent and never triggers a full library sync.
                MediaSyncEngine.getInstance(appContext).indexPaths(
                    paths = listOf(path),
                    readExifMetadata = true
                ) { }
                val db = DatabaseProvider.getDatabase(appContext)
                val row = db.mediaDao().getMediaByPath(path) ?: return@withContext false

                val lat = edited.latitude.toDoubleOrNull()
                val lon = edited.longitude.toDoubleOrNull()
                val hasLocation = lat != null && lon != null
                val editedDateSec = parseEditedDateSeconds(edited.captureDate)
                val newDateAdded = editedDateSec ?: row.dateAdded
                val newDateModified = File(path).lastModified().takeIf { it > 0L }?.div(1000L) ?: row.dateModified
                val newSize = File(path).length().takeIf { it > 0L } ?: row.size

                db.mediaDao().updateIndexedMetadata(
                    id = row.id,
                    dateAdded = newDateAdded,
                    dateModified = newDateModified,
                    size = newSize,
                    latitude = if (hasLocation) lat else null,
                    longitude = if (hasLocation) lon else null
                )
                // A copy can reuse a destination path. Clear stale OCR/search data for it and
                // clear old geocoded place names so location search reflects the edited GPS.
                if (row.isIndexedOcr) {
                    db.mediaDao().resetOcrIndexStatusByIds(listOf(row.id))
                    DatabaseProvider.deleteFtsRows(db, listOf(row.id))
                }
                if (hasLocation) {
                    runCatching { db.placesDao().deleteGeocodedLocations(listOf(row.id)) }
                }
                true
            } catch (e: Exception) {
                // The copy is already safe on disk. Failure to refresh the index must not
                // pretend the database was updated; the normal sync will pick it up later.
                Log.w(TAG, "Metadata index refresh failed: ${e.message}")
                false
            }
        }

    private fun parseEditedDateSeconds(captureDate: String): Long? {
        if (captureDate.isBlank()) return null
        return runCatching {
            val local = LocalDateTime.parse(captureDate, DATE_FORMAT)
            local.atZone(ZoneId.systemDefault()).toEpochSecond()
        }.getOrNull()?.takeIf { it > 0L }
    }

    private suspend fun scanAndWait(context: Context, path: String) {
        withTimeoutOrNull(15_000L) {
            suspendCancellableCoroutine { continuation ->
                try {
                    MediaScannerConnection.scanFile(context, arrayOf(path), null) { _, _ ->
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                } catch (e: Exception) {
                    if (continuation.isActive) continuation.resume(Unit)
                }
            }
        }
    }

    private fun resolveDocumentPath(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.path
        return runCatching {
            when (uri.authority) {
                "com.android.externalstorage.documents" -> {
                    val docId = DocumentsContract.getDocumentId(uri)
                    val volume = docId.substringBefore(':', "")
                    val relative = docId.substringAfter(':', "")
                    if (relative.isBlank()) return@runCatching null
                    val root = if (volume.equals("primary", ignoreCase = true)) {
                        android.os.Environment.getExternalStorageDirectory().absolutePath
                    } else "/storage/$volume"
                    "$root/$relative"
                }
                else -> {
                    // Never treat a document ID or URI segment as a filesystem path. For
                    // MediaStore-backed destinations, use DATA only when the provider exposes it.
                    context.contentResolver.query(
                        uri,
                        arrayOf(MediaStore.MediaColumns.DATA),
                        null,
                        null,
                        null
                    )?.use { cursor ->
                        val index = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                        if (index >= 0 && cursor.moveToFirst()) {
                            cursor.getString(index)?.takeIf { it.isNotBlank() && File(it).isFile }
                        } else null
                    }
                }
            }
        }.getOrNull()
    }

    /**
     * Updates the indexed row after a file was replaced in place (for example through a
     * DocumentProvider "replace" request). Only the edited fields are written to the database;
     * OCR and search data are cleared so the next index pass rebuilds them.
     */
    suspend fun onFileReplaced(
        context: Context,
        path: String,
        edited: EditableMetadata,
        originalSize: Long? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val file = File(path)
        try {
            val db = DatabaseProvider.getDatabase(appContext)
            val row = db.mediaDao().getMediaByPath(path) ?: return@withContext false
            val lat = edited.latitude.toDoubleOrNull()
            val lon = edited.longitude.toDoubleOrNull()
            val hasLocation = lat != null && lon != null
            val editedDateSec = parseEditedDateSeconds(edited.captureDate)
            val newDateAdded = editedDateSec ?: row.dateAdded
            val newDateModified = file.lastModified().takeIf { it > 0L }?.div(1000L) ?: row.dateModified
            val newSize = if (originalSize != null && originalSize > 0L) originalSize else file.length().takeIf { it > 0L } ?: row.size

            db.mediaDao().updateIndexedMetadata(
                id = row.id,
                dateAdded = newDateAdded,
                dateModified = newDateModified,
                size = newSize,
                latitude = if (hasLocation) lat else row.latitude,
                longitude = if (hasLocation) lon else row.longitude
            )

            // Search/OCR/geocode data can be stale after a replacement. Clear it so the next
            // indexing or scan pass rebuilds it; a new OCR result never mixes old text with new edits.
            if (row.isIndexedOcr) {
                db.mediaDao().resetOcrIndexStatusByIds(listOf(row.id))
                DatabaseProvider.deleteFtsRows(db, listOf(row.id))
            }
            if (hasLocation) runCatching { db.placesDao().deleteGeocodedLocations(listOf(row.id)) }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Metadata index refresh after replace failed: ${e.message}")
            false
        }
    }

    /** Best-effort helper used by callers that already know the destination file path. */
    suspend fun onCopySavedAtPath(context: Context, path: String, edited: EditableMetadata): Boolean =
        onCopySaved(context, Uri.fromFile(File(path)), edited)
}
