package com.inferno.gallery.data.indexing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IndexingModelsTest {

    private fun file(name: String) = IndexingTarget(
        uri = "content://media/external/images/media/$name",
        displayName = name,
        kind = IndexingTargetKind.FILE,
        addedAtMs = 100L
    )

    private fun folder(name: String) = IndexingTarget(
        uri = "content://com.android.externalstorage.documents/tree/primary%3A$name",
        displayName = name,
        kind = IndexingTargetKind.FOLDER,
        addedAtMs = 200L
    )

    @Test
    fun individualFileSelectionIsStored() {
        val queue = IndexingQueue.add(emptyList(), listOf(file("photo1.jpg")))
        assertEquals(1, queue.size)
        assertEquals(IndexingTargetKind.FILE, queue.first().kind)
        assertEquals("photo1.jpg", queue.first().displayName)
    }

    @Test
    fun multipleFilesAndFoldersAreQueued() {
        val queue = IndexingQueue.add(
            emptyList(),
            listOf(file("a.jpg"), file("b.png"), folder("Camera"), folder("Downloads"))
        )
        assertEquals(4, queue.size)
        assertEquals(2, queue.count { it.kind == IndexingTargetKind.FOLDER })
        assertEquals(2, queue.count { it.kind == IndexingTargetKind.FILE })
    }

    @Test
    fun duplicateSelectionsAreIgnored() {
        val once = IndexingQueue.add(emptyList(), listOf(file("dup.jpg"), folder("Camera")))
        val twice = IndexingQueue.add(once, listOf(file("dup.jpg"), file("dup.jpg"), folder("Camera")))
        assertEquals(2, twice.size)
        assertTrue(IndexingQueue.contains(twice, "content://media/external/images/media/dup.jpg"))
    }

    @Test
    fun trailingSlashDuplicateIsIgnored() {
        val queue = IndexingQueue.add(
            listOf(folder("Trip")),
            listOf(folder("Trip").copy(uri = "content://com.android.externalstorage.documents/tree/primary%3ATrip/"))
        )
        assertEquals(1, queue.size)
    }

    @Test
    fun removeAndClearQueue() {
        val queue = IndexingQueue.add(emptyList(), listOf(file("a.jpg"), file("b.jpg")))
        val removed = IndexingQueue.remove(queue, "content://media/external/images/media/a.jpg")
        assertEquals(1, removed.size)
        assertEquals("b.jpg", removed.first().displayName)
        assertTrue(IndexingQueue.remove(removed, removed.first().uri).isEmpty())
    }

    @Test
    fun largeQueueIsDeduplicatedAndBounded() {
        val many = (0 until 1000).map { file("image_$it.jpg") }
        val first = IndexingQueue.add(emptyList(), many)
        assertEquals(1000, first.size)
        val again = IndexingQueue.add(first, many)
        assertEquals(1000, again.size)

        val overLimit = (0 until IndexingQueue.MAX_TARGETS + 50).map { file("x_$it.jpg") }
        val bounded = IndexingQueue.add(emptyList(), overLimit)
        assertEquals(IndexingQueue.MAX_TARGETS, bounded.size)
    }

    @Test
    fun profilesControlRealProcessingFlags() {
        assertFalse(IndexingProfile.FAST.config.extractExifMetadata)
        assertFalse(IndexingProfile.FAST.config.enqueueAiWorkers)
        assertTrue(IndexingProfile.STANDARD.config.extractExifMetadata)
        assertFalse(IndexingProfile.STANDARD.config.enqueueAiWorkers)
        assertTrue(IndexingProfile.THOROUGH.config.extractExifMetadata)
        assertTrue(IndexingProfile.THOROUGH.config.enqueueAiWorkers)
        assertTrue(IndexingProfile.THOROUGH.config.enqueueReverseGeocode)
        assertEquals(IndexingProfile.STANDARD, IndexingProfile.fromId("unknown"))
        assertEquals(IndexingProfile.FAST, IndexingProfile.fromId(" FAST "))
    }

    @Test
    fun progressCountersAndPercentageAreConsistent() {
        val start = IndexingRunState(runId = 1, status = IndexingRunStatus.RUNNING, discovered = 10)
        val afterSuccess = start.recordOutcome(TargetOutcome.SUCCESS)
        val afterSkip = afterSuccess.recordOutcome(TargetOutcome.SKIPPED)
        val afterFail = afterSkip.recordOutcome(
            TargetOutcome.FAILED,
            IndexingFailure(target = "a.jpg", path = "/a.jpg", reason = "Permission denied")
        )
        assertEquals(3, afterFail.processed)
        assertEquals(1, afterFail.succeeded)
        assertEquals(1, afterFail.skipped)
        assertEquals(1, afterFail.failed)
        assertEquals(7, afterFail.remaining)
        assertEquals(30, afterFail.percent)
        assertEquals(1, afterFail.failures.size)
        assertEquals("Permission denied", afterFail.failures.first().reason)
    }

    @Test
    fun failuresAreCappedButFailureCountKeepsGrowing() {
        var state = IndexingRunState(runId = 1, status = IndexingRunStatus.RUNNING, discovered = 600)
        repeat(550) { index ->
            state = state.recordOutcome(
                TargetOutcome.FAILED,
                IndexingFailure(target = "f$index.jpg", path = "/f$index.jpg", reason = "bad")
            )
        }
        assertEquals(550, state.failed)
        assertEquals(MAX_FAILURES, state.failures.size)
        assertEquals(550, state.processed)
    }

    @Test
    fun completedRunAlwaysShowsFullPercentage() {
        val state = IndexingRunState(
            status = IndexingRunStatus.COMPLETED_WITH_ERRORS,
            discovered = 0,
            processed = 0
        )
        assertEquals(100, state.percent)
    }

    @Test
    fun pausedRunKeepsRemainingTargetsForResume() {
        val targets = listOf(folder("Camera"), file("extra.jpg"))
        val paused = IndexingRunState(
            runId = 5,
            status = IndexingRunStatus.PAUSED,
            discovered = 4,
            processed = 2,
            pendingTargets = targets
        )
        assertTrue(paused.canResume)
        assertFalse(paused.isActive)
        assertEquals(2, paused.remaining)
    }

    @Test
    fun retryPlanExtractsPathsAndQueuedFolderTargets() {
        val queue = listOf(folder("Camera"), file("a.jpg"))
        val failures = listOf(
            IndexingFailure(target = "/storage/a.jpg", path = "/storage/a.jpg", reason = "Permission denied"),
            IndexingFailure(target = "Camera", path = null, reason = "Permission denied. Select this folder again."),
            IndexingFailure(target = "/storage/a.jpg", path = "/storage/a.jpg", reason = "Duplicate failure")
        )
        val plan = IndexingFailurePlanner.plan(failures, queue)
        assertEquals(listOf("/storage/a.jpg"), plan.paths)
        assertEquals(1, plan.targets.size)
        assertEquals("Camera", plan.targets.first().displayName)
        assertFalse(IndexingFailurePlanner.isEmpty(plan))
        assertTrue(IndexingFailurePlanner.isEmpty(IndexingFailurePlanner.plan(emptyList(), queue)))
    }

    @Test
    fun interruptedRunningWorkIsRecoveredAsPaused() {
        val running = IndexingRunState(
            runId = 7,
            status = IndexingRunStatus.RUNNING,
            stage = IndexingStage.INDEXING,
            currentFile = "half.jpg",
            pendingTargets = listOf(folder("Camera"))
        )
        val recovered = IndexingRunRecovery.recover(running)
        assertNotNull(recovered)
        assertEquals(IndexingRunStatus.PAUSED, recovered!!.status)
        assertEquals(IndexingStage.IDLE, recovered.stage)
        assertTrue(recovered.interrupted)
        assertEquals("", recovered.currentFile)
        assertTrue(recovered.canResume)

        val completed = running.copy(status = IndexingRunStatus.COMPLETED)
        assertEquals(completed, IndexingRunRecovery.recover(completed))
        assertNull(IndexingRunRecovery.recover(null))
    }

    @Test
    fun codecRoundTripsQueueRunAndHistory() {
        val targets = listOf(file("café 東京.jpg"), folder("Camera"))
        val encodedTargets = ManualIndexingCodec.encodeTargets(targets)
        assertEquals(targets.map { it.uri }, ManualIndexingCodec.decodeTargets(encodedTargets).map { it.uri })

        val state = IndexingRunState(
            runId = 42,
            profile = IndexingProfile.THOROUGH,
            status = IndexingRunStatus.PAUSED,
            stage = IndexingStage.INDEXING,
            currentFolder = "Camera",
            currentFile = "photo.jpg",
            discovered = 20,
            processed = 5,
            succeeded = 3,
            skipped = 1,
            failed = 1,
            failures = listOf(IndexingFailure("photo.jpg", "/photo.jpg", "Permission denied", "INDEX")),
            pendingTargets = targets,
            interrupted = true,
            startedAtMs = 1000L,
            finishedAtMs = 0L
        )
        val decoded = ManualIndexingCodec.decodeRun(ManualIndexingCodec.encodeRun(state))
        assertEquals(state, decoded)

        val history = listOf(
            IndexingHistoryEntry(
                runId = 1,
                profile = IndexingProfile.FAST,
                status = IndexingRunStatus.COMPLETED,
                discovered = 3,
                succeeded = 2,
                skipped = 1,
                failed = 0,
                startedAtMs = 10L,
                finishedAtMs = 20L
            )
        )
        assertEquals(history, ManualIndexingCodec.decodeHistory(ManualIndexingCodec.encodeHistory(history)))
    }

    @Test
    fun malformedStoredStateIsIgnoredSafely() {
        assertTrue(ManualIndexingCodec.decodeTargets("not json").isEmpty())
        assertNull(ManualIndexingCodec.decodeRun("{broken"))
        assertTrue(ManualIndexingCodec.decodeHistory("[]").isEmpty())
        assertTrue(ManualIndexingCodec.decodeFailures("null").isEmpty())
    }

    @Test
    fun duplicateIndexingIsPreventedByPolicy() {
        val existing = ExistingIndexFingerprint(
            id = 10,
            filePath = "/storage/DCIM/photo.jpg",
            uriString = "content://media/external/images/media/10",
            dateModified = 5000L,
            size = 12345L,
            latitude = 1.0,
            longitude = 2.0
        )
        assertEquals(
            TargetedIndexAction.SKIP,
            TargetedIndexPolicy.decide(
                existing, 10, "/storage/DCIM/photo.jpg", "content://media/external/images/media/10",
                5000L, 12345L, readExifMetadata = true, latitude = 1.0, longitude = 2.0
            )
        )
        assertTrue(
            TargetedIndexPolicy.decide(
                null, 10, "/storage/DCIM/photo.jpg", "content://media/external/images/media/10",
                5000L, 12345L, readExifMetadata = true, latitude = null, longitude = null
            ) == TargetedIndexAction.INSERT
        )
    }

    @Test
    fun changedFilesAreReindexed() {
        val existing = ExistingIndexFingerprint(
            id = 10,
            filePath = "/storage/DCIM/photo.jpg",
            uriString = "content://media/external/images/media/10",
            dateModified = 5000L,
            size = 12345L,
            latitude = null,
            longitude = null
        )
        // Modified timestamp changed.
        assertEquals(
            TargetedIndexAction.UPDATE,
            TargetedIndexPolicy.decide(
                existing, 10, "/storage/DCIM/photo.jpg", "content://media/external/images/media/10",
                6000L, 12345L, readExifMetadata = false, latitude = null, longitude = null
            )
        )
        // File size changed.
        assertEquals(
            TargetedIndexAction.UPDATE,
            TargetedIndexPolicy.decide(
                existing, 10, "/storage/DCIM/photo.jpg", "content://media/external/images/media/10",
                5000L, 99999L, readExifMetadata = false, latitude = null, longitude = null
            )
        )
    }

    @Test
    fun standardProfileFillsMissingGpsWhileFastProfileSkipsIt() {
        val existingWithoutGps = ExistingIndexFingerprint(
            id = 10,
            filePath = "/storage/DCIM/photo.jpg",
            uriString = "content://media/external/images/media/10",
            dateModified = 5000L,
            size = 12345L,
            latitude = null,
            longitude = null
        )
        assertEquals(
            TargetedIndexAction.UPDATE,
            TargetedIndexPolicy.decide(
                existingWithoutGps, 10, "/storage/DCIM/photo.jpg", "content://media/external/images/media/10",
                5000L, 12345L, readExifMetadata = true, latitude = 48.85, longitude = 2.29
            )
        )
        assertEquals(
            TargetedIndexAction.SKIP,
            TargetedIndexPolicy.decide(
                existingWithoutGps, 10, "/storage/DCIM/photo.jpg", "content://media/external/images/media/10",
                5000L, 12345L, readExifMetadata = false, latitude = 48.85, longitude = 2.29
            )
        )
    }

    @Test
    fun movedOrRenamedFileUpdatesExistingRow() {
        val existing = ExistingIndexFingerprint(
            id = 10,
            filePath = "/storage/DCIM/old.jpg",
            uriString = "content://media/external/images/media/10",
            dateModified = 5000L,
            size = 12345L,
            latitude = null,
            longitude = null
        )
        assertEquals(
            TargetedIndexAction.UPDATE,
            TargetedIndexPolicy.decide(
                existing, 10, "/storage/DCIM/new.jpg", "content://media/external/images/media/10",
                5000L, 12345L, readExifMetadata = false, latitude = null, longitude = null
            )
        )
    }

    @Test
    fun cancelledAndPausedStatesAreNotRetryableOnTheirOwn() {
        val one = file("a.jpg")
        val cancelled = IndexingRunState(runId = 9, status = IndexingRunStatus.CANCELLED, pendingTargets = listOf(one))
        assertFalse(cancelled.isActive)
        assertFalse(cancelled.canResume)

        val paused = IndexingRunState(runId = 9, status = IndexingRunStatus.PAUSED, pendingTargets = listOf(one))
        assertTrue(paused.canResume)

        // A failed run keeps its pending targets so the user can retry manually.
        val failed = IndexingRunState(
            runId = 9,
            status = IndexingRunStatus.FAILED,
            pendingTargets = listOf(one),
            failed = 1
        )
        assertFalse(failed.isActive)
        assertTrue(failed.pendingTargets.isNotEmpty())
    }

    @Test
    fun failurePlannerReturnsNothingWhenThereIsNothingToRetry() {
        val one = file("a.jpg")
        assertTrue(IndexingFailurePlanner.isEmpty(IndexingFailurePlanner.plan(emptyList(), listOf(one))))
        val plan = IndexingFailurePlanner.plan(
            listOf(IndexingFailure(target = "gone", path = null, reason = "revoked permission")),
            emptyList()
        )
        assertTrue(plan.targets.isEmpty())
        assertTrue(plan.paths.isEmpty())
        assertTrue(IndexingFailurePlanner.isEmpty(plan))
    }
}
