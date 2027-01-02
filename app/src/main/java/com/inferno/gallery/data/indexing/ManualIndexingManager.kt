package com.inferno.gallery.data.indexing

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Holds the manual indexing queue, selected profile, live run progress, and run history.
 * State is persisted in SharedPreferences so a paused or interrupted run can be resumed
 * after the process restarts. All processing happens in [com.inferno.gallery.workers.ManualIndexingWorker]
 * through the existing MediaSyncEngine.
 */
object ManualIndexingManager {

    private const val PREFS = "manual_indexing_state"
    private const val KEY_QUEUE = "queue"
    private const val KEY_PROFILE = "profile"
    private const val KEY_RUN = "run"
    private const val KEY_HISTORY = "history"
    private const val MAX_HISTORY = 20

    @Volatile private var appContext: Context? = null

    private val _queue = MutableStateFlow<List<IndexingTarget>>(emptyList())
    val queue: StateFlow<List<IndexingTarget>> = _queue.asStateFlow()

    private val _profile = MutableStateFlow(IndexingProfile.STANDARD)
    val profile: StateFlow<IndexingProfile> = _profile.asStateFlow()

    private val _run = MutableStateFlow(IndexingRunState())
    val run: StateFlow<IndexingRunState> = _run.asStateFlow()

    private val _history = MutableStateFlow<List<IndexingHistoryEntry>>(emptyList())
    val history: StateFlow<List<IndexingHistoryEntry>> = _history.asStateFlow()

    @Synchronized
    fun initialize(context: Context) {
        val ctx = context.applicationContext
        if (appContext === ctx) return
        appContext = ctx
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _queue.value = ManualIndexingCodec.decodeTargets(prefs.getString(KEY_QUEUE, null))
        _profile.value = IndexingProfile.fromId(prefs.getString(KEY_PROFILE, null))
        _history.value = ManualIndexingCodec.decodeHistory(prefs.getString(KEY_HISTORY, null))
        val stored = ManualIndexingCodec.decodeRun(prefs.getString(KEY_RUN, null))
        val recovered = IndexingRunRecovery.recover(stored)
        _run.value = if (recovered == null) {
            IndexingRunState(profile = _profile.value)
        } else {
            recovered
        }
        if (stored != null && stored.isActive) persistRun(_run.value)
    }

    private fun requirePrefs(): android.content.SharedPreferences? {
        val ctx = appContext ?: return null
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    private fun persistQueue(targets: List<IndexingTarget>) {
        requirePrefs()?.edit()?.putString(KEY_QUEUE, ManualIndexingCodec.encodeTargets(targets))?.apply()
    }

    private fun persistRun(state: IndexingRunState) {
        requirePrefs()?.edit()?.putString(KEY_RUN, ManualIndexingCodec.encodeRun(state))?.apply()
    }

    private fun persistHistory(entries: List<IndexingHistoryEntry>) {
        requirePrefs()?.edit()?.putString(KEY_HISTORY, ManualIndexingCodec.encodeHistory(entries))?.apply()
    }

    fun addTargets(targets: List<IndexingTarget>) {
        if (targets.isEmpty()) return
        val next = IndexingQueue.add(_queue.value, targets)
        _queue.value = next
        persistQueue(next)
    }

    fun removeTarget(uri: String) {
        val next = IndexingQueue.remove(_queue.value, uri)
        _queue.value = next
        persistQueue(next)
    }

    fun clearQueue() {
        _queue.value = emptyList()
        persistQueue(emptyList())
    }

    fun setProfile(profile: IndexingProfile) {
        _profile.value = profile
        requirePrefs()?.edit()?.putString(KEY_PROFILE, profile.id)?.apply()
        if (_run.value.status == IndexingRunStatus.IDLE) {
            _run.value = _run.value.copy(profile = profile)
        }
    }

    /** Creates a new run state before the worker is enqueued. */
    fun prepareRun(
        runId: Long,
        profile: IndexingProfile,
        targets: List<IndexingTarget>,
        discoveredHint: Int = 0
    ): IndexingRunState {
        val state = IndexingRunState(
            runId = runId,
            profile = profile,
            status = IndexingRunStatus.PREPARING,
            stage = IndexingStage.RESOLVING,
            discovered = discoveredHint.coerceAtLeast(0),
            pendingTargets = targets,
            startedAtMs = System.currentTimeMillis()
        )
        _run.value = state
        persistRun(state)
        return state
    }

    fun bindRun(runId: Long) {
        val current = _run.value
        if (current.runId != runId) {
            val stored = requirePrefs()?.getString(KEY_RUN, null)
            ManualIndexingCodec.decodeRun(stored)?.takeIf { it.runId == runId }?.let { _run.value = it }
        }
    }

    fun updateRun(runId: Long, transform: (IndexingRunState) -> IndexingRunState) {
        synchronized(this) {
            val current = _run.value
            if (current.runId != runId) return
            val next = transform(current)
            _run.value = next
            persistRun(next)
        }
    }

    fun markPaused(runId: Long, remainingTargets: List<IndexingTarget>) {
        updateRun(runId) { state ->
            if (!state.isActive) state
            else state.copy(
                status = IndexingRunStatus.PAUSED,
                stage = IndexingStage.IDLE,
                currentFile = "",
                pendingTargets = remainingTargets,
                interrupted = false
            )
        }
    }

    fun markCancelled(runId: Long) {
        updateRun(runId) { state ->
            if (!state.isActive) state
            else state.copy(
                status = IndexingRunStatus.CANCELLED,
                stage = IndexingStage.IDLE,
                currentFile = "",
                finishedAtMs = System.currentTimeMillis()
            )
        }
        recordFinishedHistory(runId)
    }

    fun markInterruptedIfActive(runId: Long, remainingTargets: List<IndexingTarget>) {
        updateRun(runId) { state ->
            if (!state.isActive) state
            else state.copy(
                status = IndexingRunStatus.PAUSED,
                stage = IndexingStage.IDLE,
                currentFile = "",
                pendingTargets = remainingTargets,
                interrupted = true
            )
        }
    }

    fun finishRun(runId: Long) {
        updateRun(runId) { state ->
            val status = if (state.failed > 0) IndexingRunStatus.COMPLETED_WITH_ERRORS else IndexingRunStatus.COMPLETED
            state.copy(
                status = status,
                stage = IndexingStage.DONE,
                currentFile = "",
                currentFolder = "",
                pendingTargets = emptyList(),
                finishedAtMs = state.finishedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
            )
        }
        recordFinishedHistory(runId)
    }

    fun failRun(runId: Long, reason: String) {
        updateRun(runId) { state ->
            if (state.status == IndexingRunStatus.CANCELLED || state.status == IndexingRunStatus.PAUSED) state
            else state.copy(
                status = IndexingRunStatus.FAILED,
                stage = IndexingStage.IDLE,
                currentFile = "",
                failed = state.failed + 1,
                failures = if (state.failures.size < MAX_FAILURES) {
                    state.failures + IndexingFailure(target = "", path = null, reason = reason, stage = "FINALIZE")
                } else state.failures,
                finishedAtMs = System.currentTimeMillis()
            )
        }
        recordFinishedHistory(runId)
    }

    private fun recordFinishedHistory(runId: Long) {
        val state = _run.value
        if (state.runId != runId) return
        if (state.status != IndexingRunStatus.COMPLETED &&
            state.status != IndexingRunStatus.COMPLETED_WITH_ERRORS &&
            state.status != IndexingRunStatus.CANCELLED &&
            state.status != IndexingRunStatus.FAILED
        ) return
        val entry = IndexingHistoryEntry(
            runId = state.runId,
            profile = state.profile,
            status = state.status,
            discovered = state.discovered,
            succeeded = state.succeeded,
            skipped = state.skipped,
            failed = state.failed,
            startedAtMs = state.startedAtMs,
            finishedAtMs = state.finishedAtMs
        )
        val next = (listOf(entry) + _history.value.filterNot { it.runId == runId }).take(MAX_HISTORY)
        _history.value = next
        persistHistory(next)
    }

    fun clearHistory() {
        _history.value = emptyList()
        persistHistory(emptyList())
    }

    /** Clears the finished run card, keeping the queue and history. */
    fun dismissRun() {
        val current = _run.value
        if (current.isActive) return
        val next = IndexingRunState(profile = _profile.value)
        _run.value = next
        persistRun(next)
    }
}
