package com.inferno.gallery.workers

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.inferno.gallery.data.IndexingProgressManager
import com.inferno.gallery.data.MediaSyncEngine
import com.inferno.gallery.data.SettingsRepository
import com.inferno.gallery.data.ai.FaceRecognitionEngine
import com.inferno.gallery.data.ai.OcrEngine
import com.inferno.gallery.data.ai.SmartSearchEngine
import com.inferno.gallery.data.indexing.IndexingFailure
import com.inferno.gallery.data.indexing.IndexingProfile
import com.inferno.gallery.data.indexing.IndexingRunStatus
import com.inferno.gallery.data.indexing.IndexingStage
import com.inferno.gallery.data.indexing.IndexingTarget
import com.inferno.gallery.data.indexing.IndexingTargetKind
import com.inferno.gallery.data.indexing.IndexingTargetResolver
import com.inferno.gallery.data.indexing.ManualIndexingCodec
import com.inferno.gallery.data.indexing.ManualIndexingManager
import com.inferno.gallery.data.indexing.TargetOutcome
import com.inferno.gallery.data.indexing.TargetedPathStatus
import com.inferno.gallery.data.indexing.recordOutcome
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Processes the manual indexing queue through the existing [MediaSyncEngine].
 * Profiles control real work: Fast skips EXIF file reads, Standard extracts EXIF
 * metadata, Thorough also starts enabled AI workers and reverse geocoding.
 */
class ManualIndexingWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val TAG = "ManualIndexingWorker"
        const val KEY_RUN_ID = "run_id"
        const val KEY_PROFILE = "profile"
        const val KEY_TARGETS_JSON = "targets_json"
        const val KEY_RETRY_PATHS_JSON = "retry_paths_json"
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
        } catch (_: Throwable) {}
        val context = applicationContext
        ManualIndexingManager.initialize(context)
        val runId = inputData.getLong(KEY_RUN_ID, 0L)
        if (runId <= 0L) return@withContext Result.failure()
        val profile = IndexingProfile.fromId(inputData.getString(KEY_PROFILE))
        val config = profile.config
        val storedState = ManualIndexingManager.run.value.takeIf { it.runId == runId }
        val retryPaths = ManualIndexingCodec.decodeStringList(inputData.getString(KEY_RETRY_PATHS_JSON))
        val retryTargets = retryPaths.map { path ->
            IndexingTarget(
                uri = Uri.fromFile(File(path)).toString(),
                displayName = File(path).name.ifBlank { path },
                kind = IndexingTargetKind.FILE
            )
        }
        val queuedTargets = ManualIndexingCodec.decodeTargets(inputData.getString(KEY_TARGETS_JSON))
        val targets = when {
            queuedTargets.isNotEmpty() || retryTargets.isNotEmpty() ->
                com.inferno.gallery.data.indexing.IndexingQueue.add(queuedTargets, retryTargets)
            storedState != null -> storedState.pendingTargets
            else -> emptyList()
        }
        var remainingTargets = targets.toList()
        val engine = MediaSyncEngine.getInstance(context)

        try {
            ManualIndexingManager.updateRun(runId) {
                it.copy(
                    profile = profile,
                    status = IndexingRunStatus.RUNNING,
                    stage = IndexingStage.RESOLVING,
                    interrupted = false,
                    discovered = 0,
                    processed = 0,
                    succeeded = 0,
                    skipped = 0,
                    failed = 0,
                    failures = emptyList(),
                    pendingTargets = targets,
                    startedAtMs = it.startedAtMs.takeIf { ts -> ts > 0L } ?: System.currentTimeMillis(),
                    finishedAtMs = 0L
                )
            }

            // ── 1. Resolve selected files/folders to device media paths ──
            val resolved = IndexingTargetResolver.resolve(context, targets)
            var failureList = resolved.failures.toMutableList()
            val files = resolved.files
            val targetFileCounts = files.groupingBy { it.targetUri }.eachCount().toMutableMap()
            // Targets with zero resolved files (for example an empty folder) are complete.
            val activeTargetKeys = files.map { it.targetUri }.toSet()
            remainingTargets = targets.filter { it.uri in activeTargetKeys }

            ManualIndexingManager.updateRun(runId) { state ->
                state.copy(
                    stage = if (config.extractExifMetadata) IndexingStage.SCANNING else IndexingStage.INDEXING,
                    discovered = files.size + resolved.failures.size,
                    processed = resolved.failures.size,
                    failures = failureList.take(com.inferno.gallery.data.indexing.MAX_FAILURES),
                    failed = failureList.size,
                    pendingTargets = remainingTargets
                )
            }

            // ── 2. Prune deleted files under selected folder roots ──
            if (config.pruneDeletedTargets && resolved.folderRoots.isNotEmpty()) {
                val pruned = engine.pruneDeletedUnder(resolved.folderRoots)
                if (pruned > 0) {
                    ManualIndexingManager.updateRun(runId) { state ->
                        state.copy(
                            discovered = state.discovered + pruned,
                            processed = state.processed + pruned,
                            skipped = state.skipped + pruned
                        )
                    }
                }
            }

            // ── 2b. Make sure the folders are actually listable ────────────────
            // Some SAF providers (and some vendors) do not expose a plain File handle for a
            // tree. When the selected root cannot be listed, report one clear failure instead
            // of silently indexing nothing and finishing.
            if (resolved.folderRoots.isEmpty() && files.isEmpty() && resolved.failures.isEmpty()) {
                failureList.add(
                    IndexingFailure(
                        target = "Selected folders",
                        path = null,
                        reason = "Could not read the selected folder. Select it again or try another folder.",
                        stage = "RESOLVE"
                    )
                )
            }

            // ── 3. Index selected files with the existing engine ──
            ManualIndexingManager.updateRun(runId) { it.copy(stage = IndexingStage.INDEXING) }
            val summary = engine.indexPaths(
                paths = files.map { it.path },
                readExifMetadata = config.extractExifMetadata
            ) { outcome ->
                val resolvedFile = files.firstOrNull { it.path == outcome.path }
                val targetLabel = resolvedFile?.targetUri?.takeIf { it.isNotBlank() }
                    ?: outcome.path.substringAfterLast('/')
                val targetOutcome = when (outcome.status) {
                    TargetedPathStatus.INDEXED, TargetedPathStatus.UPDATED -> TargetOutcome.SUCCESS
                    TargetedPathStatus.SKIPPED -> TargetOutcome.SKIPPED
                    TargetedPathStatus.FAILED -> TargetOutcome.FAILED
                }
                val failure = if (targetOutcome == TargetOutcome.FAILED) {
                    IndexingFailure(
                        target = targetLabel,
                        path = outcome.path,
                        reason = outcome.reason ?: "Could not index this file",
                        stage = "INDEX"
                    )
                } else null
                if (failure != null && failureList.size < com.inferno.gallery.data.indexing.MAX_FAILURES) {
                    failureList.add(failure)
                }

                // Remove a target from the pending list once all of its files are processed.
                val targetUri = resolvedFile?.targetUri.orEmpty()
                if (targetUri.isNotBlank()) {
                    val left = (targetFileCounts[targetUri] ?: 1) - 1
                    targetFileCounts[targetUri] = left
                    if (left <= 0) {
                        remainingTargets = remainingTargets.filterNot { it.uri == targetUri }
                    }
                }

                ManualIndexingManager.updateRun(runId) { state ->
                    state.copy(
                        stage = IndexingStage.INDEXING,
                        currentFolder = File(outcome.path).parentFile?.name ?: "",
                        currentFile = outcome.path.substringAfterLast('/')
                    ).recordOutcome(targetOutcome, failure).copy(
                        failures = failureList.take(com.inferno.gallery.data.indexing.MAX_FAILURES),
                        failed = failureList.size,
                        pendingTargets = remainingTargets
                    )
                }
            }
            Log.d(
                TAG,
                "Targeted indexing done: total=${summary.total}, indexed=${summary.indexed}, " +
                    "updated=${summary.updated}, skipped=${summary.skipped}, failed=${summary.failed}"
            )

            // ── 4. Thorough profile: start enabled AI and geocoding workers ──
            if (config.enqueueAiWorkers) {
                ManualIndexingManager.updateRun(runId) {
                    it.copy(stage = IndexingStage.AI, currentFile = "", currentFolder = "")
                }
                enqueueThoroughWorkers(context)
            }

            ManualIndexingManager.updateRun(runId) { it.copy(stage = IndexingStage.FINALIZING) }
            // A cancel requested while the worker was finishing wins over the finish result.
            val current = ManualIndexingManager.run.value
            if (current.status == IndexingRunStatus.CANCELLED) {
                ManualIndexingManager.updateRun(runId) {
                    it.copy(stage = IndexingStage.IDLE, currentFile = "", currentFolder = "")
                }
            } else {
                ManualIndexingManager.finishRun(runId)
            }
            Result.success()
        } catch (ce: CancellationException) {
            // Safe stop: keep remaining targets so the user can resume. Nothing is lost because
            // indexing is idempotent and already indexed files are skipped on resume.
            ManualIndexingManager.markInterruptedIfActive(runId, remainingTargets)
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Manual indexing failed: ${e.message}", e)
            if (ManualIndexingManager.run.value.runId == runId &&
                ManualIndexingManager.run.value.status == IndexingRunStatus.RUNNING
            ) {
                // A crash or a genuine error keeps the remaining targets so the user can resume
                // or retry. Cancelled work is never retried by this catch block.
                ManualIndexingManager.markInterruptedIfActive(runId, remainingTargets)
                Result.retry()
            }
            Result.success()
        }
    }

    private suspend fun enqueueThoroughWorkers(context: Context) {
        val settings = SettingsRepository.getInstance(context)
        val workManager = WorkManager.getInstance(context)
        try {
            val ocrEnabled = settings.ocrIndexingEnabledFlow.first()
            if (ocrEnabled && OcrEngine.getInstance(context).isModelDownloaded()) {
                workManager.enqueueUniqueWork(
                    "OcrIndexWorker",
                    ExistingWorkPolicy.KEEP,
                    OneTimeWorkRequestBuilder<OcrIndexWorker>().build()
                )
            }
            val facesEnabled = settings.faceRecognitionEnabledFlow.first()
            val faceAuto = settings.faceAutoIndexFlow.first()
            if (facesEnabled && faceAuto && FaceRecognitionEngine.getInstance(context).isModelDownloaded()) {
                workManager.enqueueUniqueWork(
                    "FaceIndexWorker",
                    ExistingWorkPolicy.KEEP,
                    OneTimeWorkRequestBuilder<FaceIndexWorker>().build()
                )
            }
            val smartAuto = settings.smartSearchAutoIndexFlow.first()
            if (smartAuto && SmartSearchEngine.getInstance(context).isModelDownloaded()) {
                workManager.enqueueUniqueWork(
                    "SmartSearchIndexWorker",
                    ExistingWorkPolicy.KEEP,
                    OneTimeWorkRequestBuilder<SmartSearchIndexWorker>().build()
                )
            }
            val geocodeRequest = OneTimeWorkRequestBuilder<ReverseGeocodeWorker>()
                .setConstraints(ReverseGeocodeWorker.buildConstraints())
                .build()
            workManager.enqueueUniqueWork("ReverseGeocodeWorker", ExistingWorkPolicy.KEEP, geocodeRequest)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not start some Thorough-profile workers: ${e.message}")
        }
    }
}

/** Builds a manual indexing work request with exponential retry backoff. */
object ManualIndexingRequests {
    private const val BACKOFF_SECONDS = 30L

    fun build(
        runId: Long,
        profile: IndexingProfile,
        targets: List<IndexingTarget>,
        retryPaths: List<String> = emptyList()
    ) = OneTimeWorkRequestBuilder<ManualIndexingWorker>()
        .setInputData(
            workDataOf(
                ManualIndexingWorker.KEY_RUN_ID to runId,
                ManualIndexingWorker.KEY_PROFILE to profile.id,
                ManualIndexingWorker.KEY_TARGETS_JSON to ManualIndexingCodec.encodeTargets(targets),
                ManualIndexingWorker.KEY_RETRY_PATHS_JSON to ManualIndexingCodec.encodeStringList(retryPaths)
            )
        )
        .setBackoffCriteria(
            androidx.work.BackoffPolicy.EXPONENTIAL,
            BACKOFF_SECONDS,
            java.util.concurrent.TimeUnit.SECONDS
        )
        .build()

    fun enqueue(
        context: Context,
        runId: Long,
        profile: IndexingProfile,
        targets: List<IndexingTarget>,
        retryPaths: List<String> = emptyList()
    ) {
        ManualIndexingManager.initialize(context)
        ManualIndexingManager.prepareRun(
            runId = runId,
            profile = profile,
            targets = targets,
            discoveredHint = retryPaths.size
        )
        WorkManager.getInstance(context).enqueueUniqueWork(
            "manual_targeted_indexing",
            ExistingWorkPolicy.REPLACE,
            build(runId, profile, targets, retryPaths)
        )
    }

    fun pause(context: Context) {
        val state = ManualIndexingManager.run.value
        if (!state.isActive) return
        val remaining = state.pendingTargets
        ManualIndexingManager.markPaused(state.runId, remaining)
        WorkManager.getInstance(context).cancelUniqueWork("manual_targeted_indexing")
    }

    fun cancel(context: Context) {
        val state = ManualIndexingManager.run.value
        if (!state.isActive) return
        ManualIndexingManager.markCancelled(state.runId)
        // The run's own work request is cancelled by its unique name. A new retry is a different
        // request and must not be stopped by this call.
        WorkManager.getInstance(context).cancelUniqueWork("manual_targeted_indexing")
        IndexingProgressManager.markOcrPaused()
        IndexingProgressManager.markClipPaused()
    }

    fun resume(context: Context): Boolean {
        val state = ManualIndexingManager.run.value
        val targets = state.pendingTargets
        if (state.status != IndexingRunStatus.PAUSED || targets.isEmpty()) return false
        enqueue(context, System.currentTimeMillis(), state.profile, targets)
        return true
    }
}
