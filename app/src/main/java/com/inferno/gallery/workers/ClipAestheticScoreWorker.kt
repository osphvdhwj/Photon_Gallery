package com.inferno.gallery.workers

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.inferno.gallery.data.ai.AestheticScoreEntity
import com.inferno.gallery.data.ai.ClipAestheticModelManager
import com.inferno.gallery.data.db.DatabaseProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Scores local images with the offline CLIP ViT-B/32 + LAION aesthetic predictor. */
class ClipAestheticScoreWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!ClipAestheticModelManager.isDownloaded(applicationContext)) {
            return@withContext Result.failure(workDataOf("error" to "Aesthetic model is not downloaded"))
        }

        val resolver = applicationContext.contentResolver
        val dao = DatabaseProvider.getDatabase(applicationContext).aestheticScoreDao()
        val previous = runCatching { dao.getAll().associateBy { it.mediaUri } }.getOrDefault(emptyMap())
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.MediaColumns.DATE_MODIFIED
        )
        val selection = "${MediaStore.MediaColumns.IS_PENDING} = 0"
        var processed = 0
        var updated = 0
        var failed = 0

        try {
            ClipAestheticModelManager.openScorer(applicationContext).use { scorer ->
                resolver.query(
                    collection,
                    projection,
                    selection,
                    null,
                    "${MediaStore.MediaColumns.DATE_ADDED} DESC"
                )?.use { cursor ->
                    val total = cursor.count
                    val idIndex = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val modifiedIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)

                    while (cursor.moveToNext()) {
                        if (isStopped) return@withContext Result.retry()
                        val id = cursor.getLong(idIndex)
                        val sourceModified = cursor.getLong(modifiedIndex)
                        val uri = ContentUris.withAppendedId(collection, id)
                        val uriString = uri.toString()
                        val existing = previous[uriString]
                        if (existing?.sourceDateModified == sourceModified &&
                            existing.modelVersion == MODEL_VERSION
                        ) {
                            processed++
                            continue
                        }

                        val scoreResult = runCatching { scorer.score(uri) }
                        if (scoreResult.isFailure) {
                            failed++
                            processed++
                            if (processed % 10 == 0) {
                                setProgress(workDataOf(
                                    "processed" to processed,
                                    "total" to total,
                                    "updated" to updated,
                                    "failed" to failed
                                ))
                            }
                            continue
                        }

                        dao.upsert(
                            AestheticScoreEntity(
                                mediaUri = uriString,
                                score = scoreResult.getOrThrow(),
                                scoredAt = System.currentTimeMillis(),
                                sourceDateModified = sourceModified,
                                modelVersion = MODEL_VERSION
                            )
                        )
                        updated++
                        processed++
                        if (processed % 10 == 0 || processed == total) {
                            setProgress(workDataOf(
                                "processed" to processed,
                                "total" to total,
                                "updated" to updated,
                                "failed" to failed
                            ))
                        }
                    }
                } ?: return@withContext Result.failure(workDataOf("error" to "Could not query local photos"))
            }
            Result.success(workDataOf("updated" to updated, "failed" to failed))
        } catch (error: SecurityException) {
            Result.failure(workDataOf("error" to "Photo access permission is required"))
        } catch (error: Throwable) {
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "photon_clip_aesthetic_scoring"
        const val MODEL_VERSION = "laion-aesthetic-v1-clip-vit-b32"
    }
}
