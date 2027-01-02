package com.inferno.gallery.data

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.room.withTransaction
import com.inferno.gallery.data.ai.FaceRecognitionEngine
import com.inferno.gallery.data.ai.SmartSearchEngine
import com.inferno.gallery.data.db.CoreMediaEntity
import com.inferno.gallery.data.db.DatabaseProvider
import com.inferno.gallery.data.db.GalleryDatabase
import com.inferno.gallery.data.db.PhotoSphereEntity
import com.inferno.gallery.workers.FaceIndexWorker
import com.inferno.gallery.workers.OcrIndexWorker
import com.inferno.gallery.workers.ReverseGeocodeWorker
import com.inferno.gallery.workers.SmartSearchIndexWorker
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.inferno.gallery.data.indexing.TargetedIndexSummary
import com.inferno.gallery.data.indexing.TargetedPathOutcome
import com.inferno.gallery.data.indexing.TargetedPathStatus
import kotlin.coroutines.resume

data class SyncResult(
    val inserted: Int,
    val deleted: Int
)

/**
 * Unified synchronization engine reconciling device filesystem changes,
 * Android MediaStore, and Room SSOT database.
 *
 * Handles external modifications (e.g. batch rename/bulk scripts),
 * prunes dead entries without lingering blank thumbnails, and indexes
 * new/modified files via MediaScannerConnection.
 */
class MediaSyncEngine private constructor(private val appContext: Context) {

    private val database: GalleryDatabase = DatabaseProvider.getDatabase(appContext)
    private val mediaRepository: LocalMediaRepository = LocalMediaRepository(appContext.contentResolver, appContext.packageName)
    private val settingsRepo: SettingsRepository = SettingsRepository.getInstance(appContext)
    // Two lanes: the fast sync never waits behind a full reconcile (which can take
    // 30 s or more on a large library); a catch-up pass after each full sync covers overlap.
    private val fullMutex = Mutex()
    private val deltaMutex = Mutex()
    @Volatile private var lastFullGenBefore = 0L

    companion object {
        private const val TAG = "MediaSyncEngine"
        /** Set by the fast first-run import, which skips reading EXIF dates; cleared by the next full sync. */
        const val KEY_EXIF_PENDING = "exif_dates_pending"

        @Volatile
        private var INSTANCE: MediaSyncEngine? = null

        fun getInstance(context: Context): MediaSyncEngine {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: MediaSyncEngine(context.applicationContext).also { INSTANCE = it }
            }
        }

        private val SUPPORTED_MEDIA_EXTENSIONS = setOf(
            "jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp", "avif",
            "dng", "cr2", "nef", "arw", "orf", "rw2", "pef", "srw", "raf",
            "mp4", "mkv", "mov", "webm", "3gp", "ts", "avi", "flv", "m4v"
        )

        fun isMediaFile(name: String): Boolean {
            val dot = name.lastIndexOf('.')
            if (dot < 0 || dot >= name.length - 1) return false
            val ext = name.substring(dot + 1).lowercase()
            return SUPPORTED_MEDIA_EXTENSIONS.contains(ext)
        }
    }

    /**
     * Full reconcile (filesystem checks over every item). It runs in its own lane, and
     * afterwards a catch-up fast sync re-reads everything that changed since the full sync
     * started, so a photo changed while it was busy is never missed or left stale.
     */
    suspend fun sync(forceFullSync: Boolean = false): SyncResult {
        val result = fullSync(forceFullSync)
        try {
            syncDelta(fallbackToFull = false, sinceOverride = lastFullGenBefore.takeIf { it > 0 })
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Follow-up fast sync failed: ${e.message}")
        }
        return result
    }

    private val deltaSyncer = DeltaSyncer(
        source = object : DeltaSource {
            override fun currentGeneration(): Long =
                try { MediaStore.getGeneration(appContext, MediaStore.VOLUME_EXTERNAL) } catch (_: Exception) { 0L }

            override suspend fun changedSince(generation: Long): List<DeltaRow> {
                val showHidden = settingsRepo.showHiddenAlbumsFlow.first()
                // Only changed rows come back here, so there are no unchanged dates to reuse.
                return mediaRepository.getImagesListForSync(null, generation, showHiddenAlbums = showHidden).map {
                    DeltaRow(it.id, it.uri.toString(), it.path, it.bucketName, it.dateAdded,
                        it.dateModified, it.size, it.name, it.isVideo, it.durationMs)
                }
            }

            override suspend fun allIds(): Set<Long> = mediaRepository.getAllMediaIds()
            override suspend fun trashedIds(): Set<Long> =
                mediaRepository.getTrashedMediaIds(showHiddenAlbums = settingsRepo.showHiddenAlbumsFlow.first())
        },
        store = object : DeltaStore {
            override suspend fun roomIds(): Set<Long> = database.mediaDao().getAllMediaIds().toHashSet()
            override suspend fun existing(ids: Collection<Long>): Map<Long, CoreMediaEntity> =
                ids.chunked(500).flatMap { database.mediaDao().getMediaByIdsList(it) }.associateBy { it.id }
            override suspend fun vaultUris(): Set<String> = database.vaultDao().getAllOriginalUris().toHashSet()
            override suspend fun vaultPaths(): Set<String> = database.vaultDao().getAllOriginalPaths().toHashSet()
            override suspend fun apply(upserts: List<CoreMediaEntity>, deletes: List<Long>, edited: List<Long>) {
                val mutableUpserts = upserts.toMutableList()
                if (deletes.isNotEmpty() && mutableUpserts.isNotEmpty()) {
                    migrateMovedMediaMetadata(deletes, mutableUpserts)
                }
                val trashedUpsertIds = mutableUpserts.filter { it.bucketName == "Trash" }.map { it.id }
                val activeUpsertIds = mutableUpserts.filter { it.bucketName != "Trash" }.map { it.id }
                if (trashedUpsertIds.isNotEmpty()) {
                    TrashRetentionTracker.recordTrashedIfAbsent(appContext, trashedUpsertIds)
                }
                val clearedIds = activeUpsertIds + deletes
                if (clearedIds.isNotEmpty()) {
                    TrashRetentionTracker.removeTrashed(appContext, clearedIds)
                }
                if (deletes.isNotEmpty()) database.mediaDao().deleteByIdsChunked(deletes)
                dropStaleScanResults(edited)
                if (mutableUpserts.isNotEmpty()) database.mediaDao().insertAllChunked(mutableUpserts)
            }
        },
        files = object : DeltaFiles {
            private val noMediaCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
            override fun exists(path: String): Boolean = File(path).exists()
            override fun hiddenByNoMedia(path: String): Boolean {
                noMediaCache.clear() // a .nomedia file may have been added since the last run
                return NoMediaUtils.isPathHiddenByNoMedia(path, noMediaCache)
            }
            override fun dirHiddenByNoMedia(path: String): Boolean {
                noMediaCache.clear()
                return NoMediaUtils.isDirectoryHiddenByNoMedia(File(path).parentFile, noMediaCache)
            }
        },
        generations = object : GenerationStore {
            private val prefs get() = appContext.getSharedPreferences("photon_sync", Context.MODE_PRIVATE)
            override fun load(): Long =
                if (!prefs.getBoolean("date_fallback_migrated_v2", false)) 0L else prefs.getLong("last_generation", 0L)
            override fun save(generation: Long) { prefs.edit().putLong("last_generation", generation).apply() }
        },
        showHiddenAlbums = { settingsRepo.showHiddenAlbumsFlow.first() }
    )

    /**
     * Fast incremental sync for MediaStore change events, app resume and app start.
     * Reads only rows changed since the saved generation plus one id-only list for deletions;
     * no per-file checks over the whole library. Falls back to [sync] when no generation is
     * saved yet (first run).
     */
    suspend fun syncDelta(fallbackToFull: Boolean = true, sinceOverride: Long? = null): SyncResult {
        val plan = deltaMutex.withLock {
            withContext(Dispatchers.IO) {
                if (sinceOverride == null && needsFirstImport()) firstImport() else deltaSyncer.run(sinceOverride)
            }
        }
        if (plan == null) {
            return if (fallbackToFull) sync(forceFullSync = false) else SyncResult(0, 0)
        }
        val toScan = plan.newCount + plan.edited.size
        if (toScan > 0) scheduleIndexing(toScan)
        return SyncResult(inserted = plan.upserts.size, deleted = plan.deletes.size)
    }

    /**
     * Clears the text and face results of files that were edited, so both scanners pick them up again.
     * Visual search already compares date and size itself.
     */
    private suspend fun dropStaleScanResults(mediaIds: List<Long>) {
        if (mediaIds.isEmpty()) return
        // Detected faces stay: the rescan matches them up, which keeps names the user assigned.
        database.faceDao().deleteFaceStatusesByMediaIdsChunked(mediaIds)
        database.mediaDao().deleteDocumentClassificationsByMediaIdsChunked(mediaIds)
        DatabaseProvider.deleteFtsRows(database, mediaIds)
    }

    private fun syncPrefs() = appContext.getSharedPreferences("photon_sync", Context.MODE_PRIVATE)

    private suspend fun needsFirstImport(): Boolean =
        !syncPrefs().getBoolean("date_fallback_migrated_v2", false) && database.mediaDao().getAllMediaCount() == 0

    /**
     * First-run import that fills the grid in seconds, like the system gallery: it uses
     * MediaStore's own dates and skips opening every file for EXIF. A background full sync
     * (own lane) then reads the EXIF dates. Saves the generation, so fast syncs work at once.
     */
    private suspend fun firstImport(): DeltaPlan {
        val genBefore = try { MediaStore.getGeneration(appContext, MediaStore.VOLUME_EXTERNAL) } catch (_: Exception) { 0L }
        val vaultUris = database.vaultDao().getAllOriginalUris().toHashSet()
        val vaultPaths = database.vaultDao().getAllOriginalPaths().toHashSet()
        val showHiddenAlbums = settingsRepo.showHiddenAlbumsFlow.first()
        val entities = mediaRepository.getImagesListForSync(readExif = false, showHiddenAlbums = showHiddenAlbums)
            .filter { !vaultUris.contains(it.uri.toString()) && !vaultPaths.contains(it.path) }
            .map {
                CoreMediaEntity(
                    id = it.id, uriString = it.uri.toString(), filePath = it.path, bucketName = it.bucketName,
                    dateAdded = it.dateAdded, dateModified = it.dateModified, size = it.size, name = it.name,
                    mimeType = null, isVideo = it.isVideo, durationMs = it.durationMs
                )
            }
        // Nothing came back (e.g. photo access not granted yet, or an empty library): record
        // nothing, so the import runs again next time instead of skipping existing photos.
        if (entities.isEmpty()) return DeltaPlan(emptyList(), emptyList(), 0)
        database.mediaDao().insertAllChunked(entities)
        syncPrefs().edit()
            .putLong("last_generation", genBefore)
            .putBoolean("date_fallback_migrated_v2", true)
            .putBoolean(KEY_EXIF_PENDING, true)
            .apply()
        WorkManager.getInstance(appContext).enqueueUniqueWork(
            "MediaSyncFullAfterImport",
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<com.inferno.gallery.workers.MediaSyncWorker>()
                .setInputData(androidx.work.workDataOf(com.inferno.gallery.workers.MediaSyncWorker.KEY_FULL to true))
                .build()
        )
        return DeltaPlan(entities, emptyList(), entities.size)
    }

    private suspend fun fullSync(forceFullSync: Boolean): SyncResult = fullMutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                Log.d(TAG, "Starting sync (forceFullSync=$forceFullSync)...")
                val prefs = appContext.getSharedPreferences("photon_sync", Context.MODE_PRIVATE)
                val isDateFallbackMigrated = prefs.getBoolean("date_fallback_migrated_v2", false)
                val lastGeneration = if (!isDateFallbackMigrated || forceFullSync) 0L else prefs.getLong("last_generation", 0L)

                database.mediaDao().normalizeExternalPrimaryUris()

                val dbList = database.mediaDao().getAllMedia()
                val dbMap = dbList.associateBy { it.id }
                val dbPathToItem = dbList.filter { it.filePath.isNotBlank() }.associateBy { it.filePath }

                // ── 1. Detect dead items on filesystem (non-Trash) & .nomedia hidden items ──
                val deadIds = mutableListOf<Long>()
                val deadPaths = mutableListOf<String>()
                val foldersToCheck = mutableSetOf<File>()
                val newOrModifiedPaths = mutableListOf<String>()
                val showHiddenAlbums = settingsRepo.showHiddenAlbumsFlow.first()
                val noMediaCache = HashMap<String, Boolean>()

                for (dbItem in dbList) {
                    if (com.inferno.gallery.data.cloud.CloudUriContract.isSyntheticMediaId(dbItem.id) ||
                        com.inferno.gallery.data.cloud.CloudUriContract.isCloudUri(dbItem.uriString)
                    ) {
                        // Cloud remote-only / offloaded items are managed by CloudSyncManager, never pruned by local MediaStore sync
                        continue
                    }
                    if (dbItem.bucketName == "Trash") {
                        // Trash items are reconciled authoritatively via MediaStore trashedMediaIds below
                        // because Android renames trashed files on disk to .trashed-<ts>-<name>.
                        continue
                    }
                    if (dbItem.filePath.isNotBlank()) {
                        val file = File(dbItem.filePath)
                        val fileExists = file.exists()
                        val isHiddenByNoMedia = !showHiddenAlbums && NoMediaUtils.isPathHiddenByNoMedia(dbItem.filePath, noMediaCache)
                        if (!fileExists || isHiddenByNoMedia) {
                            deadIds.add(dbItem.id)
                            deadPaths.add(dbItem.filePath)
                            file.parentFile?.let { if (it.exists() && it.isDirectory) foldersToCheck.add(it) }
                        }
                    }
                }

                // ── 2. Check for renamed/modified files in affected folders only ──
                if (foldersToCheck.isNotEmpty()) {
                    for (folder in foldersToCheck) {
                        if (!folder.exists() || !folder.isDirectory) continue
                        val files = folder.listFiles() ?: continue
                        for (file in files) {
                            if (!file.isFile || file.name.startsWith(".")) continue
                            if (!isMediaFile(file.name)) continue
                            val path = file.absolutePath
                            val known = dbPathToItem[path]
                            if (known == null) {
                                newOrModifiedPaths.add(path)
                            } else {
                                val diskModifiedSec = file.lastModified() / 1000L
                                if (diskModifiedSec > known.dateModified + 2L) {
                                    newOrModifiedPaths.add(path)
                                }
                            }
                        }
                    }
                }

                // ── 4. Rescan dead and new paths through Android MediaScanner ──
                val allPathsToScan = (deadPaths + newOrModifiedPaths).distinct()
                if (allPathsToScan.isNotEmpty()) {
                    Log.d(TAG, "Notifying MediaScanner of ${allPathsToScan.size} paths (${deadPaths.size} dead, ${newOrModifiedPaths.size} new/modified)")
                    scanFilesAsync(allPathsToScan)
                }

                // ── 5. Query MediaStore ──
                val effectiveGen = if (forceFullSync || prefs.getBoolean(KEY_EXIF_PENDING, false) || deadPaths.isNotEmpty() || newOrModifiedPaths.isNotEmpty()) null else (if (lastGeneration > 0) lastGeneration else null)
                // Read the generation BEFORE the queries (see where it is saved at the end).
                val genBeforeQuery = try { MediaStore.getGeneration(appContext, MediaStore.VOLUME_EXTERNAL) } catch (_: Exception) { 0L }
                // Reuse the stored date of unchanged files instead of re-reading their EXIF;
                // while the first-run import's dates are still pending, read EXIF again.
                val exifPending = prefs.getBoolean(KEY_EXIF_PENDING, false)
                val knownDate: ((Long, String, Long, Long) -> Long?)? = if (exifPending) null else { id, path, modified, size ->
                    dbMap[id]?.takeIf { it.filePath == path && it.dateModified == modified && it.size == size }?.dateAdded
                }
                var deltaList = mediaRepository.getImagesListForSync(null, effectiveGen, knownDate, showHiddenAlbums = showHiddenAlbums)

                val allMediaStoreIds = mediaRepository.getAllMediaIds()
                val trashedMediaIds = mediaRepository.getTrashedMediaIds(showHiddenAlbums = showHiddenAlbums)
                val deltaIds = deltaList.map { it.id }.toSet()

                // Only a generation-limited query can miss rows; re-running a full query
                // right after a full query (effectiveGen == null) just doubled the time.
                if (effectiveGen != null && allMediaStoreIds.any { !dbMap.containsKey(it) && !deltaIds.contains(it) && !deadIds.contains(it) }) {
                    Log.w(TAG, "Detected database drift. Falling back to full MediaStore query.")
                    deltaList = mediaRepository.getImagesListForSync(null, null, knownDate, showHiddenAlbums = showHiddenAlbums)
                }

                val toInsert = mutableListOf<CoreMediaEntity>()
                val toDelete = mutableListOf<Long>()
                val edited = mutableListOf<Long>()
                toDelete.addAll(deadIds)

                val vaultUris = database.vaultDao().getAllOriginalUris().toSet()
                val vaultPaths = database.vaultDao().getAllOriginalPaths().toSet()

                for (media in deltaList) {
                    if (vaultUris.contains(media.uri.toString()) || vaultPaths.contains(media.path)) {
                        continue
                    }
                    val isTrash = media.bucketName == "Trash"
                    if (media.path.isNotBlank()) {
                        if (!isTrash && !File(media.path).exists()) {
                            continue
                        }
                        if (!showHiddenAlbums) {
                            val hidden = if (isTrash) {
                                NoMediaUtils.isDirectoryHiddenByNoMedia(File(media.path).parentFile, noMediaCache)
                            } else {
                                NoMediaUtils.isPathHiddenByNoMedia(media.path, noMediaCache)
                            }
                            if (hidden) continue
                        }
                    }
                    val dbItem = dbMap[media.id]
                    if (dbItem != null &&
                        dbItem.uriString == media.uri.toString() &&
                        dbItem.dateModified == media.dateModified &&
                        dbItem.dateAdded == media.dateAdded &&
                        dbItem.size == media.size &&
                        dbItem.filePath == media.path &&
                        dbItem.bucketName == media.bucketName &&
                        dbItem.name == media.name
                    ) {
                        continue
                    }

                    val isEdited = dbItem != null && !dbItem.isSameVersion(media.dateModified, media.size)
                    if (isEdited) edited.add(media.id)

                    toInsert.add(
                        CoreMediaEntity(
                            id = media.id,
                            uriString = media.uri.toString(),
                            filePath = media.path,
                            bucketName = media.bucketName,
                            dateAdded = media.dateAdded,
                            dateModified = media.dateModified,
                            size = media.size,
                            name = media.name,
                            mimeType = dbItem?.mimeType,
                            isVideo = media.isVideo,
                            durationMs = media.durationMs,
                            isIndexedOcr = dbItem?.isIndexedOcr == true && !isEdited,
                            pHash = dbItem?.pHash,
                            latitude = dbItem?.latitude,
                            longitude = dbItem?.longitude,
                            fileHash = dbItem?.fileHash
                        )
                    )
                }

                // Reconcile trash status and keep Trash URIs/paths fresh (including OEM MEDIA_TYPE=0 rows)
                val dbTrashIds = dbList.filter { it.bucketName == "Trash" }.map { it.id }.toSet()
                val newlyTrashedIds = trashedMediaIds.filter { dbMap.containsKey(it) && !dbTrashIds.contains(it) }
                val newlyTrashedIdSet = newlyTrashedIds.toHashSet()
                if (newlyTrashedIds.isNotEmpty()) {
                    database.mediaDao().updateBucketByIdsChunked(newlyTrashedIds, "Trash")
                    TrashRetentionTracker.recordTrashedIfAbsent(appContext, newlyTrashedIds)
                }
                val toInsertIdSet = toInsert.mapTo(HashSet()) { it.id }
                val newlyInsertedTrashIds = mutableListOf<Long>()
                if (trashedMediaIds.isNotEmpty()) {
                    val trashedItems = mediaRepository.getImagesListForSync("Trash", null, showHiddenAlbums = showHiddenAlbums)
                    for (media in trashedItems) {
                        if (vaultUris.contains(media.uri.toString()) || vaultPaths.contains(media.path)) {
                            continue
                        }
                        if (!showHiddenAlbums && media.path.isNotBlank() &&
                            NoMediaUtils.isDirectoryHiddenByNoMedia(File(media.path).parentFile, noMediaCache)
                        ) {
                            continue
                        }
                        if (toInsertIdSet.contains(media.id)) continue
                        val dbItem = dbMap[media.id]
                        if (dbItem == null ||
                            dbItem.bucketName != "Trash" ||
                            dbItem.uriString != media.uri.toString() ||
                            (media.path.isNotBlank() && dbItem.filePath != media.path)
                        ) {
                            if (dbItem == null || dbItem.bucketName != "Trash") {
                                newlyInsertedTrashIds.add(media.id)
                            }
                            toInsert.add(
                                CoreMediaEntity(
                                    id = media.id,
                                    uriString = media.uri.toString(),
                                    filePath = media.path.ifBlank { dbItem?.filePath ?: "" },
                                    bucketName = "Trash",
                                    dateAdded = dbItem?.dateAdded ?: media.dateAdded,
                                    dateModified = media.dateModified,
                                    size = if (media.size > 0L) media.size else (dbItem?.size ?: 0L),
                                    name = media.name,
                                    mimeType = dbItem?.mimeType,
                                    isVideo = media.isVideo,
                                    durationMs = media.durationMs ?: dbItem?.durationMs,
                                    isIndexedOcr = dbItem?.isIndexedOcr ?: false,
                                    pHash = dbItem?.pHash,
                                    latitude = dbItem?.latitude,
                                    longitude = dbItem?.longitude,
                                    fileHash = dbItem?.fileHash,
                                    trashedAt = dbItem?.trashedAt?.takeIf { it > 0L }
                                        ?: TrashRetentionTracker.getRecordedTrashedAtSec(appContext, media.id)
                                        ?: (System.currentTimeMillis() / 1000L)
                                )
                            )
                            toInsertIdSet.add(media.id)
                        }
                    }
                    if (newlyInsertedTrashIds.isNotEmpty()) {
                        TrashRetentionTracker.recordTrashedIfAbsent(appContext, newlyInsertedTrashIds)
                    }
                }

                val newPhotosCount = toInsert.count { !dbMap.containsKey(it.id) }

                // Find deletions & restored items: compare DB against MediaStore, disk existence, and .nomedia
                val restoredByBucket = mutableMapOf<String, MutableList<Long>>()
                for (dbItem in dbList) {
                    if (com.inferno.gallery.data.cloud.CloudUriContract.isSyntheticMediaId(dbItem.id) ||
                        com.inferno.gallery.data.cloud.CloudUriContract.isCloudUri(dbItem.uriString)
                    ) {
                        continue
                    }
                    if (dbItem.bucketName == "Trash") {
                        val trashDirHidden = !showHiddenAlbums && dbItem.filePath.isNotBlank() &&
                            NoMediaUtils.isDirectoryHiddenByNoMedia(File(dbItem.filePath).parentFile, noMediaCache)
                        if (deadIds.contains(dbItem.id) || trashDirHidden) {
                            // File no longer exists on disk or resides in a hidden/.nomedia dir
                            toDelete.add(dbItem.id)
                        } else if (trashedMediaIds.contains(dbItem.id)) {
                            // Still confirmed in MediaStore trash and readable -> retain in Room SSOT
                            continue
                        } else if (allMediaStoreIds.contains(dbItem.id)) {
                            // Restored in MediaStore (active non-trashed)! Restore to original parent bucket
                            val parentName = if (dbItem.filePath.isNotBlank()) File(dbItem.filePath).parentFile?.name else null
                            val originalBucket = if (parentName != null && !parentName.startsWith(".")) parentName else "Camera"
                            restoredByBucket.getOrPut(originalBucket) { mutableListOf() }.add(dbItem.id)
                        } else {
                            // Not in valid trash and not in active media -> permanently deleted/expired/ghost
                            toDelete.add(dbItem.id)
                        }
                        continue
                    }

                    if (newlyTrashedIdSet.contains(dbItem.id)) {
                        // Just moved to Trash above in this sync pass
                        continue
                    }

                    val isMissingFromMediaStore = !allMediaStoreIds.contains(dbItem.id) && !trashedMediaIds.contains(dbItem.id)
                    val isHiddenVault = vaultUris.contains(dbItem.uriString) || vaultPaths.contains(dbItem.filePath)
                    val file = if (dbItem.filePath.isNotBlank()) File(dbItem.filePath) else null
                    val fileExists = file != null && file.exists()
                    val isHiddenByNoMedia = !showHiddenAlbums && dbItem.filePath.isNotBlank() &&
                            NoMediaUtils.isPathHiddenByNoMedia(dbItem.filePath, noMediaCache)
                    val shouldDelete = isMissingFromMediaStore || !fileExists || isHiddenByNoMedia || isHiddenVault

                    if (shouldDelete) {
                        toDelete.add(dbItem.id)
                        if (!fileExists && dbItem.filePath.isNotBlank()) {
                            deadPaths.add(dbItem.filePath)
                        }
                    }
                }

                val additionalDead = deadPaths.filter { !allPathsToScan.contains(it) }.distinct()
                if (additionalDead.isNotEmpty()) {
                    scanFilesAsync(additionalDead)
                }

                if (restoredByBucket.isNotEmpty()) {
                    database.mediaDao().updateBucketByIdsMap(restoredByBucket)
                    TrashRetentionTracker.removeTrashed(appContext, restoredByBucket.values.flatten())
                }

                val uniqueToDelete = toDelete.distinct()
                if (toInsert.isNotEmpty()) {
                    Log.d(TAG, "Inserting/Updating ${toInsert.size} items in Room SSOT.")
                    dropStaleScanResults(edited)
                }
                // New MediaStore IDs are FK parents of faces and scan status. Insert/upsert
                // replacement rows before migrating child records, then remove old parents.
                // Keep the ID migration, deletion and final metadata upsert atomic so a failed
                // migration cannot leave a half-reconciled gallery.
                database.withTransaction {
                    if (uniqueToDelete.isNotEmpty() && toInsert.isNotEmpty()) {
                        database.mediaDao().insertAllChunked(toInsert)
                        migrateMovedMediaMetadata(uniqueToDelete, toInsert)
                    }
                    if (uniqueToDelete.isNotEmpty()) {
                        Log.d(TAG, "Deleting ${uniqueToDelete.size} items from Room SSOT.")
                        database.mediaDao().deleteByIdsChunked(uniqueToDelete)
                    }
                    if (toInsert.isNotEmpty()) {
                        database.mediaDao().insertAllChunked(toInsert)
                    }
                }
                if (uniqueToDelete.isNotEmpty()) {
                    TrashRetentionTracker.removeTrashed(appContext, uniqueToDelete)
                }

                scheduleIndexing(newPhotosCount + edited.size)

                // Save the generation read BEFORE the MediaStore queries. Saving the value read
                // here at the end skipped every photo saved while this sync was running.
                val currentGen = genBeforeQuery
                lastFullGenBefore = genBeforeQuery

                // Never move the saved generation backwards past what a fast sync already applied.
                if (currentGen > 0 && (!isDateFallbackMigrated || currentGen > prefs.getLong("last_generation", 0L))) {
                    prefs.edit().putLong("last_generation", currentGen).apply()
                }
                if (exifPending) prefs.edit().putBoolean(KEY_EXIF_PENDING, false).apply()
                if (!isDateFallbackMigrated) {
                    prefs.edit().putBoolean("date_fallback_migrated_v2", true).apply()
                }

                Log.d(TAG, "Sync complete: +${toInsert.size}, -${uniqueToDelete.size}. Gen=$currentGen.")
                SyncResult(inserted = toInsert.size, deleted = uniqueToDelete.size)
            } catch (e: Exception) {
                Log.e(TAG, "Sync failed: ${e.message}", e)
                throw e
            }
        }
    }

    /**
     * Preserves People face links and reusable metadata when Android assigns a new MediaStore
     * ID to a moved/renamed file. Completed face status is kept only for unchanged content;
     * OCR is re-indexed because its cache tables are keyed by the old media ID.
     */
    private suspend fun migrateMovedMediaMetadata(
        oldIds: List<Long>,
        upserts: MutableList<CoreMediaEntity>
    ) {
        val oldEntities = database.mediaDao().getMediaByIdsListChunked(oldIds)
        if (oldEntities.isEmpty()) return

        val oldByPath = oldEntities
            .filter { it.filePath.isNotBlank() }
            .associateBy { ExcludedFolderMatcher.normalizePath(it.filePath) }
        if (oldByPath.isEmpty()) return

        val faceDao = database.faceDao()
        for (i in upserts.indices) {
            val newEntity = upserts[i]
            if (newEntity.filePath.isBlank()) continue
            val normPath = ExcludedFolderMatcher.normalizePath(newEntity.filePath)
            val oldEntity = oldByPath[normPath] ?: continue
            if (oldEntity.id == newEntity.id) continue

            val sameVersion = oldEntity.isSameVersion(newEntity.dateModified, newEntity.size)
            // Keep user-assigned face/person links across a move. Only carry the completed
            // scan status when the bytes are unchanged; otherwise the face worker must rescan
            // the retained boxes and refresh their geometry for the new content.
            faceDao.reassignFacesMediaId(oldEntity.id, newEntity.id)
            if (sameVersion) {
                faceDao.reassignFaceStatusMediaId(oldEntity.id, newEntity.id)
            }
            upserts[i] = newEntity.copy(
                // OCR cache tables are keyed by media ID and are removed with the old
                // row, so never carry the completion flag across an ID migration.
                isIndexedOcr = false,
                isIndexedFaces = sameVersion && (newEntity.isIndexedFaces || oldEntity.isIndexedFaces),
                pHash = if (sameVersion) newEntity.pHash ?: oldEntity.pHash else newEntity.pHash,
                latitude = if (sameVersion) newEntity.latitude ?: oldEntity.latitude else newEntity.latitude,
                longitude = if (sameVersion) newEntity.longitude ?: oldEntity.longitude else newEntity.longitude,
                fileHash = if (sameVersion) newEntity.fileHash ?: oldEntity.fileHash else newEntity.fileHash
            )
        }
    }

    /** AI indexing, geocoding and photo-sphere jobs after new photos (shared by full and fast sync). */
    private suspend fun scheduleIndexing(newPhotosCount: Int) {
        // AI Indexing & background workers (respect per-feature AI folder policy)
        val (aiConfig, galleryExcluded) = com.inferno.gallery.data.ai.AiIndexingSupport.loadScope(appContext)

        val aiSchedule = settingsRepo.aiIndexingScheduleFlow.first()

        val autoIndexSmartEnabled = settingsRepo.smartSearchAutoIndexFlow.first()
        val smartReady = SmartSearchEngine.getInstance(appContext).isModelDownloaded() &&
            com.inferno.gallery.data.ai.AiIndexingSupport.getEligibleUnindexedSmartCount(database, aiConfig, galleryExcluded) > 0
        // Count unindexed items only when this feature would actually use the count
        if (autoIndexSmartEnabled && newPhotosCount > 0 && smartReady) {
            val indexRequest = com.inferno.gallery.workers.utils.AiWorkerCoordinator
                .buildBackgroundAiWorkRequest<SmartSearchIndexWorker>(aiSchedule, minimumInitialDelayMs = 20_000L)
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                "SmartSearchIndexWorker",
                ExistingWorkPolicy.KEEP,
                indexRequest
            )
        }

        val faceRecognitionEnabled = settingsRepo.faceRecognitionEnabledFlow.first()
        val autoIndexFacesEnabled = settingsRepo.faceAutoIndexFlow.first()
        val faceEngine = FaceRecognitionEngine.getInstance(appContext)
        if (faceRecognitionEnabled && autoIndexFacesEnabled && faceEngine.isModelDownloaded() &&
            com.inferno.gallery.data.ai.AiIndexingSupport.getEligibleUnindexedFaceCount(database, aiConfig, galleryExcluded) > 0
        ) {
            val faceIndexRequest = com.inferno.gallery.workers.utils.AiWorkerCoordinator
                .buildBackgroundAiWorkRequest<FaceIndexWorker>(aiSchedule, minimumInitialDelayMs = 20_000L)
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                "FaceIndexWorker",
                ExistingWorkPolicy.KEEP,
                faceIndexRequest
            )
        }

        val ocrEnabled = settingsRepo.ocrIndexingEnabledFlow.first()
        val ocrEngine = com.inferno.gallery.data.ai.OcrEngine.getInstance(appContext)
        if (ocrEnabled && ocrEngine.isModelDownloaded() && newPhotosCount > 0 &&
            com.inferno.gallery.data.ai.AiIndexingSupport.getEligibleUnindexedOcrCount(database, aiConfig, galleryExcluded) > 0
        ) {
            val ocrIndexRequest = com.inferno.gallery.workers.utils.AiWorkerCoordinator
                .buildBackgroundAiWorkRequest<OcrIndexWorker>(aiSchedule, minimumInitialDelayMs = 20_000L)
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                "OcrIndexWorker",
                ExistingWorkPolicy.KEEP,
                ocrIndexRequest
            )
        }

        if (newPhotosCount > 0) {
            val geocodeRequest = OneTimeWorkRequestBuilder<ReverseGeocodeWorker>()
                .setConstraints(ReverseGeocodeWorker.buildConstraints())
                .build()
            // The Application startup request may already be running against an empty
            // Room database. Append this post-sync pass instead of silently dropping it.
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                "ReverseGeocodeWorker",
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                geocodeRequest
            )

            // Background photo sphere classification so refresh is instantaneous
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                try {
                    val sphereCandidates = database.mediaDao().getUncheckedSphereCandidates()
                    if (sphereCandidates.isNotEmpty()) {
                        val sphereEntities = sphereCandidates.map { candidate ->
                            val isSphere = PhotoSphereHelper.isPhotoSphere(
                                context = appContext,
                                filePath = candidate.filePath,
                                uriString = candidate.uriString
                            )
                            PhotoSphereEntity(mediaId = candidate.id, isSphere = isSphere)
                        }
                        database.mediaDao().insertPhotoSpheres(sphereEntities)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Photo sphere check failed", e)
                }
            }
        }
    }
    /**
     * Indexes only the selected device paths with the existing Room + MediaStore engine.
     * This is used by [com.inferno.gallery.workers.ManualIndexingWorker]. It is idempotent:
     * a path whose MediaStore version matches the stored row is reported as skipped, not
     * duplicated. Changed files are updated and their stale OCR/search scan results cleared.
     * With [readExifMetadata] false (Fast profile) files are not opened for EXIF data.
     */
    suspend fun indexPaths(
        paths: List<String>,
        readExifMetadata: Boolean,
        onOutcome: suspend (TargetedPathOutcome) -> Unit
    ): TargetedIndexSummary = withContext(Dispatchers.IO) {
        var indexed = 0
        var updated = 0
        var skipped = 0
        var failed = 0
        val uniquePaths = paths.distinct()
        for (path in uniquePaths) {
            currentCoroutineContext().ensureActive()
            val outcome = try {
                indexSinglePath(path, readExifMetadata)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: SecurityException) {
                TargetedPathOutcome(path, TargetedPathStatus.FAILED, "Permission denied or file is not readable")
            } catch (e: OutOfMemoryError) {
                TargetedPathOutcome(path, TargetedPathStatus.FAILED, "Not enough memory to read this file")
            } catch (e: java.io.FileNotFoundException) {
                TargetedPathOutcome(path, TargetedPathStatus.FAILED, "File not found")
            } catch (e: Exception) {
                TargetedPathOutcome(path, TargetedPathStatus.FAILED, e.message ?: "Could not index this file")
            }
            when (outcome.status) {
                TargetedPathStatus.INDEXED -> indexed++
                TargetedPathStatus.UPDATED -> updated++
                TargetedPathStatus.SKIPPED -> skipped++
                TargetedPathStatus.FAILED -> failed++
            }
            try {
                onOutcome(outcome)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Outcome callback failed for $path: ${e.message}")
            }
        }
        TargetedIndexSummary(uniquePaths.size, indexed, updated, skipped, failed)
    }

    /**
     * Removes database rows under selected folder roots whose files were deleted, so a
     * targeted reindex does not leave ghost entries behind.
     */
    suspend fun pruneDeletedUnder(roots: List<String>): Int = withContext(Dispatchers.IO) {
        var pruned = 0
        for (root in roots.distinct()) {
            currentCoroutineContext().ensureActive()
            if (root.isBlank()) continue
            val prefix = if (root.endsWith("/")) root else "$root/"
            val candidates = try {
                database.mediaDao().getMediaByPathPrefix(prefix)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Unable to inspect indexed files under $root", error)
                emptyList()
            }
            val deletedIds = candidates
                .filter { it.bucketName != "Trash" && it.filePath.isNotBlank() && !File(it.filePath).exists() }
                .map { it.id }
            if (deletedIds.isNotEmpty()) {
                database.mediaDao().deleteByIdsChunked(deletedIds)
                dropStaleScanResults(deletedIds)
                pruned += deletedIds.size
            }
        }
        pruned
    }

    private data class ScannedMediaRow(
        val id: Long,
        val dataPath: String,
        val bucket: String,
        val dateAddedSec: Long,
        val dateTakenMs: Long,
        val size: Long,
        val displayName: String,
        val dateModifiedSec: Long,
        val mediaType: Int,
        val mimeType: String,
        val durationMs: Long?,
        val isTrashed: Boolean,
        val volumeName: String
    )

    private suspend fun indexSinglePath(path: String, readExifMetadata: Boolean): TargetedPathOutcome {
        if (path.isBlank()) return TargetedPathOutcome(path, TargetedPathStatus.SKIPPED, "Empty path")
        val file = File(path)
        if (!file.exists() || !file.isFile) {
            // Deleted-file handling: remove stale rows for this path so no ghost remains.
            val existing = database.mediaDao().getMediaByPath(path)
                ?: return TargetedPathOutcome(path, TargetedPathStatus.SKIPPED, "File no longer exists")
            database.mediaDao().deleteByIdsChunked(listOf(existing.id))
            dropStaleScanResults(listOf(existing.id))
            return TargetedPathOutcome(path, TargetedPathStatus.SKIPPED, "File no longer exists; removed from index")
        }
        if (!file.canRead()) {
            return TargetedPathOutcome(path, TargetedPathStatus.FAILED, "Permission denied or file is not readable")
        }
        if (!isMediaFile(file.name)) {
            return TargetedPathOutcome(path, TargetedPathStatus.SKIPPED, "Unsupported media type")
        }

        val scannedUri = scanFileAndWait(path)
        val row = queryScannedMediaRow(path, scannedUri)
            ?: return TargetedPathOutcome(path, TargetedPathStatus.FAILED, "MediaStore could not index this file")

        val isVideo = row.mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO ||
            row.mimeType.startsWith("video/") ||
            isVideoExtension(file.name)
        val name = row.displayName.ifBlank { file.name }
        val mimeType = row.mimeType.ifBlank { guessMimeType(name, isVideo) }
        val dateModified = row.dateModifiedSec.takeIf { it > 0L } ?: (file.lastModified() / 1000L).takeIf { it > 0L } ?: row.dateAddedSec
        val size = row.size.takeIf { it > 0L } ?: file.length()
        val dateTakenSec = if (row.dateTakenMs > 0L) row.dateTakenMs / 1000L else 0L
        val parsedFilenameDate = if (dateTakenSec <= 0L) FilenameDateParser.parseDateFromFilename(name) else null
        val exifDate = if (readExifMetadata && !isVideo && dateTakenSec <= 0L && parsedFilenameDate == null) {
            FilenameDateParser.extractExifDate(path)
        } else null
        val dateAdded = when {
            dateTakenSec > 0L -> dateTakenSec
            parsedFilenameDate != null && parsedFilenameDate > 0L -> parsedFilenameDate
            exifDate != null && exifDate > 0L -> exifDate
            dateModified > 0L -> dateModified
            else -> row.dateAddedSec
        }
        val latLong = if (readExifMetadata && !isVideo) {
            runCatching { androidx.exifinterface.media.ExifInterface(path).latLong }.getOrNull()
        } else null
        val latitude = latLong?.getOrNull(0)?.takeIf { !it.isNaN() }
        val longitude = latLong?.getOrNull(1)?.takeIf { !it.isNaN() }
        val bucketName = row.bucket.ifBlank { file.parentFile?.name ?: "Unknown" }
        val uriString = scannedUri ?: buildMediaUriString(row.id, isVideo)

        val existingById = database.mediaDao().getMediaById(row.id)
        val existing = existingById ?: database.mediaDao().getMediaByPath(path)
        val action = com.inferno.gallery.data.indexing.TargetedIndexPolicy.decide(
            existing = existing?.let {
                com.inferno.gallery.data.indexing.ExistingIndexFingerprint(
                    id = it.id,
                    filePath = it.filePath,
                    uriString = it.uriString,
                    dateModified = it.dateModified,
                    size = it.size,
                    latitude = it.latitude,
                    longitude = it.longitude
                )
            },
            id = row.id,
            filePath = path,
            uriString = uriString,
            dateModified = dateModified,
            size = size,
            readExifMetadata = readExifMetadata,
            latitude = latitude,
            longitude = longitude
        )
        if (action == com.inferno.gallery.data.indexing.TargetedIndexAction.SKIP) {
            return TargetedPathOutcome(path, TargetedPathStatus.SKIPPED, "Already up to date")
        }

        val versionChanged = existing != null && !existing.isSameVersion(dateModified, size)
        val entity = CoreMediaEntity(
            id = row.id,
            uriString = uriString,
            filePath = path,
            bucketName = bucketName,
            dateAdded = dateAdded,
            dateModified = dateModified,
            size = size,
            name = name,
            mimeType = mimeType,
            isVideo = isVideo,
            durationMs = row.durationMs,
            // OCR layouts, FTS text and document classifications are keyed by the
            // old MediaStore ID and are not migrated below. Re-run OCR for a replacement ID.
            isIndexedOcr = existing?.isIndexedOcr == true && !versionChanged && existing.id == row.id,
            isIndexedFaces = existing?.isIndexedFaces == true && !versionChanged,
            pHash = existing?.pHash?.takeIf { !versionChanged },
            // Fast profile may reuse GPS only when the file version is unchanged.
            latitude = if (readExifMetadata) latitude else existing?.latitude?.takeIf { !versionChanged },
            longitude = if (readExifMetadata) longitude else existing?.longitude?.takeIf { !versionChanged },
            fileHash = existing?.fileHash?.takeIf { !versionChanged },
            trashedAt = existing?.trashedAt ?: 0L
        )
        if (existing != null && existing.id != row.id) {
            // Insert the new parent row before moving FK-backed face/status rows. The old
            // ordering attempted the child updates first, which violates the core_media
            // foreign key; the swallowed failure then let deleting the old row cascade-delete
            // the user's face assignments. Keep the whole ID migration atomic.
            database.withTransaction {
                database.mediaDao().insert(entity)
                database.faceDao().reassignFacesMediaId(existing.id, row.id)
                database.faceDao().reassignFaceStatusMediaId(existing.id, row.id)
                database.mediaDao().deleteByIds(listOf(existing.id))
            }
        } else {
            database.mediaDao().insert(entity)
        }
        if (versionChanged) {
            dropStaleScanResults(listOfNotNull(existing?.id, row.id).distinct())
        }
        return TargetedPathOutcome(
            path = path,
            status = if (action == com.inferno.gallery.data.indexing.TargetedIndexAction.INSERT) {
                TargetedPathStatus.INDEXED
            } else {
                TargetedPathStatus.UPDATED
            }
        )
    }

    private suspend fun scanFileAndWait(path: String): String? = withTimeoutOrNull(15_000L) {
        suspendCancellableCoroutine { continuation ->
            try {
                MediaScannerConnection.scanFile(appContext, arrayOf(path), null) { _, uri ->
                    if (continuation.isActive) continuation.resume(uri?.toString())
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (continuation.isActive) continuation.resume(null)
            }
        }
    }

    private fun queryScannedMediaRow(path: String, scannedUri: String?): ScannedMediaRow? {
        val id = scannedUri?.let { uriString ->
            runCatching { android.content.ContentUris.parseId(android.net.Uri.parse(uriString)) }.getOrNull()
        }
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.MediaColumns.DATA,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DURATION,
            MediaStore.MediaColumns.IS_TRASHED,
            MediaStore.MediaColumns.IS_PENDING,
            MediaStore.MediaColumns.VOLUME_NAME
        )
        val selection: String
        val args: Array<String>
        if (id != null && id > 0L) {
            selection = "${MediaStore.Files.FileColumns._ID} = ?"
            args = arrayOf(id.toString())
        } else {
            selection = "${MediaStore.MediaColumns.DATA} = ?"
            args = arrayOf(path)
        }
        return runCatching {
            appContext.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                projection,
                selection,
                args,
                null
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                fun str(column: String): String {
                    val index = cursor.getColumnIndex(column)
                    return if (index >= 0 && !cursor.isNull(index)) cursor.getString(index) ?: "" else ""
                }
                fun long(column: String): Long {
                    val index = cursor.getColumnIndex(column)
                    return if (index >= 0 && !cursor.isNull(index)) cursor.getLong(index) else 0L
                }
                val pendingIndex = cursor.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)
                if (pendingIndex >= 0 && cursor.getInt(pendingIndex) == 1) return@use null
                val durationText = str(MediaStore.MediaColumns.DURATION)
                ScannedMediaRow(
                    id = long(MediaStore.Files.FileColumns._ID),
                    dataPath = str(MediaStore.MediaColumns.DATA),
                    bucket = str(MediaStore.Images.Media.BUCKET_DISPLAY_NAME),
                    dateAddedSec = long(MediaStore.MediaColumns.DATE_ADDED),
                    dateTakenMs = long(MediaStore.Images.Media.DATE_TAKEN),
                    size = long(MediaStore.MediaColumns.SIZE),
                    displayName = str(MediaStore.MediaColumns.DISPLAY_NAME),
                    dateModifiedSec = long(MediaStore.MediaColumns.DATE_MODIFIED),
                    mediaType = long(MediaStore.Files.FileColumns.MEDIA_TYPE).toInt(),
                    mimeType = str(MediaStore.MediaColumns.MIME_TYPE),
                    durationMs = durationText.toLongOrNull(),
                    isTrashed = long(MediaStore.MediaColumns.IS_TRASHED) == 1L,
                    volumeName = str(MediaStore.MediaColumns.VOLUME_NAME)
                )
            }
        }.getOrNull()
    }

    private fun buildMediaUriString(id: Long, isVideo: Boolean): String {
        val base = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        return android.content.ContentUris.withAppendedId(base, id).toString()
    }

    private fun isVideoExtension(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in setOf("mp4", "mkv", "mov", "webm", "3gp", "ts", "avi", "flv", "m4v")
    }

    private fun guessMimeType(name: String, isVideo: Boolean): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            "avif" -> "image/avif"
            "dng" -> "image/x-adobe-dng"
            "cr2" -> "image/x-canon-cr2"
            "nef" -> "image/x-nikon-nef"
            "arw" -> "image/x-sony-arw"
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "webm" -> "video/webm"
            "3gp" -> "video/3gpp"
            "avi" -> "video/x-msvideo"
            else -> if (isVideo) "video/*" else "image/*"
        }
    }

    private fun scanFilesAsync(paths: List<String>) {
        if (paths.isEmpty()) return
        try {
            for (chunk in paths.chunked(200)) {
                MediaScannerConnection.scanFile(
                    appContext,
                    chunk.toTypedArray(),
                    null,
                    null
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error triggering MediaScanner", e)
        }
    }
}

