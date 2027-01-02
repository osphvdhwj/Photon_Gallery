package com.inferno.gallery.data.indexing

import org.json.JSONArray
import org.json.JSONObject

/**
 * Manual indexing profiles. Each profile changes real processing in
 * [com.inferno.gallery.data.MediaSyncEngine.indexPaths] and the
 * [com.inferno.gallery.workers.ManualIndexingWorker].
 */
enum class IndexingProfile(val id: String) {
    /** Basic media discovery from MediaStore. No EXIF file reads and no AI work. */
    FAST("fast"),
    /** Normal metadata extraction (EXIF capture date and GPS) and MediaStore/DB reconciliation. */
    STANDARD("standard"),
    /** Standard plus enabled AI indexing (OCR, faces, smart search) and location geocoding. */
    THOROUGH("thorough");

    val config: IndexingProfileConfig
        get() = when (this) {
            FAST -> IndexingProfileConfig(
                extractExifMetadata = false,
                pruneDeletedTargets = true,
                enqueueAiWorkers = false,
                enqueueReverseGeocode = false
            )
            STANDARD -> IndexingProfileConfig(
                extractExifMetadata = true,
                pruneDeletedTargets = true,
                enqueueAiWorkers = false,
                enqueueReverseGeocode = false
            )
            THOROUGH -> IndexingProfileConfig(
                extractExifMetadata = true,
                pruneDeletedTargets = true,
                enqueueAiWorkers = true,
                enqueueReverseGeocode = true
            )
        }

    companion object {
        fun fromId(id: String?): IndexingProfile =
            entries.firstOrNull { it.id == id?.trim()?.lowercase() } ?: STANDARD
    }
}

data class IndexingProfileConfig(
    val extractExifMetadata: Boolean,
    val pruneDeletedTargets: Boolean,
    val enqueueAiWorkers: Boolean,
    val enqueueReverseGeocode: Boolean
)

enum class IndexingTargetKind(val id: String) {
    FILE("file"),
    FOLDER("folder");

    companion object {
        fun fromId(id: String?): IndexingTargetKind =
            entries.firstOrNull { it.id == id } ?: FILE
    }
}

data class IndexingTarget(
    val uri: String,
    val displayName: String,
    val kind: IndexingTargetKind,
    val addedAtMs: Long = 0L
) {
    val isFolder: Boolean get() = kind == IndexingTargetKind.FOLDER
    val key: String get() = IndexingQueue.key(uri)

    fun normalized(): IndexingTarget {
        val cleanUri = IndexingQueue.key(uri)
        return copy(
            uri = cleanUri,
            displayName = displayName.trim().ifBlank {
                cleanUri.substringAfterLast('/').ifBlank { cleanUri }
            }
        )
    }
}

/** Pure queue rules shared by the UI and tests. */
object IndexingQueue {
    const val MAX_TARGETS = 5000

    fun key(uri: String): String = uri.trim().trimEnd('/')

    /** Adds new targets, removes duplicates by normalized URI, and keeps existing order. */
    fun add(existing: List<IndexingTarget>, incoming: List<IndexingTarget>): List<IndexingTarget> {
        if (incoming.isEmpty() || existing.size >= MAX_TARGETS) return existing
        val seen = existing.mapTo(HashSet()) { it.key }
        val result = existing.toMutableList()
        for (target in incoming) {
            val key = target.key
            if (key.isEmpty() || key in seen) continue
            if (result.size >= MAX_TARGETS) break
            seen.add(key)
            result.add(target.normalized())
        }
        return result
    }

    fun remove(existing: List<IndexingTarget>, uri: String): List<IndexingTarget> {
        val key = key(uri)
        return existing.filterNot { it.key == key }
    }

    fun contains(existing: List<IndexingTarget>, uri: String): Boolean =
        existing.any { it.key == key(uri) }
}

enum class IndexingRunStatus { IDLE, PREPARING, RUNNING, PAUSED, COMPLETED, COMPLETED_WITH_ERRORS, CANCELLED, FAILED }

enum class IndexingStage { IDLE, RESOLVING, SCANNING, INDEXING, FINALIZING, AI, DONE }

data class IndexingFailure(
    val target: String,
    val path: String?,
    val reason: String,
    val stage: String = ""
)

enum class TargetOutcome { SUCCESS, SKIPPED, FAILED }

enum class TargetedPathStatus { INDEXED, UPDATED, SKIPPED, FAILED }

data class TargetedPathOutcome(
    val path: String,
    val status: TargetedPathStatus,
    val reason: String? = null
)

data class TargetedIndexSummary(
    val total: Int,
    val indexed: Int,
    val updated: Int,
    val skipped: Int,
    val failed: Int,
    val pruned: Int = 0
)

data class IndexingRunState(
    val runId: Long = 0L,
    val profile: IndexingProfile = IndexingProfile.STANDARD,
    val status: IndexingRunStatus = IndexingRunStatus.IDLE,
    val stage: IndexingStage = IndexingStage.IDLE,
    val currentFolder: String = "",
    val currentFile: String = "",
    val discovered: Int = 0,
    val processed: Int = 0,
    val succeeded: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
    val failures: List<IndexingFailure> = emptyList(),
    val pendingTargets: List<IndexingTarget> = emptyList(),
    val interrupted: Boolean = false,
    val startedAtMs: Long = 0L,
    val finishedAtMs: Long = 0L
) {
    val remaining: Int get() = (discovered - processed).coerceAtLeast(0)
    val percent: Int
        get() = when {
            status == IndexingRunStatus.COMPLETED || status == IndexingRunStatus.COMPLETED_WITH_ERRORS -> 100
            discovered <= 0 -> 0
            else -> ((processed.toLong() * 100L) / discovered.toLong()).toInt().coerceIn(0, 100)
        }
    val isActive: Boolean get() = status == IndexingRunStatus.PREPARING || status == IndexingRunStatus.RUNNING
    val canResume: Boolean get() = status == IndexingRunStatus.PAUSED && pendingTargets.isNotEmpty()
}

/** Counters update rules, kept pure so they can be unit tested without Android. */
fun IndexingRunState.recordOutcome(
    outcome: TargetOutcome,
    failure: IndexingFailure? = null
): IndexingRunState = when (outcome) {
    TargetOutcome.SUCCESS -> copy(processed = processed + 1, succeeded = succeeded + 1)
    TargetOutcome.SKIPPED -> copy(processed = processed + 1, skipped = skipped + 1)
    TargetOutcome.FAILED -> copy(
        processed = processed + 1,
        failed = failed + 1,
        failures = if (failure != null && failures.size < MAX_FAILURES) failures + failure else failures
    )
}

const val MAX_FAILURES = 500

/** Existing row facts used by [TargetedIndexPolicy]. */
data class ExistingIndexFingerprint(
    val id: Long,
    val filePath: String,
    val uriString: String,
    val dateModified: Long,
    val size: Long,
    val latitude: Double?,
    val longitude: Double?
)

enum class TargetedIndexAction { INSERT, UPDATE, SKIP }

/**
 * Decides whether a selected file needs a new row, an update, or is already up to date.
 * Repeated indexing is idempotent: an unchanged file is skipped, never duplicated.
 */
object TargetedIndexPolicy {
    fun decide(
        existing: ExistingIndexFingerprint?,
        id: Long,
        filePath: String,
        uriString: String,
        dateModified: Long,
        size: Long,
        readExifMetadata: Boolean,
        latitude: Double?,
        longitude: Double?
    ): TargetedIndexAction {
        if (existing == null) return TargetedIndexAction.INSERT
        val sameVersion = existing.dateModified == dateModified && existing.size == size
        val sameIdentity = existing.id == id && existing.filePath == filePath && existing.uriString == uriString
        fun sameGps(a: Double?, b: Double?): Boolean = when {
            a == null && b == null -> true
            a != null && b != null -> kotlin.math.abs(a - b) < 1e-6
            else -> false
        }
        val gpsMatches = !readExifMetadata || (sameGps(existing.latitude, latitude) && sameGps(existing.longitude, longitude))
        return if (sameVersion && sameIdentity && gpsMatches) TargetedIndexAction.SKIP else TargetedIndexAction.UPDATE
    }
}

/** Recovers a run that was active when the app process was killed. */
object IndexingRunRecovery {
    fun recover(stored: IndexingRunState?): IndexingRunState? {
        if (stored == null) return null
        return if (stored.isActive) {
            stored.copy(
                status = IndexingRunStatus.PAUSED,
                stage = IndexingStage.IDLE,
                currentFile = "",
                interrupted = true
            )
        } else stored
    }
}

data class RetryPlan(val paths: List<String>, val targets: List<IndexingTarget>)

/** Turns failures into retry inputs. File failures retry by path; folder failures by queued target. */
object IndexingFailurePlanner {
    fun plan(failures: List<IndexingFailure>, queue: List<IndexingTarget>): RetryPlan {
        val paths = failures.mapNotNull { it.path?.takeIf { p -> p.isNotBlank() } }.distinct()
        val targets = failures
            .filter { it.path.isNullOrBlank() }
            .mapNotNull { failure -> queue.firstOrNull { it.displayName == failure.target } }
            .distinctBy { it.key }
        return RetryPlan(paths = paths, targets = targets)
    }

    fun isEmpty(plan: RetryPlan): Boolean = plan.paths.isEmpty() && plan.targets.isEmpty()
}

data class IndexingHistoryEntry(
    val runId: Long,
    val profile: IndexingProfile,
    val status: IndexingRunStatus,
    val discovered: Int,
    val succeeded: Int,
    val skipped: Int,
    val failed: Int,
    val startedAtMs: Long,
    val finishedAtMs: Long
)

/** JSON persistence codec for the manual indexing queue and run state. */
object ManualIndexingCodec {

    fun encodeTarget(target: IndexingTarget): JSONObject = JSONObject()
        .put("uri", target.uri)
        .put("name", target.displayName)
        .put("kind", target.kind.id)
        .put("addedAt", target.addedAtMs)

    fun decodeTarget(obj: JSONObject?): IndexingTarget? {
        if (obj == null) return null
        val uri = obj.optString("uri", "").trim()
        if (uri.isEmpty()) return null
        return IndexingTarget(
            uri = uri,
            displayName = obj.optString("name", ""),
            kind = IndexingTargetKind.fromId(obj.optString("kind", "")),
            addedAtMs = obj.optLong("addedAt", 0L)
        ).normalized()
    }

    fun encodeTargets(targets: List<IndexingTarget>): String {
        val array = JSONArray()
        targets.forEach { array.put(encodeTarget(it)) }
        return array.toString()
    }

    fun decodeTargets(raw: String?): List<IndexingTarget> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            val out = ArrayList<IndexingTarget>(array.length())
            for (i in 0 until array.length()) {
                decodeTarget(array.optJSONObject(i))?.let { out.add(it) }
            }
            IndexingQueue.add(emptyList(), out)
        }.getOrDefault(emptyList())
    }

    fun encodeFailure(failure: IndexingFailure): JSONObject = JSONObject()
        .put("target", failure.target)
        .put("path", failure.path ?: JSONObject.NULL)
        .put("reason", failure.reason)
        .put("stage", failure.stage)

    fun decodeFailure(obj: JSONObject?): IndexingFailure? {
        if (obj == null) return null
        val target = obj.optString("target", "")
        val reason = obj.optString("reason", "")
        if (target.isEmpty() && reason.isEmpty()) return null
        val path = if (obj.isNull("path")) null else obj.optString("path", "").takeIf { it.isNotBlank() }
        return IndexingFailure(target, path, reason, obj.optString("stage", ""))
    }

    fun encodeFailures(failures: List<IndexingFailure>): String {
        val array = JSONArray()
        failures.forEach { array.put(encodeFailure(it)) }
        return array.toString()
    }

    fun decodeFailures(raw: String?): List<IndexingFailure> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            val out = ArrayList<IndexingFailure>(array.length())
            for (i in 0 until array.length()) {
                decodeFailure(array.optJSONObject(i))?.let { out.add(it) }
            }
            out
        }.getOrDefault(emptyList())
    }

    fun encodeStringList(values: List<String>): String {
        val array = JSONArray()
        values.forEach { array.put(it) }
        return array.toString()
    }

    fun decodeStringList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            val out = ArrayList<String>(array.length())
            for (i in 0 until array.length()) {
                val value = array.optString(i, "")
                if (value.isNotBlank()) out.add(value)
            }
            out.distinct()
        }.getOrDefault(emptyList())
    }

    fun encodeRun(state: IndexingRunState): String = JSONObject()
        .put("runId", state.runId)
        .put("profile", state.profile.id)
        .put("status", state.status.name)
        .put("stage", state.stage.name)
        .put("currentFolder", state.currentFolder)
        .put("currentFile", state.currentFile)
        .put("discovered", state.discovered)
        .put("processed", state.processed)
        .put("succeeded", state.succeeded)
        .put("skipped", state.skipped)
        .put("failed", state.failed)
        .put("failures", JSONArray(decodeRawArray(encodeFailures(state.failures))))
        .put("pendingTargets", JSONArray(decodeRawArray(encodeTargets(state.pendingTargets))))
        .put("interrupted", state.interrupted)
        .put("startedAt", state.startedAtMs)
        .put("finishedAt", state.finishedAtMs)
        .toString()

    private fun decodeRawArray(raw: String): List<Any> = runCatching {
        val array = JSONArray(raw)
        val out = ArrayList<Any>(array.length())
        for (i in 0 until array.length()) {
            array.opt(i)?.let { if (it != JSONObject.NULL) out.add(it) }
        }
        out
    }.getOrDefault(emptyList())

    fun decodeRun(raw: String?): IndexingRunState? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val obj = JSONObject(raw)
            fun <T> listFromArray(name: String, decode: (JSONObject?) -> T?): List<T> {
                val array = obj.optJSONArray(name) ?: return emptyList()
                val out = ArrayList<T>(array.length())
                for (i in 0 until array.length()) {
                    decode(array.optJSONObject(i))?.let { out.add(it) }
                }
                return out
            }
            IndexingRunState(
                runId = obj.optLong("runId", 0L),
                profile = IndexingProfile.fromId(obj.optString("profile", "")),
                status = runCatching { IndexingRunStatus.valueOf(obj.optString("status", "IDLE")) }
                    .getOrDefault(IndexingRunStatus.IDLE),
                stage = runCatching { IndexingStage.valueOf(obj.optString("stage", "IDLE")) }
                    .getOrDefault(IndexingStage.IDLE),
                currentFolder = obj.optString("currentFolder", ""),
                currentFile = obj.optString("currentFile", ""),
                discovered = obj.optInt("discovered", 0).coerceAtLeast(0),
                processed = obj.optInt("processed", 0).coerceAtLeast(0),
                succeeded = obj.optInt("succeeded", 0).coerceAtLeast(0),
                skipped = obj.optInt("skipped", 0).coerceAtLeast(0),
                failed = obj.optInt("failed", 0).coerceAtLeast(0),
                failures = listFromArray("failures", ::decodeFailure),
                pendingTargets = listFromArray("pendingTargets", ::decodeTarget),
                interrupted = obj.optBoolean("interrupted", false),
                startedAtMs = obj.optLong("startedAt", 0L),
                finishedAtMs = obj.optLong("finishedAt", 0L)
            )
        }.getOrNull()
    }

    fun encodeHistory(entries: List<IndexingHistoryEntry>): String {
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(
                JSONObject()
                    .put("runId", entry.runId)
                    .put("profile", entry.profile.id)
                    .put("status", entry.status.name)
                    .put("discovered", entry.discovered)
                    .put("succeeded", entry.succeeded)
                    .put("skipped", entry.skipped)
                    .put("failed", entry.failed)
                    .put("startedAt", entry.startedAtMs)
                    .put("finishedAt", entry.finishedAtMs)
            )
        }
        return array.toString()
    }

    fun decodeHistory(raw: String?): List<IndexingHistoryEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            val out = ArrayList<IndexingHistoryEntry>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                out.add(
                    IndexingHistoryEntry(
                        runId = obj.optLong("runId", 0L),
                        profile = IndexingProfile.fromId(obj.optString("profile", "")),
                        status = runCatching { IndexingRunStatus.valueOf(obj.optString("status", "COMPLETED")) }
                            .getOrDefault(IndexingRunStatus.COMPLETED),
                        discovered = obj.optInt("discovered", 0),
                        succeeded = obj.optInt("succeeded", 0),
                        skipped = obj.optInt("skipped", 0),
                        failed = obj.optInt("failed", 0),
                        startedAtMs = obj.optLong("startedAt", 0L),
                        finishedAtMs = obj.optLong("finishedAt", 0L)
                    )
                )
            }
            out
        }.getOrDefault(emptyList())
    }
}
