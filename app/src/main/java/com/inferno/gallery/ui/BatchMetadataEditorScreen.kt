package com.inferno.gallery.ui

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.inferno.gallery.R
import com.inferno.gallery.data.indexing.IndexingTargetResolver
import com.inferno.gallery.data.metadata.BatchField
import com.inferno.gallery.data.metadata.BatchMetadataEditor
import com.inferno.gallery.data.metadata.BatchMetadataValues
import com.inferno.gallery.data.metadata.EditableMetadata
import com.inferno.gallery.data.metadata.MetadataEditorManager
import com.inferno.gallery.data.metadata.MetadataFormatAudit
import com.inferno.gallery.data.metadata.MetadataFormatSupport
import com.inferno.gallery.data.metadata.MetadataIndexSync
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class BatchItem(
    val uri: Uri,
    val name: String,
    val mime: String,
    val original: EditableMetadata,
    val supported: Boolean,
    val formatSupport: MetadataFormatSupport,
    val error: String? = null
)

private data class BatchResult(
    val name: String,
    val success: Boolean,
    val message: String
)

@Composable
fun BatchMetadataEditorScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val uiLocale = LocalLocale.current.platformLocale
    val metadataBatchDoneFormat = stringResource(R.string.metadata_batch_done)
    val scope = rememberCoroutineScope()
    val manager = remember { MetadataEditorManager.getInstance(context) }

    val items = remember { mutableStateListOf<BatchItem>() }
    var isLoading by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var progressDone by remember { mutableStateOf(0) }
    var progressTotal by remember { mutableStateOf(0) }
    var showConfirm by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<BatchResult>>(emptyList()) }

    var description by remember { mutableStateOf("") }
    var creator by remember { mutableStateOf("") }
    var copyright by remember { mutableStateOf("") }
    var keywordsToAdd by remember { mutableStateOf("") }
    var rating by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var headline by remember { mutableStateOf("") }
    var credit by remember { mutableStateOf("") }
    var source by remember { mutableStateOf("") }
    var selectedFields by remember { mutableStateOf(setOf<BatchField>()) }

    val values = BatchMetadataValues(
        description = description,
        creator = creator,
        copyright = copyright,
        keywordsToAdd = keywordsToAdd,
        rating = rating,
        label = label,
        headline = headline,
        credit = credit,
        source = source,
        selected = selectedFields
    )
    val validationErrors = BatchMetadataEditor.validate(values)

    val persistPermission: (Uri) -> Unit = { uri ->
        IndexingTargetResolver.persistReadPermission(context, uri)
    }

    fun loadItems(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            isLoading = true
            val loaded = withContext(Dispatchers.IO) {
                uris.map { uri ->
                    persistPermission(uri)
                    try {
                        val snapshot = manager.read(uri)
                        val support = snapshot.formatSupport
                        val supported = support.exifWritable || support.iptcXmpWritable
                        BatchItem(
                            uri = uri,
                            name = snapshot.readOnly.fileName.ifBlank { uri.lastPathSegment ?: "file" },
                            mime = snapshot.readOnly.mimeType,
                            original = snapshot.editable,
                            supported = supported,
                            formatSupport = support,
                            error = if (supported) null else snapshot.formatSupport.note
                        )
                    } catch (e: Exception) {
                        BatchItem(
                            uri = uri,
                            name = uri.lastPathSegment ?: "file",
                            mime = "",
                            original = EditableMetadata(),
                            supported = false,
                            formatSupport = MetadataFormatAudit.UNKNOWN,
                            error = e.message ?: "Could not read metadata"
                        )
                    }
                }
            }
            val existingUris = items.map { it.uri }.toSet()
            loaded.filterNot { it.uri in existingUris }.forEach { items.add(it) }
            isLoading = false
        }
    }

    val pickFiles = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> loadItems(uris) }

    fun runBatch(treeUri: Uri) {
        val targets = items.filter { it.supported }
        if (targets.isEmpty()) return
        scope.launch {
            isSaving = true
            progressDone = 0
            progressTotal = targets.size
            results = emptyList()
            val batchValues = values
            val outcome = withContext(Dispatchers.IO) {
                buildBatchCopy(context, manager, treeUri, targets, batchValues) { done ->
                    progressDone = done
                }
            }
            results = outcome
            isSaving = false
            val ok = outcome.count { it.success }
            val fail = outcome.size - ok
            Toast.makeText(
                context,
                String.format(uiLocale, metadataBatchDoneFormat, ok, fail),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    val pickDestination = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            IndexingTargetResolver.persistReadPermission(context, uri)
            runBatch(uri)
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
            Column(modifier = Modifier.padding(start = 4.dp)) {
                Text(
                    text = stringResource(R.string.metadata_batch_title),
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = stringResource(R.string.metadata_batch_sub),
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
                        text = stringResource(R.string.metadata_batch_files_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = stringResource(R.string.metadata_batch_files_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FilledTonalButton(
                        onClick = { pickFiles.launch(arrayOf("image/*")) },
                        enabled = !isSaving && !isLoading,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = ImageVector.vectorResource(R.drawable.ic_ms_add),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.metadata_batch_add_files))
                    }
                    if (isLoading) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.metadata_loading), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (items.isEmpty() && !isLoading) {
                        Text(
                            text = stringResource(R.string.metadata_batch_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.metadata_batch_selected_count, items.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        items.forEach { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = ImageVector.vectorResource(
                                        if (item.supported) R.drawable.ic_ms_check_circle else R.drawable.ic_ms_close
                                    ),
                                    contentDescription = null,
                                    tint = if (item.supported) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 10.dp)
                                ) {
                                    Text(
                                        text = item.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (item.supported) {
                                            stringResource(R.string.metadata_batch_supported, item.formatSupport.displayName)
                                        } else {
                                            stringResource(R.string.metadata_batch_unsupported, item.formatSupport.displayName)
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (item.supported) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                                    )
                                }
                                IconButton(
                                    onClick = { items.remove(item) },
                                    enabled = !isSaving
                                ) {
                                    Icon(
                                        imageVector = ImageVector.vectorResource(R.drawable.ic_ms_close),
                                        contentDescription = stringResource(R.string.manual_indexing_remove),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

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
                        text = stringResource(R.string.metadata_batch_fields_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = stringResource(R.string.metadata_batch_fields_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    BatchFieldInput(
                        field = BatchField.DESCRIPTION,
                        label = stringResource(R.string.metadata_field_comment),
                        value = description,
                        onValueChange = { description = it },
                        selected = selectedFields,
                        onSelectedChange = { selectedFields = it },
                        error = validationErrors[BatchField.DESCRIPTION],
                        enabled = !isSaving,
                        singleLine = false
                    )
                    BatchFieldInput(
                        field = BatchField.KEYWORDS_ADD,
                        label = stringResource(R.string.metadata_field_keywords),
                        value = keywordsToAdd,
                        onValueChange = { keywordsToAdd = it },
                        selected = selectedFields,
                        onSelectedChange = { selectedFields = it },
                        error = validationErrors[BatchField.KEYWORDS_ADD],
                        enabled = !isSaving,
                        placeholder = stringResource(R.string.metadata_batch_keywords_hint)
                    )
                    BatchFieldInput(
                        field = BatchField.CREATOR,
                        label = stringResource(R.string.metadata_field_creator),
                        value = creator,
                        onValueChange = { creator = it },
                        selected = selectedFields,
                        onSelectedChange = { selectedFields = it },
                        error = validationErrors[BatchField.CREATOR],
                        enabled = !isSaving
                    )
                    BatchFieldInput(
                        field = BatchField.COPYRIGHT,
                        label = stringResource(R.string.metadata_field_copyright),
                        value = copyright,
                        onValueChange = { copyright = it },
                        selected = selectedFields,
                        onSelectedChange = { selectedFields = it },
                        error = validationErrors[BatchField.COPYRIGHT],
                        enabled = !isSaving
                    )
                    BatchFieldInput(
                        field = BatchField.RATING,
                        label = stringResource(R.string.metadata_field_rating),
                        value = rating,
                        onValueChange = { rating = it.filter { ch -> ch.isDigit() } },
                        selected = selectedFields,
                        onSelectedChange = { selectedFields = it },
                        error = validationErrors[BatchField.RATING],
                        enabled = !isSaving,
                        placeholder = stringResource(R.string.metadata_rating_placeholder)
                    )
                    BatchFieldInput(
                        field = BatchField.LABEL,
                        label = stringResource(R.string.metadata_field_label),
                        value = label,
                        onValueChange = { label = it },
                        selected = selectedFields,
                        onSelectedChange = { selectedFields = it },
                        error = validationErrors[BatchField.LABEL],
                        enabled = !isSaving
                    )
                    BatchFieldInput(
                        field = BatchField.HEADLINE,
                        label = stringResource(R.string.metadata_field_headline),
                        value = headline,
                        onValueChange = { headline = it },
                        selected = selectedFields,
                        onSelectedChange = { selectedFields = it },
                        error = validationErrors[BatchField.HEADLINE],
                        enabled = !isSaving
                    )
                    BatchFieldInput(
                        field = BatchField.CREDIT,
                        label = stringResource(R.string.metadata_field_credit),
                        value = credit,
                        onValueChange = { credit = it },
                        selected = selectedFields,
                        onSelectedChange = { selectedFields = it },
                        error = validationErrors[BatchField.CREDIT],
                        enabled = !isSaving
                    )
                    BatchFieldInput(
                        field = BatchField.SOURCE,
                        label = stringResource(R.string.metadata_field_source),
                        value = source,
                        onValueChange = { source = it },
                        selected = selectedFields,
                        onSelectedChange = { selectedFields = it },
                        error = validationErrors[BatchField.SOURCE],
                        enabled = !isSaving
                    )
                    Text(
                        text = stringResource(R.string.metadata_batch_jpeg_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val supportedCount = items.count { it.supported }
                    Button(
                        onClick = {
                            val errors = BatchMetadataEditor.validate(values)
                            if (errors.isNotEmpty()) {
                                Toast.makeText(context, errors.values.first(), Toast.LENGTH_SHORT).show()
                            } else if (selectedFields.isEmpty()) {
                                Toast.makeText(context, R.string.metadata_batch_select_field, Toast.LENGTH_SHORT).show()
                            } else if (supportedCount == 0) {
                                Toast.makeText(context, R.string.metadata_batch_no_supported, Toast.LENGTH_SHORT).show()
                            } else {
                                showConfirm = true
                            }
                        },
                        enabled = !isSaving && supportedCount > 0 && selectedFields.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.metadata_batch_save))
                    }
                }
            }

            if (isSaving || results.isNotEmpty()) {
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
                            text = stringResource(R.string.metadata_batch_progress_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        if (isSaving) {
                            LinearProgressIndicator(
                                progress = {
                                    if (progressTotal > 0) progressDone.toFloat() / progressTotal.toFloat() else 0f
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = stringResource(R.string.metadata_batch_progress, progressDone, progressTotal),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        results.forEach { result ->
                            Row(verticalAlignment = Alignment.Top) {
                                Icon(
                                    imageVector = ImageVector.vectorResource(
                                        if (result.success) R.drawable.ic_ms_check_circle else R.drawable.ic_ms_close
                                    ),
                                    contentDescription = null,
                                    tint = if (result.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column(modifier = Modifier.padding(start = 8.dp)) {
                                    Text(
                                        text = result.name,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = result.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (result.success) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showConfirm) {
        AlertDialog(
            onDismissRequest = { showConfirm = false },
            title = { Text(stringResource(R.string.metadata_batch_confirm_title), fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(
                            R.string.metadata_batch_confirm_body,
                            items.count { it.supported },
                            selectedFields.size
                        )
                    )
                    Text(
                        text = stringResource(R.string.metadata_batch_preview_fields, selectedFields.joinToString(", ") { it.label }),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.metadata_batch_confirm_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    showConfirm = false
                    pickDestination.launch(null)
                }) {
                    Text(stringResource(R.string.metadata_batch_choose_folder))
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirm = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun BatchFieldInput(
    field: BatchField,
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    selected: Set<BatchField>,
    onSelectedChange: (Set<BatchField>) -> Unit,
    error: String?,
    enabled: Boolean,
    placeholder: String? = null,
    singleLine: Boolean = true
) {
    val isSelected = field in selected
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled) {
                    onSelectedChange(if (isSelected) selected - field else selected + field)
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = isSelected,
                onCheckedChange = { checked ->
                    onSelectedChange(if (checked) selected + field else selected - field)
                },
                enabled = enabled
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
            )
        }
        if (isSelected) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                singleLine = singleLine,
                isError = error != null,
                supportingText = error?.let { { Text(it) } },
                placeholder = placeholder?.let { { Text(it) } },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 40.dp, bottom = 4.dp)
            )
        }
    }
}

private suspend fun buildBatchCopy(
    context: Context,
    manager: MetadataEditorManager,
    treeUri: Uri,
    targets: List<BatchItem>,
    values: BatchMetadataValues,
    onProgress: (Int) -> Unit
): List<BatchResult> {
    val resolver = context.contentResolver
    val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
    if (treeDocId == null) {
        return targets.map { BatchResult(it.name, false, "Could not open the selected folder") }
    }
    val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
    val results = ArrayList<BatchResult>()
    var done = 0
    for (item in targets) {
        var createdDocUri: Uri? = null
        try {
            val edited = BatchMetadataEditor.apply(item.original, values)
            if (!BatchMetadataEditor.changesFile(item.original, values)) {
                results.add(BatchResult(item.name, false, "No changes to apply"))
                done++
                onProgress(done)
                continue
            }
            val support = item.formatSupport
            val mime = when (support.id) {
                "png" -> "image/png"
                "webp" -> "image/webp"
                else -> "image/jpeg"
            }
            val extension = BatchMetadataEditor.outputExtension(item.mime, item.name) ?: "jpg"
            val baseName = BatchMetadataEditor.copyFileName(item.name)
            val outName = if (baseName.substringAfterLast('.', "").equals(extension, ignoreCase = true)) {
                baseName
            } else {
                "${baseName.substringBeforeLast('.', baseName)}.$extension"
            }
            var docUri = DocumentsContract.createDocument(resolver, parentDocUri, mime, outName)
            if (docUri == null) {
                docUri = DocumentsContract.createDocument(
                    resolver,
                    parentDocUri,
                    mime,
                    "${outName.substringBeforeLast('.', outName)}_${System.currentTimeMillis()}.$extension"
                )
            }
            createdDocUri = docUri
            if (docUri == null) {
                results.add(BatchResult(item.name, false, "Could not create a new file in the selected folder"))
                done++
                onProgress(done)
                continue
            }
            manager.writeCopy(item.uri, docUri, edited)
            MetadataIndexSync.onCopySaved(context, docUri, edited)
            val savedName = runCatching {
                DocumentsContract.getDocumentId(docUri).substringAfter(':').substringAfterLast('/')
            }.getOrNull()?.ifBlank { outName } ?: outName
            results.add(BatchResult(item.name, true, "Saved copy: $savedName"))
        } catch (e: Exception) {
            // Never leave an empty or partial copy behind in the destination folder.
            createdDocUri?.let { uri -> runCatching { DocumentsContract.deleteDocument(resolver, uri) } }
            results.add(BatchResult(item.name, false, e.message ?: "Could not save metadata"))
        }
        done++
        onProgress(done)
    }
    return results
}
