package com.inferno.gallery.data.ai

import android.content.Context
import android.net.Uri
import com.inferno.gallery.data.db.DatabaseProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive

/**
 * Coordinates optional, fully-offline CLIP aesthetic scoring and persistent score caching.
 *
 * The model is only opened after the user has downloaded it. Existing scores are reused when
 * both the source modification timestamp and model version match.
 */
class AestheticScoringService private constructor(context: Context) {
    companion object {
        const val MODEL_VERSION = "clip-aesthetic-litert-laion-v1"
        @Volatile private var instance: AestheticScoringService? = null

        fun getInstance(context: Context): AestheticScoringService =
            instance ?: synchronized(this) {
                instance ?: AestheticScoringService(context.applicationContext).also { instance = it }
            }
    }

    private val appContext = context.applicationContext
    private val database get() = DatabaseProvider.getDatabase(appContext)
    private val scanMutex = Mutex()

    data class Progress(
        val completed: Int,
        val total: Int,
        val currentName: String? = null
    ) {
        val percent: Int get() = if (total <= 0) 100 else (completed * 100 / total).coerceIn(0, 100)
    }

    /**
     * Scores local images without network access. Videos and unsupported image URIs are skipped.
     * The callback is invoked on the caller's coroutine context after each item.
     */
    suspend fun scoreLibrary(
        forceRescore: Boolean = false,
        onProgress: (Progress) -> Unit = {}
    ): Result<Int> = scanMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                check(ClipAestheticModelManager.isDownloaded(appContext)) {
                    "Download the offline CLIP aesthetic model before scoring"
                }
                val media = database.mediaDao().getAllMedia()
                    .asSequence()
                    .filterNot { it.isVideo }
                    .filter { it.uriString.isNotBlank() }
                    .toList()
                val existing = database.aestheticScoreDao().getAll()
                    .associateBy { it.mediaUri }
                var scored = 0
                ClipAestheticModelManager.openScorer(appContext).use { scorer ->
                    media.forEachIndexed { index, item ->
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val previous = existing[item.uriString]
                        val isFresh = previous != null &&
                            previous.sourceDateModified == item.dateModified &&
                            previous.modelVersion == MODEL_VERSION
                        if (forceRescore || !isFresh) {
                            try {
                                val score = scorer.score(Uri.parse(item.uriString))
                                database.aestheticScoreDao().upsert(
                                    AestheticScoreEntity(
                                        mediaUri = item.uriString,
                                        score = score,
                                        scoredAt = System.currentTimeMillis(),
                                        sourceDateModified = item.dateModified,
                                        modelVersion = MODEL_VERSION
                                    )
                                )
                                scored++
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Throwable) {
                                // A revoked URI, corrupt file, or unsupported decoder must not abort
                                // scoring the rest of the library.
                            }
                        }
                        onProgress(Progress(index + 1, media.size, item.name))
                    }
                }
                scored
            }
        }
    }

    suspend fun getTop(limit: Int = 100): List<AestheticScoreEntity> =
        withContext(Dispatchers.IO) {
            database.aestheticScoreDao().getTop(limit.coerceIn(1, 1_000))
        }

    suspend fun getScoredCount(): Int = withContext(Dispatchers.IO) {
        database.aestheticScoreDao().getScoredCount()
    }
}
