package com.inferno.gallery.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.inferno.gallery.R
import com.inferno.gallery.data.SettingsRepository
import com.inferno.gallery.data.backup.BackupCategory
import com.inferno.gallery.data.backup.BackupFileInfo
import com.inferno.gallery.data.backup.BackupManager
import com.inferno.gallery.data.backup.DecodedBackup
import com.inferno.gallery.data.backup.RestoreMode
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.inferno.gallery.data.IndexingProgressManager
import com.inferno.gallery.workers.AutoBackupScheduler
import com.inferno.gallery.workers.FaceIndexWorker
import com.inferno.gallery.workers.MediaSyncWorker
import com.inferno.gallery.workers.SmartSearchIndexWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

@Composable
fun BackupRestoreScreen(
    onBack: () -> Unit,
    onOpenManualIndexing: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val uiLocale = LocalLocale.current.platformLocale
    val backupCreatingLabel = stringResource(R.string.backup_creating)
    val backupReadingLabel = stringResource(R.string.backup_reading)
    val backupRestoreFromFileLabel = stringResource(R.string.backup_restore_from_file)
    val backupRestoreTitleLabel = stringResource(R.string.backup_restore_title)
    val backupRestoringLabel = stringResource(R.string.backup_restoring)
    val backupRestoredWithSafetyFormat = stringResource(R.string.backup_restored_with_safety)
    val backupRestoredCountFormat = stringResource(R.string.backup_restored_count)
    val scope = rememberCoroutineScope()
    val repo = remember { SettingsRepository.getInstance(context) }
    val manager = remember { BackupManager.getInstance(context) }

    val autoEnabled by repo.backupAutoEnabledFlow.collectAsState(initial = false)
    val frequencyDays by repo.backupFrequencyDaysFlow.collectAsState(initial = 1)
    val keepLatest by repo.backupKeepLatestFlow.collectAsState(initial = 3)
    val maxAgeDays by repo.backupMaxAgeDaysFlow.collectAsState(initial = 30)
    val maxStorageMb by repo.backupMaxStorageMbFlow.collectAsState(initial = 50)
    val notificationsEnabled by repo.backupNotificationsEnabledFlow.collectAsState(initial = false)
    val savedCategories by repo.backupCategoriesFlow.collectAsState(initial = emptySet())

    val workManager = remember { WorkManager.getInstance(context) }
    val fullWork by workManager.getWorkInfosForUniqueWorkFlow("manual_full_media_sync").collectAsState(initial = emptyList())
    val quickWork by workManager.getWorkInfosForUniqueWorkFlow("manual_media_sync").collectAsState(initial = emptyList())
    val faceWork by workManager.getWorkInfosForUniqueWorkFlow("ManualFaceDetection").collectAsState(initial = emptyList())
    val smartWork by workManager.getWorkInfosForUniqueWorkFlow("SmartSearchIndexWorker").collectAsState(initial = emptyList())
    val ocrProgress by IndexingProgressManager.ocrProgress.collectAsState()
    val faceProgress by IndexingProgressManager.faceProgress.collectAsState()
    val clipProgress by IndexingProgressManager.clipProgress.collectAsState()
    val anyManualIndexingActive = fullWork.any { !it.state.isFinished } ||
        quickWork.any { !it.state.isFinished } ||
        faceWork.any { !it.state.isFinished } ||
        smartWork.any { !it.state.isFinished } ||
        ocrProgress.isIndexing || faceProgress.isIndexing || clipProgress.isIndexing

    var selectedCategories by remember { mutableStateOf(BackupCategory.ALL) }
    LaunchedEffect(savedCategories) {
        if (savedCategories.isNotEmpty()) {
            val parsed = savedCategories.mapNotNull { BackupCategory.fromId(it) }.toSet()
            if (parsed.isNotEmpty()) selectedCategories = parsed
        }
    }

    var backups by remember { mutableStateOf<List<BackupFileInfo>>(emptyList()) }
    var isBusy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }
    var pendingBackup by remember { mutableStateOf<DecodedBackup?>(null) }
    var pendingBackupName by remember { mutableStateOf("") }
    var pendingBackupFile by remember { mutableStateOf<File?>(null) }

    fun refreshBackups() {
        scope.launch {
            backups = withContext(Dispatchers.IO) { manager.listBackups() }
        }
    }
    LaunchedEffect(Unit) { refreshBackups() }

    fun persistCategories(categories: Set<BackupCategory>) {
        selectedCategories = categories
        scope.launch { repo.updateBackupCategories(categories.map { it.id }.toSet()) }
    }

    fun runBusy(label: String, block: suspend () -> Unit) {
        if (isBusy) return
        busyLabel = label
        isBusy = true
        scope.launch {
            try {
                block()
            } catch (e: Exception) {
                Toast.makeText(context, e.message ?: "Operation failed", Toast.LENGTH_LONG).show()
            } finally {
                isBusy = false
                busyLabel = ""
                refreshBackups()
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) {
            runBusy(backupCreatingLabel) {
                withContext(Dispatchers.IO) {
                    manager.writeBackupToUri(uri, selectedCategories)
                }
                Toast.makeText(context, R.string.backup_saved_success, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            runBusy(backupReadingLabel) {
                val decoded = withContext(Dispatchers.IO) { manager.readBackupFromUri(uri) }
                pendingBackup = decoded
                pendingBackupName = uri.lastPathSegment ?: backupRestoreFromFileLabel
                pendingBackupFile = null
            }
        }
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
            Text(
                text = stringResource(R.string.setting_backup_restore_title),
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.padding(start = 8.dp)
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (isBusy) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(busyLabel, style = MaterialTheme.typography.bodyMedium)
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }

            // ── Create backup ─────────────────────────────────────────────
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.backup_create_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = stringResource(R.string.backup_app_data_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TextButton(onClick = { persistCategories(BackupCategory.ALL) }) {
                            Text(stringResource(R.string.action_select_all))
                        }
                        TextButton(onClick = { persistCategories(emptySet()) }) {
                            Text(stringResource(R.string.backup_deselect_all))
                        }
                    }

                    BackupCategory.entries.forEach { category ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val next = if (category in selectedCategories) {
                                        selectedCategories - category
                                    } else {
                                        selectedCategories + category
                                    }
                                    persistCategories(next)
                                }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = category in selectedCategories,
                                onCheckedChange = { checked ->
                                    persistCategories(
                                        if (checked) selectedCategories + category else selectedCategories - category
                                    )
                                }
                            )
                            Column(modifier = Modifier.padding(start = 4.dp)) {
                                Text(
                                    text = stringResource(category.titleRes()),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = stringResource(category.subtitleRes()),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    val selectedCategoryNames = selectedCategories.sortedBy { it.id }.map { stringResource(it.titleRes()) }
                    Text(
                        text = stringResource(
                            R.string.backup_summary_categories,
                            selectedCategories.size,
                            selectedCategoryNames.joinToString(", ")
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                if (selectedCategories.isEmpty()) {
                                    Toast.makeText(context, R.string.backup_select_category, Toast.LENGTH_SHORT).show()
                                } else {
                                    exportLauncher.launch("photon_backup_${System.currentTimeMillis()}.json")
                                }
                            },
                            enabled = !isBusy,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.backup_save_file))
                        }
                        OutlinedButton(
                            onClick = {
                                if (selectedCategories.isEmpty()) {
                                    Toast.makeText(context, R.string.backup_select_category, Toast.LENGTH_SHORT).show()
                                    return@OutlinedButton
                                }
                                runBusy(backupCreatingLabel) {
                                    val file = withContext(Dispatchers.IO) {
                                        manager.createInternalBackup(selectedCategories)
                                    }
                                    withContext(Dispatchers.IO) {
                                        manager.enforceRetention(
                                            keepLatest = keepLatest,
                                            maxAgeDays = maxAgeDays,
                                            maxTotalBytes = maxStorageMb.toLong() * 1024L * 1024L,
                                            protectedFile = file
                                        )
                                    }
                                    Toast.makeText(context, R.string.backup_saved_success, Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = !isBusy,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.backup_save_device))
                        }
                    }
                }
            }

            // ── Automatic backup ──────────────────────────────────────────
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.backup_auto_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.backup_auto_enable), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                stringResource(R.string.backup_auto_enable_sub),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = autoEnabled,
                            onCheckedChange = { enabled ->
                                scope.launch {
                                    repo.updateBackupAutoEnabled(enabled)
                                    if (enabled) {
                                        AutoBackupScheduler.schedule(context, frequencyDays)
                                    } else {
                                        AutoBackupScheduler.cancel(context)
                                    }
                                }
                            }
                        )
                    }

                    BackupOptionRow(
                        label = stringResource(R.string.backup_auto_frequency),
                        options = listOf(1 to stringResource(R.string.backup_frequency_daily), 3 to stringResource(R.string.backup_frequency_3days), 7 to stringResource(R.string.backup_frequency_weekly), 30 to stringResource(R.string.backup_frequency_monthly)),
                        selected = frequencyDays,
                        onSelect = { value ->
                            scope.launch {
                                repo.updateBackupFrequencyDays(value)
                                if (autoEnabled) AutoBackupScheduler.schedule(context, value)
                            }
                        }
                    )
                    BackupOptionRow(
                        label = stringResource(R.string.backup_keep_latest),
                        options = listOf(3 to "3", 5 to "5", 10 to "10"),
                        selected = keepLatest,
                        onSelect = { value -> scope.launch { repo.updateBackupKeepLatest(value) } }
                    )
                    BackupOptionRow(
                        label = stringResource(R.string.backup_max_age),
                        options = listOf(7 to stringResource(R.string.backup_days_7), 30 to stringResource(R.string.backup_days_30), 90 to stringResource(R.string.backup_days_90), 0 to stringResource(R.string.backup_never)),
                        selected = maxAgeDays,
                        onSelect = { value -> scope.launch { repo.updateBackupMaxAgeDays(value) } }
                    )
                    BackupOptionRow(
                        label = stringResource(R.string.backup_max_storage),
                        options = listOf(20 to "20 MB", 50 to "50 MB", 100 to "100 MB", 250 to "250 MB"),
                        selected = maxStorageMb,
                        onSelect = { value -> scope.launch { repo.updateBackupMaxStorageMb(value) } }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.backup_notifications), style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = notificationsEnabled,
                            onCheckedChange = { enabled ->
                                scope.launch { repo.updateBackupNotificationsEnabled(enabled) }
                            }
                        )
                    }
                    Text(
                        text = stringResource(R.string.backup_retention_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // ── Restore from file ─────────────────────────────────────────
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.backup_restore_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = stringResource(R.string.backup_restore_from_file_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FilledTonalButton(
                        onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                        enabled = !isBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.backup_restore_from_file))
                    }
                }
            }

            // ── Manual indexing ───────────────────────────────────────────
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.indexing_manual_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = stringResource(R.string.indexing_manual_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (onOpenManualIndexing != null) {
                        FilledTonalButton(
                            onClick = onOpenManualIndexing,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(stringResource(R.string.manual_indexing_open)) }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = {
                                val request = OneTimeWorkRequestBuilder<MediaSyncWorker>()
                                    .setInputData(workDataOf(MediaSyncWorker.KEY_FULL to true))
                                    .build()
                                WorkManager.getInstance(context).enqueueUniqueWork("manual_full_media_sync", ExistingWorkPolicy.REPLACE, request)
                                Toast.makeText(context, R.string.indexing_started_full, Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text(stringResource(R.string.indexing_run_full)) }
                        OutlinedButton(
                            onClick = {
                                val request = OneTimeWorkRequestBuilder<MediaSyncWorker>()
                                    .setInputData(workDataOf(MediaSyncWorker.KEY_FULL to false))
                                    .build()
                                WorkManager.getInstance(context).enqueueUniqueWork("manual_media_sync", ExistingWorkPolicy.REPLACE, request)
                                Toast.makeText(context, R.string.indexing_started_quick, Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text(stringResource(R.string.indexing_run_quick)) }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                WorkManager.getInstance(context).enqueueUniqueWork(
                                    "ManualFaceDetection",
                                    ExistingWorkPolicy.REPLACE,
                                    OneTimeWorkRequestBuilder<FaceIndexWorker>().build()
                                )
                                Toast.makeText(context, R.string.indexing_started_faces, Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text(stringResource(R.string.indexing_run_faces)) }
                        OutlinedButton(
                            onClick = {
                                val request = OneTimeWorkRequestBuilder<SmartSearchIndexWorker>().build()
                                WorkManager.getInstance(context).enqueueUniqueWork("SmartSearchIndexWorker", ExistingWorkPolicy.REPLACE, request)
                                Toast.makeText(context, R.string.indexing_started_smart, Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text(stringResource(R.string.indexing_run_smart)) }
                    }

                    // Live status of manual indexing work.
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (anyManualIndexingActive) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Spacer(modifier = Modifier.size(10.dp))
                                }
                                Text(
                                    text = stringResource(R.string.indexing_status_title),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            WorkStateRow(stringResource(R.string.indexing_run_full), fullWork)
                            WorkStateRow(stringResource(R.string.indexing_run_quick), quickWork)
                            WorkStateRow(stringResource(R.string.indexing_run_faces), faceWork)
                            WorkStateRow(stringResource(R.string.indexing_run_smart), smartWork)
                            if (ocrProgress.isIndexing) {
                                ProgressRow(stringResource(R.string.indexing_run_ocr), ocrProgress)
                            }
                            if (faceProgress.isIndexing) {
                                ProgressRow(stringResource(R.string.indexing_run_faces), faceProgress)
                            }
                            if (clipProgress.isIndexing) {
                                ProgressRow(stringResource(R.string.indexing_run_smart), clipProgress)
                            }
                            if (anyManualIndexingActive) {
                                OutlinedButton(
                                    onClick = {
                                        workManager.cancelUniqueWork("manual_full_media_sync")
                                        workManager.cancelUniqueWork("manual_media_sync")
                                        workManager.cancelUniqueWork("ManualFaceDetection")
                                        workManager.cancelUniqueWork("SmartSearchIndexWorker")
                                        IndexingProgressManager.markOcrPaused()
                                        IndexingProgressManager.markClipPaused()
                                        Toast.makeText(context, R.string.indexing_cancelled, Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text(stringResource(R.string.indexing_cancel)) }
                            }
                        }
                    }
                }
            }

            // ── On-device backups ─────────────────────────────────────────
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
                        text = stringResource(R.string.backup_device_backups),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    if (backups.isEmpty()) {
                        Text(
                            text = stringResource(R.string.backup_device_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        backups.forEach { info ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !isBusy) {
                                        runBusy(backupReadingLabel) {
                                            val decoded = withContext(Dispatchers.IO) {
                                                manager.readInternalBackup(info.file)
                                            }
                                            pendingBackup = decoded
                                            pendingBackupName = info.name
                                            pendingBackupFile = info.file
                                        }
                                    }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = ImageVector.vectorResource(
                                        if (info.isSafety) R.drawable.ic_ms_settings else R.drawable.ic_ms_save
                                    ),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(24.dp)
                                )
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(start = 12.dp)
                                ) {
                                    Text(
                                        text = if (info.isSafety) {
                                            stringResource(R.string.backup_safety_label)
                                        } else {
                                            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                                                .format(Date(info.modifiedAtMs))
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = "${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(info.modifiedAtMs))} · ${formatBytes(info.sizeBytes)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        runBusy(backupRestoreTitleLabel) {
                                            val decoded = withContext(Dispatchers.IO) {
                                                manager.readInternalBackup(info.file)
                                            }
                                            pendingBackup = decoded
                                            pendingBackupName = info.name
                                            pendingBackupFile = info.file
                                        }
                                    }
                                ) {
                                    Text(stringResource(R.string.backup_restore_action))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val backup = pendingBackup
    if (backup != null) {
        RestoreBackupDialog(
            backup = backup,
            backupName = pendingBackupName,
            isRestoring = isBusy,
            onDismiss = { if (!isBusy) { pendingBackup = null; pendingBackupFile = null } },
            onRestore = { categories, mode ->
                runBusy(backupRestoringLabel) {
                    val (applied, safetyName) = withContext(Dispatchers.IO) {
                        manager.restore(backup, categories, mode)
                    }
                    val message = if (safetyName != null) {
                        String.format(uiLocale, backupRestoredWithSafetyFormat, applied)
                    } else {
                        String.format(uiLocale, backupRestoredCountFormat, applied)
                    }
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    pendingBackup = null
                    pendingBackupFile = null
                }
            }
        )
    }
}

private fun BackupCategory.titleRes(): Int = when (this) {
    BackupCategory.SETTINGS -> R.string.backup_cat_settings
    BackupCategory.ORGANIZATION -> R.string.backup_cat_organization
    BackupCategory.INDEXING -> R.string.backup_cat_indexing
}

private fun BackupCategory.subtitleRes(): Int = when (this) {
    BackupCategory.SETTINGS -> R.string.backup_cat_settings_sub
    BackupCategory.ORGANIZATION -> R.string.backup_cat_organization_sub
    BackupCategory.INDEXING -> R.string.backup_cat_indexing_sub
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format("%.1f KB", kb)
    return String.format("%.1f MB", kb / 1024.0)
}

@Composable
private fun BackupOptionRow(
    label: String,
    options: List<Pair<Int, String>>,
    selected: Int,
    onSelect: (Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            options.forEach { (value, text) ->
                val isSelected = value == selected
                Surface(
                    onClick = { onSelect(value) },
                    shape = RoundedCornerShape(50),
                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                ) {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun RestoreBackupDialog(
    backup: DecodedBackup,
    backupName: String,
    isRestoring: Boolean,
    onDismiss: () -> Unit,
    onRestore: (Set<BackupCategory>, RestoreMode) -> Unit
) {
    val availableCategories = remember(backup) {
        backup.settings.keys.map { com.inferno.gallery.data.backup.BackupCategoryClassifier.categoryOf(it) }.toSet()
            .ifEmpty { backup.metadata.categories }
    }
    var selected by remember(backup) { mutableStateOf(availableCategories) }
    var mode by remember(backup) { mutableStateOf(RestoreMode.MERGE) }
    val dateText = remember(backup) {
        if (backup.metadata.createdAtMs > 0L) {
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                .format(Date(backup.metadata.createdAtMs))
        } else "Unknown"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.backup_restore_confirm_title),
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(backupName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.backup_detail_date, dateText), style = MaterialTheme.typography.bodySmall)
                Text(
                    stringResource(
                        R.string.backup_detail_version,
                        backup.metadata.appVersion,
                        backup.metadata.appVersionCode
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    stringResource(
                        R.string.backup_detail_schema,
                        backup.metadata.schemaVersion,
                        if (backup.metadata.legacy) stringResource(R.string.backup_legacy_label) else stringResource(R.string.backup_verified_label)
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    stringResource(R.string.backup_detail_categories),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { selected = availableCategories }) {
                        Text(stringResource(R.string.action_select_all))
                    }
                    TextButton(onClick = { selected = emptySet() }) {
                        Text(stringResource(R.string.backup_deselect_all))
                    }
                }
                availableCategories.forEach { category ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selected = if (category in selected) selected - category else selected + category
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = category in selected,
                            onCheckedChange = { checked ->
                                selected = if (checked) selected + category else selected - category
                            }
                        )
                        Text(
                            text = stringResource(category.titleRes()),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                Text(
                    stringResource(R.string.backup_detail_mode),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp)
                )
                RestoreMode.entries.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { mode = option },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = mode == option, onClick = { mode = option })
                        Column(modifier = Modifier.padding(start = 4.dp)) {
                            Text(
                                text = stringResource(
                                    if (option == RestoreMode.MERGE) R.string.backup_mode_merge else R.string.backup_mode_replace
                                ),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = stringResource(
                                    if (option == RestoreMode.MERGE) R.string.backup_mode_merge_sub else R.string.backup_mode_replace_sub
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (mode == RestoreMode.REPLACE) {
                    Text(
                        text = stringResource(R.string.backup_replace_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (backup.metadata.legacy) {
                    Text(
                        text = stringResource(R.string.backup_legacy_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onRestore(selected, mode) },
                enabled = !isRestoring && selected.isNotEmpty()
            ) {
                if (isRestoring) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(stringResource(R.string.backup_restore_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isRestoring) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
private fun WorkStateRow(label: String, infos: List<WorkInfo>) {
    val info = infos.lastOrNull { !it.state.isFinished } ?: infos.lastOrNull() ?: return
    val stateRes = when (info.state) {
        WorkInfo.State.ENQUEUED -> R.string.indexing_status_queued
        WorkInfo.State.RUNNING -> R.string.indexing_status_running
        WorkInfo.State.SUCCEEDED -> R.string.indexing_status_completed
        WorkInfo.State.FAILED -> R.string.indexing_status_failed
        WorkInfo.State.BLOCKED -> R.string.indexing_status_blocked
        WorkInfo.State.CANCELLED -> R.string.indexing_status_cancelled
    }
    val stateColor = when (info.state) {
        WorkInfo.State.FAILED -> MaterialTheme.colorScheme.error
        WorkInfo.State.SUCCEEDED -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = stringResource(stateRes),
            style = MaterialTheme.typography.labelSmall,
            color = stateColor
        )
    }
}

@Composable
private fun ProgressRow(label: String, state: IndexingProgressManager.ProgressState) {
    val detail = buildString {
        if (state.total > 0) append("${state.progress} / ${state.total}")
        val name = state.currentImageName
        if (!name.isNullOrBlank()) {
            if (isNotEmpty()) append(" · ")
            append(name)
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
            maxLines = 1
        )
        if (detail.isNotEmpty()) {
            Text(
                text = detail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}
