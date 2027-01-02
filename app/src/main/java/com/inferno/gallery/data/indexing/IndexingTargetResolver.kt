package com.inferno.gallery.data.indexing

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import com.inferno.gallery.data.MediaSyncEngine
import com.inferno.gallery.data.NoMediaUtils
import com.inferno.gallery.data.SettingsRepository
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

data class ResolvedFile(
    val path: String,
    val displayName: String,
    val targetUri: String
)

data class ResolvedTargets(
    val files: List<ResolvedFile>,
    val folderRoots: List<String>,
    val failures: List<IndexingFailure>
)

/**
 * Turns Storage Access Framework file and folder selections into device media paths
 * that the existing [MediaSyncEngine] indexes. SAF permissions are persisted where
 * the provider allows it. No extra storage permission is requested.
 */
object IndexingTargetResolver {
    private const val TAG = "IndexingTargetResolver"
    private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    private const val MEDIA_DOCUMENTS_AUTHORITY = "com.android.providers.media.documents"

    /** Persists read access so a queued selection still works after the app restarts. */
    fun persistReadPermission(context: Context, uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }.onFailure { error ->
            Log.d(TAG, "No persistable permission for $uri: ${error.message}")
        }
    }

    /** Friendly display name for a picked URI, used for the review queue. */
    fun displayName(context: Context, uri: Uri, fallbackKind: IndexingTargetKind): String {
        if (fallbackKind == IndexingTargetKind.FOLDER) {
            val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
            val label = docId?.substringAfter(':', docId)?.trim()?.trim('/')?.substringAfterLast('/')
            if (!label.isNullOrBlank()) return label
            return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "Folder" } ?: "Folder"
        }
        val queried = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        if (!queried.isNullOrBlank()) return queried
        val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
        return docId?.substringAfter(':')?.substringAfterLast('/')?.ifBlank { uri.lastPathSegment ?: "File" }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "File" }
            ?: "File"
    }

    suspend fun resolve(context: Context, targets: List<IndexingTarget>): ResolvedTargets = withContext(Dispatchers.IO) {
        val showHidden = runCatching {
            SettingsRepository.getInstance(context).showHiddenAlbumsFlow.first()
        }.getOrDefault(false)
        val seenPaths = LinkedHashSet<String>()
        val files = mutableListOf<ResolvedFile>()
        val folderRoots = mutableListOf<String>()
        val failures = mutableListOf<IndexingFailure>()
        val noMediaCache = HashMap<String, Boolean>()

        for (target in targets) {
            try {
                val uri = Uri.parse(target.uri)
                if (target.isFolder) {
                    resolveFolder(context, uri, target, showHidden, folderRoots, files, seenPaths, failures)
                } else {
                    resolveFile(context, uri, target, files, seenPaths, failures)
                }
            } catch (e: SecurityException) {
                failures.add(
                    IndexingFailure(
                        target = target.displayName.ifBlank { target.uri },
                        path = null,
                        reason = "Permission denied. Select this location again.",
                        stage = "RESOLVE"
                    )
                )
            } catch (e: Exception) {
                failures.add(
                    IndexingFailure(
                        target = target.displayName.ifBlank { target.uri },
                        path = null,
                        reason = e.message ?: "Could not read this location",
                        stage = "RESOLVE"
                    )
                )
            }
        }
        ResolvedTargets(files = files, folderRoots = folderRoots, failures = failures)
    }

    private fun resolveFile(
        context: Context,
        uri: Uri,
        target: IndexingTarget,
        files: MutableList<ResolvedFile>,
        seenPaths: MutableSet<String>,
        failures: MutableList<IndexingFailure>
    ) {
        val resolver = context.contentResolver
        // Verify access first so a revoked SAF grant is reported clearly.
        try {
            resolver.openInputStream(uri)?.close()
        } catch (e: SecurityException) {
            throw e
        } catch (e: Exception) {
            // Some providers need a file descriptor instead of a stream; try that before failing.
            val opened = runCatching { resolver.openAssetFileDescriptor(uri, "r")?.close() }.getOrNull()
            if (opened == null && e is java.io.FileNotFoundException) {
                throw e
            }
        }
        val path = resolveFilePath(context, uri)
        if (path.isNullOrBlank()) {
            failures.add(
                IndexingFailure(
                    target = target.displayName.ifBlank { target.uri },
                    path = null,
                    reason = "This file is not in the device media library.",
                    stage = "RESOLVE"
                )
            )
            return
        }
        val file = File(path)
        if (!file.exists()) {
            failures.add(
                IndexingFailure(
                    target = target.displayName.ifBlank { target.uri },
                    path = path,
                    reason = "File not found. It may have been moved or deleted.",
                    stage = "RESOLVE"
                )
            )
            return
        }
        if (!MediaSyncEngine.isMediaFile(file.name)) {
            failures.add(
                IndexingFailure(
                    target = target.displayName.ifBlank { file.name },
                    path = path,
                    reason = "Unsupported media type.",
                    stage = "RESOLVE"
                )
            )
            return
        }
        if (seenPaths.add(path)) {
            files.add(ResolvedFile(path = path, displayName = file.name, targetUri = target.uri))
        }
    }

    private fun resolveFilePath(context: Context, uri: Uri): String? {
        when (uri.scheme?.lowercase()) {
            "file" -> return uri.path
            "content" -> {
                val authority = uri.authority.orEmpty()
                return when {
                    authority.startsWith("media") -> resolveMediaStoreId(context.contentResolver, ContentResolverId.parse(uri))
                    authority == MEDIA_DOCUMENTS_AUTHORITY -> {
                        val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull().orEmpty()
                        val type = docId.substringBefore(':', "").lowercase()
                        val id = docId.substringAfter(':', "").toLongOrNull()
                        if (id != null) resolveMediaStoreId(context.contentResolver, id, mediaType = type) else null
                    }
                    authority == EXTERNAL_STORAGE_AUTHORITY -> {
                        val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
                        documentIdToAbsolutePath(docId)
                    }
                    else -> resolveUriViaDisplayName(context, uri)
                }
            }
            else -> return null
        }
    }

    private fun resolveUriViaDisplayName(context: Context, uri: Uri): String? {
        val resolver = context.contentResolver
        var name: String? = null
        var size = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    name = cursor.getString(0)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                }
            }
        }
        if (name.isNullOrBlank()) return null
        var found: String? = null
        val selection = if (size > 0) {
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.SIZE} = ?"
        } else {
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
        }
        val args = if (size > 0) arrayOf(name!!, size.toString()) else arrayOf(name!!)
        runCatching {
            resolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.MediaColumns.DATA),
                selection,
                args,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) found = cursor.getString(0)
            }
        }
        return found?.takeIf { it.isNotBlank() }
    }

    private fun resolveMediaStoreId(
        resolver: ContentResolver,
        id: Long?,
        mediaType: String = ""
    ): String? {
        if (id == null || id <= 0) return null
        val typeColumn = MediaStore.Files.FileColumns.MEDIA_TYPE
        val selection = when (mediaType) {
            "image" -> "_ID = ? AND $typeColumn = ${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}"
            "video" -> "_ID = ? AND $typeColumn = ${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO}"
            "audio" -> "_ID = ? AND $typeColumn = ${MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO}"
            else -> "_ID = ?"
        }
        var path: String? = null
        runCatching {
            resolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.MediaColumns.DATA),
                selection,
                arrayOf(id.toString()),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) path = cursor.getString(0)
            }
        }
        return path?.takeIf { it.isNotBlank() }
    }

    private object ContentResolverId {
        private val idPattern = Regex("/(\\d+)$")
        fun parse(uri: Uri): Long? =
            runCatching { android.content.ContentUris.parseId(uri) }.getOrNull()
                ?: idPattern.find(uri.toString())?.groupValues?.getOrNull(1)?.toLongOrNull()
    }

    private fun documentIdToAbsolutePath(docId: String?): String? {
        if (docId.isNullOrBlank()) return null
        val separator = docId.indexOf(':')
        if (separator <= 0) return null
        val volume = docId.substring(0, separator)
        val relative = docId.substring(separator + 1).trimStart('/')
        if (relative.isEmpty()) return null
        val root = if (volume.equals("primary", ignoreCase = true)) {
            Environment.getExternalStorageDirectory().absolutePath
        } else {
            "/storage/$volume"
        }
        return "$root/$relative"
    }

    private fun resolveFolder(
        context: Context,
        treeUri: Uri,
        target: IndexingTarget,
        showHidden: Boolean,
        folderRoots: MutableList<String>,
        files: MutableList<ResolvedFile>,
        seenPaths: MutableSet<String>,
        failures: MutableList<IndexingFailure>
    ) {
        val resolver = context.contentResolver
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
        val rootPath = documentIdToAbsolutePath(treeDocId)
        val root = rootPath?.let { File(it) }
        val rootReadable = root != null && root.exists() && root.isDirectory && root.canRead()

        // A DocumentsContract query checks that the persisted tree permission is still valid.
        var treeQueryOk = false
        if (treeDocId != null) {
            try {
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
                resolver.query(
                    childrenUri,
                    arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                    null,
                    null,
                    null
                )?.use { treeQueryOk = true }
            } catch (e: SecurityException) {
                failures.add(
                    IndexingFailure(
                        target = target.displayName.ifBlank { "Folder" },
                        path = rootPath,
                        reason = "Permission denied. Select this folder again.",
                        stage = "RESOLVE"
                    )
                )
                return
            }
        }

        if (rootReadable && root != null) {
            folderRoots.add(root.absolutePath)
            val noMediaCache = HashMap<String, Boolean>()
            val fullyReadable = walkDirectory(
                dir = root,
                root = root,
                showHidden = showHidden,
                noMediaCache = noMediaCache,
                targetUri = target.uri,
                files = files,
                seenPaths = seenPaths,
                visitedDirectories = linkedSetOf()
            )
            if (!fullyReadable) {
                failures.add(
                    IndexingFailure(
                        target = target.displayName.ifBlank { "Folder" },
                        path = root.absolutePath,
                        reason = "Some selected folder contents could not be read.",
                        stage = "RESOLVE"
                    )
                )
            }
            return
        }

        if (treeDocId != null && treeQueryOk) {
            // No broad storage access: walk the tree through the SAF grant.
            val documentPaths = mutableListOf<Pair<String, String>>() // path, display name
            collectTreeDocuments(context, treeUri, treeDocId, showHidden, documentPaths, failures, target)
            if (documentPaths.isNotEmpty()) {
                val root = rootPath ?: documentPaths.first().first.substringBeforeLast('/', "")
                if (root.isNotBlank()) folderRoots.add(root)
                for ((path, name) in documentPaths) {
                    if (!MediaSyncEngine.isMediaFile(name)) continue
                    if (File(path).exists() && seenPaths.add(path)) {
                        files.add(ResolvedFile(path = path, displayName = name, targetUri = target.uri))
                    }
                }
            }
            return
        }

        failures.add(
            IndexingFailure(
                target = target.displayName.ifBlank { "Folder" },
                path = rootPath,
                reason = "This folder is not available or permission was revoked.",
                stage = "RESOLVE"
            )
        )
    }

    private fun walkDirectory(
        dir: File,
        root: File,
        showHidden: Boolean,
        noMediaCache: HashMap<String, Boolean>,
        targetUri: String,
        files: MutableList<ResolvedFile>,
        seenPaths: MutableSet<String>,
        visitedDirectories: MutableSet<String>
    ): Boolean {
        val rootCanonical = runCatching { root.canonicalPath }.getOrNull() ?: root.absolutePath
        val rootPrefix = if (rootCanonical.endsWith(File.separator)) rootCanonical else rootCanonical + File.separator
        val canonicalDir = runCatching { dir.canonicalPath }.getOrNull() ?: return false
        if (canonicalDir != rootCanonical && !canonicalDir.startsWith(rootPrefix)) return true
        // Avoid following symlink cycles or scanning the same directory more than once.
        if (!visitedDirectories.add(canonicalDir)) return true

        val children = runCatching { dir.listFiles() }.getOrNull() ?: return false
        var fullyReadable = true
        for (child in children) {
            if (!showHidden && child.name.startsWith(".")) continue
            if (child.isDirectory) {
                if (!showHidden && NoMediaUtils.isDirectoryHiddenByNoMedia(child, noMediaCache)) continue
                if (!walkDirectory(
                        child, root, showHidden, noMediaCache, targetUri, files, seenPaths, visitedDirectories
                    )
                ) {
                    fullyReadable = false
                }
            } else if (child.isFile && MediaSyncEngine.isMediaFile(child.name)) {
                if (!showHidden && NoMediaUtils.isPathHiddenByNoMedia(child.absolutePath, noMediaCache)) continue
                val path = child.absolutePath
                if (seenPaths.add(path)) {
                    files.add(ResolvedFile(path = path, displayName = child.name, targetUri = targetUri))
                }
            }
        }
        return fullyReadable
    }

    private fun collectTreeDocuments(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        showHidden: Boolean,
        out: MutableList<Pair<String, String>>,
        failures: MutableList<IndexingFailure>,
        target: IndexingTarget
    ) {
        val resolver = context.contentResolver
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        try {
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (cursor.moveToNext()) {
                    val docId = if (idIndex >= 0) cursor.getString(idIndex) else continue
                    val name = if (nameIndex >= 0) cursor.getString(nameIndex) ?: "" else ""
                    val mime = if (mimeIndex >= 0) cursor.getString(mimeIndex) ?: "" else ""
                    if (!showHidden && name.startsWith(".")) continue
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        collectTreeDocuments(context, treeUri, docId, showHidden, out, failures, target)
                    } else {
                        if (!showHidden && name == ".nomedia") continue
                        val path = documentIdToAbsolutePath(docId) ?: continue
                        out.add(path to name.ifBlank { path.substringAfterLast('/') })
                    }
                }
            }
        } catch (e: SecurityException) {
            failures.add(
                IndexingFailure(
                    target = target.displayName.ifBlank { "Folder" },
                    path = null,
                    reason = "Permission denied while reading the folder.",
                    stage = "RESOLVE"
                )
            )
        } catch (e: Exception) {
            Log.w(TAG, "SAF tree walk failed for ${target.uri}: ${e.message}")
        }
    }
}
