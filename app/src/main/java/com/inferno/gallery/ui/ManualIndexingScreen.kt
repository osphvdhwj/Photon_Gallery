package com.inferno.gallery.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.inferno.gallery.data.IndexingProgressManager
import com.inferno.gallery.workers.FaceIndexWorker
import com.inferno.gallery.workers.OcrIndexWorker
import com.inferno.gallery.workers.SmartSearchIndexWorker
import com.inferno.gallery.R
import com.inferno.gallery.data.indexing.IndexingHistoryEntry
import com.inferno.gallery.data.indexing.IndexingProfile
import com.inferno.gallery.data.indexing.IndexingRunState
import com.inferno.gallery.data.indexing.IndexingRunStatus
import com.inferno.gallery.data.indexing.IndexingStage
import com.inferno.gallery.data.indexing.IndexingTarget
import com.inferno.gallery.data.indexing.IndexingTargetKind
import com.inferno.gallery.data.indexing.IndexingTargetResolver
import com.inferno.gallery.data.indexing.ManualIndexingManager
import com.inferno.gallery.workers.ManualIndexingRequests
import java.text.DateFormat
import java.util.Date

@Composable
fun ManualIndexingScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    ManualIndexingManager.initialize(context)
    val queue by ManualIndexingManager.queue.collectAsState()
    val profile by ManualIndexingManager.profile.collectAsState()
    val run by ManualIndexingManager.run.collectAsState()
    val history by ManualIndexingManager.history.collectAsState()
    var selectedFailureIndices by remember { mutableStateOf(setOf<Int>()) }
    var indexObjects by remember { mutableStateOf(true) }
    var indexFaces by remember { mutableStateOf(true) }
    var indexText by remember { mutableStateOf(true) }
    var showTargetedScan by remember(run.status) { mutableStateOf(run.status != IndexingRunStatus.IDLE) }
    val objectProgress by IndexingProgressManager.clipProgress.collectAsState()
    val faceProgress by IndexingProgressManager.faceProgress.collectAsState()
    val textProgress by IndexingProgressManager.ocrProgress.collectAsState()

    val persistTargets: (List<Uri>, IndexingTargetKind) -> Unit = { uris, kind ->
        val now = System.currentTimeMillis()
        val targets = uris.mapIndexed { index, uri ->
            IndexingTargetResolver.persistReadPermission(context, uri)
            IndexingTarget(
                uri = uri.toString(),
                displayName = IndexingTargetResolver.displayName(context, uri, kind),
                kind = kind,
                addedAtMs = now + index
            )
        }
        val before = ManualIndexingManager.queue.value.size
        ManualIndexingManager.addTargets(targets)
        val added = ManualIndexingManager.queue.value.size - before
        if (targets.isNotEmpty() && added == 0) {
            Toast.makeText(context, R.string.manual_indexing_duplicate, Toast.LENGTH_SHORT).show()
        }
    }

    val pickFiles = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) persistTargets(uris, IndexingTargetKind.FILE)
    }
    val pickFolder = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) persistTargets(listOf(uri), IndexingTargetKind.FOLDER)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 32.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = ImageVector.vectorResource(R.drawable.ic_ms_arrow_back),
                    contentDescription = stringResource(R.string.cd_back)
                )
            }
            Column(modifier = Modifier.padding(start = 4.dp)) {
                Text(
                    text = stringResource(R.string.manual_indexing_screen_title),
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = stringResource(R.string.manual_indexing_screen_sub),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SectionCard(stringResource(R.string.manual_indexing_ai_title)) {
                Text(
                    text = stringResource(R.string.manual_indexing_ai_sub),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ManualAiCategoryRow(
                    title = stringResource(R.string.manual_indexing_objects),
                    subtitle = stringResource(R.string.manual_indexing_objects_sub),
                    checked = indexObjects,
                    onCheckedChange = { indexObjects = it },
                    progress = objectProgress.progress,
                    total = objectProgress.total,
                    isRunning = objectProgress.isIndexing
                )
                ManualAiCategoryRow(
                    title = stringResource(R.string.setting_face_clustering),
                    subtitle = stringResource(R.string.setting_face_clustering_desc),
                    checked = indexFaces,
                    onCheckedChange = { indexFaces = it },
                    progress = faceProgress.progress,
                    total = faceProgress.total,
                    isRunning = faceProgress.isIndexing
                )
                ManualAiCategoryRow(
                    title = stringResource(R.string.setting_ocr_search),
                    subtitle = stringResource(R.string.setting_ocr_search_desc),
                    checked = indexText,
                    onCheckedChange = { indexText = it },
                    progress = textProgress.progress,
                    total = textProgress.total,
                    isRunning = textProgress.isIndexing
                )
                Button(
                    onClick = {
                        val workManager = WorkManager.getInstance(context)
                        if (indexObjects) workManager.enqueueUniqueWork(
                            "SmartSearchIndexWorker", ExistingWorkPolicy.KEEP,
                            OneTimeWorkRequestBuilder<SmartSearchIndexWorker>().build()
                        )
                        if (indexFaces) workManager.enqueueUniqueWork(
                            "FaceIndexWorker", ExistingWorkPolicy.KEEP,
                            OneTimeWorkRequestBuilder<FaceIndexWorker>().build()
                        )
                        if (indexText) workManager.enqueueUniqueWork(
                            "OcrIndexWorker", ExistingWorkPolicy.KEEP,
                            OneTimeWorkRequestBuilder<OcrIndexWorker>().build()
                        )
                        Toast.makeText(context, R.string.manual_indexing_ai_queued, Toast.LENGTH_SHORT).show()
                    },
                    enabled = indexObjects || indexFaces || indexText,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.manual_indexing_start_ai)) }
            }
            TextButton(
                onClick = { showTargetedScan = !showTargetedScan },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(if (showTargetedScan) R.string.manual_indexing_targeted_hide else R.string.manual_indexing_targeted_show))
            }
            if (showTargetedScan) {
            // ── Profile selector ─────────────────────────────────────────
            SectionCard(stringResource(R.string.manual_indexing_profile_title)) {
                IndexingProfile.entries.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !run.isActive) {
                                ManualIndexingManager.setProfile(option)
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = profile == option,
                            onClick = { ManualIndexingManager.setProfile(option) },
                            enabled = !run.isActive
                        )
                        Column(modifier = Modifier.padding(start = 4.dp)) {
                            Text(
                                text = stringResource(option.titleRes()),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(option.subtitleRes()),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // ── Selection queue ──────────────────────────────────────────
            SectionCard(stringResource(R.string.manual_indexing_selection_title)) {
                Text(
                    text = stringResource(R.string.manual_indexing_selection_sub),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = { pickFiles.launch(arrayOf("image/*", "video/*")) },
                        enabled = !run.isActive,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = ImageVector.vectorResource(R.drawable.ic_ms_add),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.manual_indexing_add_files))
                    }
                    FilledTonalButton(
                        onClick = { pickFolder.launch(null) },
                        enabled = !run.isActive,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = ImageVector.vectorResource(R.drawable.ic_ms_folder),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.manual_indexing_add_folder))
                    }
                }
                if (queue.isEmpty()) {
                    Text(
                        text = stringResource(R.string.manual_indexing_queue_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                } else {
                    Text(
                        text = stringResource(R.string.manual_indexing_queue_count, queue.size),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    queue.forEach { target ->
                        QueueTargetRow(
                            target = target,
                            enabled = !run.isActive,
                            onRemove = { ManualIndexingManager.removeTarget(target.uri) }
                        )
                    }
                    TextButton(
                        onClick = { ManualIndexingManager.clearQueue() },
                        enabled = !run.isActive
                    ) {
                        Text(stringResource(R.string.manual_indexing_clear_queue))
                    }
                }
                Text(
                    text = stringResource(R.string.manual_indexing_permission_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = {
                        if (queue.isNotEmpty()) {
                            ManualIndexingRequests.enqueue(
                                context = context,
                                runId = System.nanoTime(),
                                profile = profile,
                                targets = queue
                            )
                            Toast.makeText(context, R.string.manual_indexing_started, Toast.LENGTH_SHORT).show()
                        }
                    },
                    enabled = queue.isNotEmpty() && !run.isActive,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(R.drawable.ic_ms_play_arrow),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.manual_indexing_start))
                }
            }

            // ── Live progress ────────────────────────────────────────────
            if (run.status != IndexingRunStatus.IDLE) {
                RunProgressCard(
                    run = run,
                    selectedFailureIndices = selectedFailureIndices,
                    onToggleFailure = { index ->
                        selectedFailureIndices = if (index in selectedFailureIndices) {
                            selectedFailureIndices - index
                        } else {
                            selectedFailureIndices + index
                        }
                    },
                    onPause = {
                        ManualIndexingRequests.pause(context)
                        Toast.makeText(context, R.string.manual_indexing_paused_toast, Toast.LENGTH_SHORT).show()
                    },
                    onResume = {
                        if (ManualIndexingRequests.resume(context)) {
                            Toast.makeText(context, R.string.manual_indexing_resumed, Toast.LENGTH_SHORT).show()
                        }
                    },
                    onCancel = {
                        ManualIndexingRequests.cancel(context)
                        Toast.makeText(context, R.string.manual_indexing_cancelled, Toast.LENGTH_SHORT).show()
                    },
                    onRetry = { failures, paths, targets ->
                        if (failures.isEmpty()) {
                            Toast.makeText(context, R.string.manual_indexing_retry_nothing, Toast.LENGTH_SHORT).show()
                        } else {
                            ManualIndexingRequests.enqueue(
                                context = context,
                                runId = System.nanoTime(),
                                profile = profile,
                                targets = targets,
                                retryPaths = paths
                            )
                            selectedFailureIndices = emptySet()
                            Toast.makeText(context, R.string.manual_indexing_retry_started, Toast.LENGTH_SHORT).show()
                        }
                    },
                    onRetrySingle = { index ->
                        val failure = run.failures.getOrNull(index) ?: return@RunProgressCard
                        val retryTargets = if (failure.path == null) {
                            queue.filter { it.displayName == failure.target }
                        } else emptyList()
                        ManualIndexingRequests.enqueue(
                            context = context,
                            runId = System.nanoTime(),
                            profile = profile,
                            targets = retryTargets,
                            retryPaths = listOfNotNull(failure.path)
                        )
                        selectedFailureIndices = emptySet()
                        Toast.makeText(context, R.string.manual_indexing_retry_started, Toast.LENGTH_SHORT).show()
                    }
                )
            }

            // ── History ──────────────────────────────────────────────────
            SectionCard(stringResource(R.string.manual_indexing_history_title)) {
                if (history.isEmpty()) {
                    Text(
                        text = stringResource(R.string.manual_indexing_history_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    history.forEach { entry ->
                        HistoryRow(entry)
                    }
                    TextButton(onClick = { ManualIndexingManager.clearHistory() }) {
                        Text(stringResource(R.string.manual_indexing_clear_history))
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
            content()
        }
    }
}

@Composable
private fun QueueTargetRow(
    target: IndexingTarget,
    enabled: Boolean,
    onRemove: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = ImageVector.vectorResource(
                if (target.isFolder) R.drawable.ic_ms_folder else R.drawable.ic_ms_image
            ),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp)
        ) {
            Text(
                text = target.displayName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = stringResource(
                    if (target.isFolder) R.string.manual_indexing_kind_folder else R.string.manual_indexing_kind_file
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        IconButton(onClick = onRemove, enabled = enabled) {
            Icon(
                imageVector = ImageVector.vectorResource(R.drawable.ic_ms_close),
                contentDescription = stringResource(R.string.manual_indexing_remove),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun RunProgressCard(
    run: IndexingRunState,
    selectedFailureIndices: Set<Int>,
    onToggleFailure: (Int) -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRetry: (List<com.inferno.gallery.data.indexing.IndexingFailure>, List<String>, List<IndexingTarget>) -> Unit,
    onRetrySingle: (Int) -> Unit
) {
    val context = LocalContext.current
    val queue by ManualIndexingManager.queue.collectAsState()
    SectionCard(stringResource(R.string.manual_indexing_progress_title)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (run.isActive) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = stringResource(run.status.labelRes()),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = if (run.status == IndexingRunStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.weight(1f))
            if (run.discovered > 0) {
                Text(
                    text = stringResource(R.string.manual_indexing_percent, run.percent),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        if (run.discovered > 0) {
            LinearProgressIndicator(
                progress = { run.percent / 100f },
                modifier = Modifier.fillMaxWidth()
            )
        } else if (run.isActive) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Text(
            text = stringResource(R.string.manual_indexing_stage, stringResource(run.stage.labelRes())),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (run.currentFolder.isNotBlank()) {
            Text(
                text = stringResource(R.string.manual_indexing_current_folder, run.currentFolder),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (run.currentFile.isNotBlank()) {
            Text(
                text = stringResource(R.string.manual_indexing_current_file, run.currentFile),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (run.status == IndexingRunStatus.PAUSED) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(
                        if (run.interrupted) R.string.manual_indexing_interrupted else R.string.manual_indexing_paused
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCell(stringResource(R.string.manual_indexing_discovered), run.discovered.toString(), Modifier.weight(1f))
                MetricCell(stringResource(R.string.manual_indexing_processed), run.processed.toString(), Modifier.weight(1f))
                MetricCell(stringResource(R.string.manual_indexing_remaining), run.remaining.toString(), Modifier.weight(1f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricCell(stringResource(R.string.manual_indexing_succeeded), run.succeeded.toString(), Modifier.weight(1f))
                MetricCell(stringResource(R.string.manual_indexing_skipped), run.skipped.toString(), Modifier.weight(1f))
                MetricCell(
                    stringResource(R.string.manual_indexing_failed),
                    run.failed.toString(),
                    Modifier.weight(1f),
                    highlight = run.failed > 0
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when {
                run.isActive -> {
                    OutlinedButton(onClick = onPause, modifier = Modifier.weight(1f)) {
                        Icon(
                            imageVector = ImageVector.vectorResource(R.drawable.ic_ms_pause),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.manual_indexing_pause))
                    }
                    OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) {
                        Icon(
                            imageVector = ImageVector.vectorResource(R.drawable.ic_ms_close),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.manual_indexing_cancel))
                    }
                }
                run.status == IndexingRunStatus.PAUSED && run.pendingTargets.isNotEmpty() -> {
                    Button(onClick = onResume, modifier = Modifier.weight(1f)) {
                        Icon(
                            imageVector = ImageVector.vectorResource(R.drawable.ic_ms_play_arrow),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.manual_indexing_resume))
                    }
                    OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.manual_indexing_cancel))
                    }
                }
            }
        }

        if (run.failures.isNotEmpty()) {
            Text(
                text = stringResource(R.string.manual_indexing_failures_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp)
            )
            run.failures.forEachIndexed { index, failure ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleFailure(index) }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Checkbox(
                        checked = index in selectedFailureIndices,
                        onCheckedChange = { onToggleFailure(index) }
                    )
                    Column(modifier = Modifier.padding(start = 4.dp, top = 10.dp).weight(1f)) {
                        Text(
                            text = failure.path ?: failure.target.substringAfterLast('/').ifBlank { failure.target },
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = failure.reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    TextButton(onClick = { onRetrySingle(index) }) {
                        Text(stringResource(R.string.manual_indexing_retry))
                    }
                }
            }
            val selectedFailures = run.failures.filterIndexed { index, _ -> index in selectedFailureIndices }
            val selectedPaths = selectedFailures.mapNotNull { it.path }.distinct()
            val queueSnapshot = queue
            val selectedTargets = selectedFailures
                .filter { it.path == null }
                .mapNotNull { failure -> queueSnapshot.firstOrNull { it.displayName == failure.target } }
                .distinctBy { it.uri }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onRetry(selectedFailures, selectedPaths, selectedTargets) },
                    enabled = selectedFailures.isNotEmpty(),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.manual_indexing_retry_selected, selectedFailures.size))
                }
                OutlinedButton(
                    onClick = {
                        val allPaths = run.failures.mapNotNull { it.path }.distinct()
                        val allTargets = run.failures.filter { it.path == null }
                            .mapNotNull { failure -> queueSnapshot.firstOrNull { it.displayName == failure.target } }
                            .distinctBy { it.uri }
                        onRetry(run.failures, allPaths, allTargets)
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.manual_indexing_retry_failed))
                }
            }
        }
        if (run.isActive) {
            // Keep a toast-free, accessible hint that pausing is safe because indexing is idempotent.
            Text(
                text = stringResource(R.string.manual_indexing_pause_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.size(1.dp))
    }
}

@Composable
private fun MetricCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    highlight: Boolean = false
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = if (highlight) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun HistoryRow(entry: IndexingHistoryEntry) {
    val date = remember(entry.finishedAtMs) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(entry.finishedAtMs))
    }
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(
            text = stringResource(
                R.string.manual_indexing_history_line,
                date,
                stringResource(entry.profile.titleRes()),
                entry.succeeded,
                entry.skipped,
                entry.failed
            ),
            style = MaterialTheme.typography.bodySmall
        )
        Text(
            text = stringResource(entry.status.labelRes()),
            style = MaterialTheme.typography.labelSmall,
            color = if (entry.failed > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun IndexingProfile.titleRes(): Int = when (this) {
    IndexingProfile.FAST -> R.string.manual_indexing_profile_fast
    IndexingProfile.STANDARD -> R.string.manual_indexing_profile_standard
    IndexingProfile.THOROUGH -> R.string.manual_indexing_profile_thorough
}

private fun IndexingProfile.subtitleRes(): Int = when (this) {
    IndexingProfile.FAST -> R.string.manual_indexing_profile_fast_sub
    IndexingProfile.STANDARD -> R.string.manual_indexing_profile_standard_sub
    IndexingProfile.THOROUGH -> R.string.manual_indexing_profile_thorough_sub
}

private fun IndexingRunStatus.labelRes(): Int = when (this) {
    IndexingRunStatus.IDLE -> R.string.manual_indexing_stage_idle
    IndexingRunStatus.PREPARING -> R.string.indexing_status_queued
    IndexingRunStatus.RUNNING -> R.string.indexing_status_running
    IndexingRunStatus.PAUSED -> R.string.manual_indexing_paused_label
    IndexingRunStatus.COMPLETED -> R.string.indexing_status_completed
    IndexingRunStatus.COMPLETED_WITH_ERRORS -> R.string.manual_indexing_completed_with_errors
    IndexingRunStatus.CANCELLED -> R.string.indexing_status_cancelled
    IndexingRunStatus.FAILED -> R.string.indexing_status_failed
}

private fun IndexingStage.labelRes(): Int = when (this) {
    IndexingStage.IDLE -> R.string.manual_indexing_stage_idle
    IndexingStage.RESOLVING -> R.string.manual_indexing_stage_resolving
    IndexingStage.SCANNING -> R.string.manual_indexing_stage_scanning
    IndexingStage.INDEXING -> R.string.manual_indexing_stage_indexing
    IndexingStage.FINALIZING -> R.string.manual_indexing_stage_finalizing
    IndexingStage.AI -> R.string.manual_indexing_stage_ai
    IndexingStage.DONE -> R.string.manual_indexing_stage_done
}

@Composable
private fun ManualAiCategoryRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    progress: Int,
    total: Int,
    isRunning: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onCheckedChange(!checked) }.padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Column(modifier = Modifier.weight(1f).padding(start = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (isRunning || total > 0) {
                Text(
                    text = stringResource(if (isRunning) R.string.manual_indexing_ai_progress else R.string.manual_indexing_ai_last_progress, progress, total),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}
