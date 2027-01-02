package com.inferno.gallery.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.inferno.gallery.R
import com.inferno.gallery.data.metadata.EditableMetadata
import com.inferno.gallery.data.metadata.MetadataDiff
import com.inferno.gallery.data.metadata.MetadataEditorManager
import com.inferno.gallery.data.metadata.MetadataField
import com.inferno.gallery.data.metadata.MetadataValidation
import com.inferno.gallery.data.metadata.PhotoMetadataSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MetadataEditorScreen(
    imageUri: Uri,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val uiLocale = LocalLocale.current.platformLocale
    val metadataSavedCopyFormat = stringResource(R.string.metadata_saved_copy)
    val metadataSaveFailedLabel = stringResource(R.string.metadata_save_failed)
    val scope = rememberCoroutineScope()
    val manager = remember { MetadataEditorManager.getInstance(context) }

    var snapshot by remember { mutableStateOf<PhotoMetadataSnapshot?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(true) }

    var title by remember { mutableStateOf("") }
    var comment by remember { mutableStateOf("") }
    var creator by remember { mutableStateOf("") }
    var copyright by remember { mutableStateOf("") }
    var captureDate by remember { mutableStateOf("") }
    var latitude by remember { mutableStateOf("") }
    var longitude by remember { mutableStateOf("") }

    var isSaving by remember { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val fieldErrors = remember { mutableStateMapOf<MetadataField, String>() }

    fun applySnapshot(editable: EditableMetadata) {
        title = editable.title
        comment = editable.comment
        creator = editable.creator
        copyright = editable.copyright
        captureDate = editable.captureDate
        latitude = editable.latitude
        longitude = editable.longitude
    }

    val edited = EditableMetadata(title, comment, creator, copyright, captureDate, latitude, longitude)

    LaunchedEffect(imageUri) {
        isLoading = true
        loadError = null
        try {
            val result = withContext(Dispatchers.IO) { manager.read(imageUri) }
            snapshot = result
            applySnapshot(result.editable)
        } catch (e: Exception) {
            loadError = e.message ?: "Could not load metadata"
        } finally {
            isLoading = false
        }
    }

    val saveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { outUri: Uri? ->
        if (outUri != null) {
            scope.launch {
                isSaving = true
                saveError = null
                try {
                    val changed = withContext(Dispatchers.IO) {
                        manager.writeCopy(imageUri, outUri, edited)
                    }
                    snapshot = snapshot?.copy(editable = edited)
                    Toast.makeText(
                        context,
                        String.format(uiLocale, metadataSavedCopyFormat, changed),
                        Toast.LENGTH_LONG
                    ).show()
                } catch (e: Exception) {
                    val message = e.message ?: metadataSaveFailedLabel
                    saveError = message
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                } finally {
                    isSaving = false
                }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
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
                text = stringResource(R.string.metadata_editor_title),
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.padding(start = 8.dp)
            )
        }

        when {
            isLoading -> {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator()
                    Spacer(modifier = Modifier.size(12.dp))
                    Text(stringResource(R.string.metadata_loading))
                }
            }
            loadError != null -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(loadError ?: "", color = MaterialTheme.colorScheme.error)
                    Spacer(modifier = Modifier.size(12.dp))
                    OutlinedButton(onClick = onBack) { Text(stringResource(R.string.cd_back)) }
                }
            }
            else -> {
                val current = snapshot ?: return@Column
                val original = current.editable
                val errors = MetadataValidation.validate(edited)
                val changes = MetadataDiff.changedFields(original, edited)

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.metadata_copy_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(14.dp)
                        )
                    }

                    if (!current.editableFormat) {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(R.string.metadata_read_only_format),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.metadata_editable_section),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )

                    MetadataFieldInput(
                        label = stringResource(R.string.metadata_field_title),
                        value = title,
                        onValueChange = { title = it },
                        error = errors[MetadataField.TITLE],
                        enabled = current.editableFormat && !isSaving
                    )
                    MetadataFieldInput(
                        label = stringResource(R.string.metadata_field_comment),
                        value = comment,
                        onValueChange = { comment = it },
                        error = errors[MetadataField.COMMENT],
                        enabled = current.editableFormat && !isSaving,
                        singleLine = false
                    )
                    MetadataFieldInput(
                        label = stringResource(R.string.metadata_field_creator),
                        value = creator,
                        onValueChange = { creator = it },
                        error = errors[MetadataField.CREATOR],
                        enabled = current.editableFormat && !isSaving
                    )
                    MetadataFieldInput(
                        label = stringResource(R.string.metadata_field_copyright),
                        value = copyright,
                        onValueChange = { copyright = it },
                        error = errors[MetadataField.COPYRIGHT],
                        enabled = current.editableFormat && !isSaving
                    )
                    MetadataFieldInput(
                        label = stringResource(R.string.metadata_field_capture_date),
                        value = captureDate,
                        onValueChange = { captureDate = it },
                        error = errors[MetadataField.CAPTURE_DATE],
                        enabled = current.editableFormat && !isSaving,
                        placeholder = "yyyy:MM:dd HH:mm:ss"
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetadataFieldInput(
                            label = stringResource(R.string.metadata_field_latitude),
                            value = latitude,
                            onValueChange = { latitude = it },
                            error = errors[MetadataField.LATITUDE],
                            enabled = current.editableFormat && !isSaving,
                            modifier = Modifier.weight(1f)
                        )
                        MetadataFieldInput(
                            label = stringResource(R.string.metadata_field_longitude),
                            value = longitude,
                            onValueChange = { longitude = it },
                            error = errors[MetadataField.LONGITUDE],
                            enabled = current.editableFormat && !isSaving,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text(
                        text = stringResource(R.string.metadata_gps_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.size(4.dp))
                    Text(
                        text = stringResource(R.string.metadata_readonly_section),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    val readOnly = current.readOnly
                    ReadOnlyRow(stringResource(R.string.metadata_field_camera_make), readOnly.cameraMake)
                    ReadOnlyRow(stringResource(R.string.metadata_field_camera_model), readOnly.cameraModel)
                    ReadOnlyRow(stringResource(R.string.metadata_field_lens_model), readOnly.lensModel)
                    ReadOnlyRow(stringResource(R.string.metadata_field_exposure), readOnly.exposureTime)
                    ReadOnlyRow(stringResource(R.string.metadata_field_aperture), readOnly.aperture)
                    ReadOnlyRow(stringResource(R.string.metadata_field_iso), readOnly.iso)
                    ReadOnlyRow(stringResource(R.string.metadata_field_focal_length), readOnly.focalLength)
                    ReadOnlyRow(stringResource(R.string.metadata_field_orientation), readOnly.orientation)
                    ReadOnlyRow(stringResource(R.string.metadata_field_software), readOnly.software)

                    if (saveError != null) {
                        Text(
                            text = saveError ?: "",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { applySnapshot(original) },
                            enabled = current.editableFormat && !isSaving && changes.isNotEmpty(),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.metadata_revert))
                        }
                        Button(
                            onClick = {
                                if (errors.isNotEmpty()) {
                                    Toast.makeText(context, errors.values.first(), Toast.LENGTH_SHORT).show()
                                } else if (changes.isEmpty()) {
                                    Toast.makeText(context, R.string.metadata_no_changes, Toast.LENGTH_SHORT).show()
                                } else {
                                    showConfirm = true
                                }
                            },
                            enabled = current.editableFormat && !isSaving && changes.isNotEmpty(),
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isSaving) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            } else {
                                Text(stringResource(R.string.metadata_save_copy))
                            }
                        }
                    }
                }

                if (showConfirm) {
                    AlertDialog(
                        onDismissRequest = { showConfirm = false },
                        title = { Text(stringResource(R.string.metadata_preview_title), fontWeight = FontWeight.Bold) },
                        text = {
                            Column(
                                modifier = Modifier.verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    stringResource(R.string.metadata_preview_sub, changes.size),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                changes.forEach { (field, values) ->
                                    Column {
                                        Text(
                                            text = stringResource(field.labelRes()),
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = stringResource(R.string.metadata_diff_old, values.first.ifEmpty { "—" }),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = stringResource(R.string.metadata_diff_new, values.second.ifEmpty { "—" }),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                                Text(
                                    text = stringResource(R.string.metadata_save_copy_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 4.dp)
                                )
                            }
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    showConfirm = false
                                    val extension = when (current.readOnly.mimeType.lowercase()) {
                                        "image/png" -> "png"
                                        "image/webp" -> "webp"
                                        else -> "jpg"
                                    }
                                    saveLauncher.launch("photon_edited_${System.currentTimeMillis()}.$extension")
                                },
                                enabled = !isSaving
                            ) {
                                Text(stringResource(R.string.metadata_choose_destination))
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
        }
    }
}

private fun MetadataField.labelRes(): Int = when (this) {
    MetadataField.TITLE -> R.string.metadata_field_title
    MetadataField.COMMENT -> R.string.metadata_field_comment
    MetadataField.CREATOR -> R.string.metadata_field_creator
    MetadataField.COPYRIGHT -> R.string.metadata_field_copyright
    MetadataField.CAPTURE_DATE -> R.string.metadata_field_capture_date
    MetadataField.LATITUDE -> R.string.metadata_field_latitude
    MetadataField.LONGITUDE -> R.string.metadata_field_longitude
}

@Composable
private fun MetadataFieldInput(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    error: String?,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    singleLine: Boolean = true
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        enabled = enabled,
        singleLine = singleLine,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier.fillMaxWidth()
    )
}

@Composable
private fun ReadOnlyRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = value.ifBlank { "—" },
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium
        )
    }
}
