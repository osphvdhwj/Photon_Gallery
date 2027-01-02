package com.inferno.gallery.ui

import android.net.Uri
import android.text.format.Formatter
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.inferno.gallery.R
import com.inferno.gallery.data.metadata.EditableMetadata
import com.inferno.gallery.data.metadata.MetadataDiff
import com.inferno.gallery.data.metadata.MetadataEditorManager
import com.inferno.gallery.data.metadata.MetadataField
import com.inferno.gallery.data.metadata.MetadataFieldGroups
import com.inferno.gallery.data.metadata.MetadataFieldSection
import com.inferno.gallery.data.metadata.MetadataFormatAudit
import com.inferno.gallery.data.metadata.MetadataFormatSupport
import com.inferno.gallery.data.metadata.MetadataIndexSync
import com.inferno.gallery.data.metadata.MetadataValidation
import com.inferno.gallery.data.metadata.PhotoMetadataSnapshot
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MetadataEditorScreen(
    imageUri: Uri,
    onBack: () -> Unit,
    onOpenBatchEditor: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val uiLocale = LocalLocale.current.platformLocale
    val metadataSavedCopyFormat = stringResource(R.string.metadata_saved_copy)
    val metadataSaveFailedLabel = stringResource(R.string.metadata_save_failed)
    val fieldLabels = MetadataField.entries.associateWith { stringResource(fieldLabelRes(it)) }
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
    var headline by remember { mutableStateOf("") }
    var keywords by remember { mutableStateOf("") }
    var credit by remember { mutableStateOf("") }
    var source by remember { mutableStateOf("") }
    var locationCity by remember { mutableStateOf("") }
    var locationSublocation by remember { mutableStateOf("") }
    var locationCountry by remember { mutableStateOf("") }
    var rating by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }

    var searchQuery by remember { mutableStateOf("") }
    var showFormatDialog by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var indexRefreshPending by remember { mutableStateOf(false) }
    val fieldErrors = remember { mutableStateMapOf<MetadataField, String>() }

    fun applySnapshot(editable: EditableMetadata) {
        title = editable.title
        comment = editable.comment
        creator = editable.creator
        copyright = editable.copyright
        captureDate = editable.captureDate
        latitude = editable.latitude
        longitude = editable.longitude
        headline = editable.headline
        keywords = editable.keywords
        credit = editable.credit
        source = editable.source
        locationCity = editable.locationCity
        locationSublocation = editable.locationSublocation
        locationCountry = editable.locationCountry
        rating = editable.rating
        label = editable.label
    }

    val edited = EditableMetadata(
        title = title,
        comment = comment,
        creator = creator,
        copyright = copyright,
        captureDate = captureDate,
        latitude = latitude,
        longitude = longitude,
        headline = headline,
        keywords = keywords,
        credit = credit,
        source = source,
        locationCity = locationCity,
        locationSublocation = locationSublocation,
        locationCountry = locationCountry,
        rating = rating,
        label = label
    )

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
                indexRefreshPending = false
                try {
                    val editedSnapshot = edited
                    val changed = withContext(Dispatchers.IO) {
                        manager.writeCopy(imageUri, outUri, editedSnapshot)
                    }
                    snapshot = snapshot?.copy(editable = editedSnapshot)
                    indexRefreshPending = !withContext(Dispatchers.IO) {
                        MetadataIndexSync.onCopySaved(context, outUri, editedSnapshot)
                    }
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
            Column(modifier = Modifier.padding(start = 4.dp).weight(1f)) {
                Text(
                    text = stringResource(R.string.metadata_editor_title),
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
                )
                snapshot?.readOnly?.fileName?.takeIf { it.isNotBlank() }?.let { name ->
                    Text(
                        text = name,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
            if (!isLoading && snapshot != null) {
                IconButton(
                    onClick = { showFormatDialog = true },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(R.drawable.ic_ms_info),
                        contentDescription = stringResource(R.string.metadata_formats_title)
                    )
                }
            }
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
                val normalizedQuery = searchQuery.trim().lowercase(uiLocale)
                val iptcXmpAvailable = current.formatSupport.iptcXmpWritable

                fun fieldMatches(field: MetadataField): Boolean {
                    if (normalizedQuery.isEmpty()) return true
                    val label = fieldLabels[field].orEmpty().lowercase(uiLocale)
                    if (label.contains(normalizedQuery)) return true
                    val value = when (field) {
                        MetadataField.TITLE -> title
                        MetadataField.COMMENT -> comment
                        MetadataField.CREATOR -> creator
                        MetadataField.COPYRIGHT -> copyright
                        MetadataField.CAPTURE_DATE -> captureDate
                        MetadataField.LATITUDE -> latitude
                        MetadataField.LONGITUDE -> longitude
                        MetadataField.HEADLINE -> headline
                        MetadataField.KEYWORDS -> keywords
                        MetadataField.CREDIT -> credit
                        MetadataField.SOURCE -> source
                        MetadataField.LOCATION_CITY -> locationCity
                        MetadataField.LOCATION_SUBLOCATION -> locationSublocation
                        MetadataField.LOCATION_COUNTRY -> locationCountry
                        MetadataField.RATING -> rating
                        MetadataField.LABEL -> label
                    }
                    return value.lowercase(uiLocale).contains(normalizedQuery)
                }

                fun fieldVisible(field: MetadataField): Boolean {
                    if (!current.editableFormat) return false
                    if (MetadataFieldGroups.requiresIptcXmp(field) && !iptcXmpAvailable) return false
                    return fieldMatches(field)
                }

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

                    if (current.iptcXmpDamaged) {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(R.string.metadata_xmp_damaged_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }

                    // Format support card
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = current.formatSupport.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = stringResource(
                                        if (current.formatSupport.writable) R.string.metadata_format_writable
                                        else R.string.metadata_format_read_only
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (current.formatSupport.writable) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.error
                                )
                            }
                            Text(
                                text = stringResource(formatNoteRes(current.formatSupport)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (current.formatSupport.id == "jpeg" && current.iptcXmpEditable) {
                                Text(
                                    text = stringResource(R.string.metadata_iptc_xmp_available),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            } else if (current.formatSupport.writable && !iptcXmpAvailable) {
                                Text(
                                    text = stringResource(R.string.metadata_iptc_xmp_jpeg_only),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(onClick = { showFormatDialog = true }) {
                                Text(stringResource(R.string.metadata_formats_title))
                            }
                        }
                    }

                    if (current.videoInfo != null) {
                        val video = current.videoInfo
                        SectionTitle(stringResource(R.string.metadata_video_section))
                        Text(
                            text = stringResource(R.string.metadata_video_read_only_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        ReadOnlyRow(stringResource(R.string.metadata_video_title), video.title)
                        ReadOnlyRow(stringResource(R.string.metadata_video_artist), video.artist)
                        ReadOnlyRow(stringResource(R.string.metadata_video_author), video.author)
                        ReadOnlyRow(stringResource(R.string.metadata_video_date), video.date)
                        ReadOnlyRow(stringResource(R.string.metadata_video_album), video.album)
                        ReadOnlyRow(stringResource(R.string.metadata_video_genre), video.genre)
                    }

                    if (current.editableFormat) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = RoundedCornerShape(24.dp),
                            label = { Text(stringResource(R.string.metadata_search_fields)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = ImageVector.vectorResource(R.drawable.ic_ms_search),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            trailingIcon = if (searchQuery.isNotEmpty()) {
                                {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        Icon(
                                            imageVector = ImageVector.vectorResource(R.drawable.ic_ms_close),
                                            contentDescription = stringResource(R.string.action_cancel)
                                        )
                                    }
                                }
                            } else null,
                            enabled = !isSaving
                        )

                        // ── Basic information ─────────────────────────────
                        val basicFields = MetadataFieldGroups.fieldsInSection(MetadataFieldSection.BASIC).filter(::fieldVisible)
                        if (basicFields.isNotEmpty()) {
                            SectionTitle(stringResource(R.string.metadata_section_basic))
                            if (fieldVisible(MetadataField.TITLE)) {
                                MetadataFieldInput(
                                    label = stringResource(R.string.metadata_field_title),
                                    value = title,
                                    onValueChange = { title = it },
                                    error = errors[MetadataField.TITLE],
                                    enabled = !isSaving
                                )
                            }
                            if (fieldVisible(MetadataField.COMMENT)) {
                                MetadataFieldInput(
                                    label = stringResource(R.string.metadata_field_comment),
                                    value = comment,
                                    onValueChange = { comment = it },
                                    error = errors[MetadataField.COMMENT],
                                    enabled = !isSaving,
                                    singleLine = false
                                )
                            }
                            if (fieldVisible(MetadataField.HEADLINE)) {
                                MetadataFieldInput(
                                    label = stringResource(R.string.metadata_field_headline),
                                    value = headline,
                                    onValueChange = { headline = it },
                                    error = errors[MetadataField.HEADLINE],
                                    enabled = !isSaving
                                )
                            }
                            if (fieldVisible(MetadataField.KEYWORDS)) {
                                MetadataFieldInput(
                                    label = stringResource(R.string.metadata_field_keywords),
                                    value = keywords,
                                    onValueChange = { keywords = it },
                                    error = errors[MetadataField.KEYWORDS],
                                    enabled = !isSaving,
                                    placeholder = stringResource(R.string.metadata_keywords_placeholder),
                                    singleLine = false
                                )
                            }
                        }

                        // ── Creator and rights ─────────────────────────────
                        val rightsFields = MetadataFieldGroups.fieldsInSection(MetadataFieldSection.CREATOR_RIGHTS).filter(::fieldVisible)
                        if (rightsFields.isNotEmpty()) {
                            SectionTitle(stringResource(R.string.metadata_section_rights))
                            if (fieldVisible(MetadataField.CREATOR)) {
                                MetadataFieldInput(
                                    label = stringResource(R.string.metadata_field_creator),
                                    value = creator,
                                    onValueChange = { creator = it },
                                    error = errors[MetadataField.CREATOR],
                                    enabled = !isSaving
                                )
                            }
                            if (fieldVisible(MetadataField.COPYRIGHT)) {
                                MetadataFieldInput(
                                    label = stringResource(R.string.metadata_field_copyright),
                                    value = copyright,
                                    onValueChange = { copyright = it },
                                    error = errors[MetadataField.COPYRIGHT],
                                    enabled = !isSaving
                                )
                            }
                            if (fieldVisible(MetadataField.CREDIT)) {
                                MetadataFieldInput(
                                    label = stringResource(R.string.metadata_field_credit),
                                    value = credit,
                                    onValueChange = { credit = it },
                                    error = errors[MetadataField.CREDIT],
                                    enabled = !isSaving
                                )
                            }
                            if (fieldVisible(MetadataField.SOURCE)) {
                                MetadataFieldInput(
                                    label = stringResource(R.string.metadata_field_source),
                                    value = source,
                                    onValueChange = { source = it },
                                    error = errors[MetadataField.SOURCE],
                                    enabled = !isSaving
                                )
                            }
                        }

                        // ── IPTC location ─────────────────────────────────
                        val locationFields = MetadataFieldGroups.fieldsInSection(MetadataFieldSection.IPTC_LOCATION).filter(::fieldVisible)
                        if (locationFields.isNotEmpty()) {
                            SectionTitle(stringResource(R.string.metadata_section_iptc_location))
                            if (fieldVisible(MetadataField.LOCATION_CITY)) {
                                MetadataFieldInput(
                                    label = stringResource(R.string.metadata_field_city),
                                    value = locationCity,
                                    onValueChange = { locationCity = it },
                                    error = errors[MetadataField.LOCATION_CITY],
                                    enabled = !isSaving
                                )
                            }
                            if (fieldVisible(MetadataField.LOCATION_SUBLOCATION)) {
                                MetadataFieldInput(
                                    label = stringResource(R.string.metadata_field_sublocation),
                                    value = locationSublocation,
                                    onValueChange = { locationSublocation = it },
                                    error = errors[MetadataField.LOCATION_SUBLOCATION],
                                    enabled = !isSaving
                                )
                            }
                            if (fieldVisible(MetadataField.LOCATION_COUNTRY)) {
                                MetadataFieldInput(
                                    label = stringResource(R.string.metadata_field_country),
                                    value = locationCountry,
                                    onValueChange = { locationCountry = it },
                                    error = errors[MetadataField.LOCATION_COUNTRY],
                                    enabled = !isSaving
                                )
                            }
                        }

                        // ── XMP ──────────────────────────────────────────
                        val xmpFields = MetadataFieldGroups.fieldsInSection(MetadataFieldSection.XMP).filter(::fieldVisible)
                        if (xmpFields.isNotEmpty()) {
                            SectionTitle(stringResource(R.string.metadata_section_xmp))
                            if (fieldVisible(MetadataField.RATING)) {
                                MetadataFieldInput(
                                    label = stringResource(R.string.metadata_field_rating),
                                    value = rating,
                                    onValueChange = { rating = it.filter { ch -> ch.isDigit() } },
                                    error = errors[MetadataField.RATING],
                                    enabled = !isSaving,
                                    placeholder = stringResource(R.string.metadata_rating_placeholder)
                                )
                            }
                            if (fieldVisible(MetadataField.LABEL)) {
                                MetadataFieldInput(
                                    label = stringResource(R.string.metadata_field_label),
                                    value = label,
                                    onValueChange = { label = it },
                                    error = errors[MetadataField.LABEL],
                                    enabled = !isSaving
                                )
                            }
                        }

                        // ── Date and time ────────────────────────────────
                        if (fieldVisible(MetadataField.CAPTURE_DATE)) {
                            SectionTitle(stringResource(R.string.metadata_section_date_time))
                            MetadataFieldInput(
                                label = stringResource(R.string.metadata_field_capture_date),
                                value = captureDate,
                                onValueChange = { captureDate = it },
                                error = errors[MetadataField.CAPTURE_DATE],
                                enabled = !isSaving,
                                placeholder = "yyyy:MM:dd HH:mm:ss"
                            )
                        }

                        // ── GPS location ─────────────────────────────────
                        if (fieldVisible(MetadataField.LATITUDE) || fieldVisible(MetadataField.LONGITUDE)) {
                            SectionTitle(stringResource(R.string.metadata_section_location))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (fieldVisible(MetadataField.LATITUDE)) {
                                    MetadataFieldInput(
                                        label = stringResource(R.string.metadata_field_latitude),
                                        value = latitude,
                                        onValueChange = { latitude = it },
                                        error = errors[MetadataField.LATITUDE],
                                        enabled = !isSaving,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                if (fieldVisible(MetadataField.LONGITUDE)) {
                                    MetadataFieldInput(
                                        label = stringResource(R.string.metadata_field_longitude),
                                        value = longitude,
                                        onValueChange = { longitude = it },
                                        error = errors[MetadataField.LONGITUDE],
                                        enabled = !isSaving,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.metadata_gps_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // ── Read-only camera information ─────────────────────
                    val readOnly = current.readOnly
                    SectionTitle(stringResource(R.string.metadata_readonly_section))
                    ReadOnlyRow(stringResource(R.string.metadata_field_camera_make), readOnly.cameraMake)
                    ReadOnlyRow(stringResource(R.string.metadata_field_camera_model), readOnly.cameraModel)
                    ReadOnlyRow(stringResource(R.string.metadata_field_lens_model), readOnly.lensModel)
                    ReadOnlyRow(stringResource(R.string.metadata_field_exposure), readOnly.exposureTime)
                    ReadOnlyRow(stringResource(R.string.metadata_field_aperture), readOnly.aperture)
                    ReadOnlyRow(stringResource(R.string.metadata_field_iso), readOnly.iso)
                    ReadOnlyRow(stringResource(R.string.metadata_field_focal_length), readOnly.focalLength)
                    ReadOnlyRow(stringResource(R.string.metadata_field_orientation), readOnly.orientation)
                    ReadOnlyRow(stringResource(R.string.metadata_field_software), readOnly.software)

                    SectionTitle(stringResource(R.string.metadata_section_technical))
                    ReadOnlyRow(stringResource(R.string.metadata_field_file_name), readOnly.fileName)
                    ReadOnlyRow(stringResource(R.string.metadata_field_file_size), formatBytes(readOnly.fileSizeBytes))
                    ReadOnlyRow(stringResource(R.string.metadata_field_mime), readOnly.mimeType)

                    if (saveError != null) {
                        Text(
                            text = saveError ?: "",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (indexRefreshPending) {
                        Text(
                            text = "Copy saved. Gallery indexing could not be refreshed immediately; the next library scan will pick it up.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                    if (onOpenBatchEditor != null) {
                        TextButton(
                            onClick = onOpenBatchEditor,
                            enabled = !isSaving,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(stringResource(R.string.metadata_batch_open))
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
                                            text = stringResource(fieldLabelRes(field)),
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
                                    val extension = when (current.formatSupport.id) {
                                        "png" -> "png"
                                        "webp" -> "webp"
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

    if (showFormatDialog) {
        AlertDialog(
            onDismissRequest = { showFormatDialog = false },
            title = { Text(stringResource(R.string.metadata_formats_title), fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.metadata_formats_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    MetadataFormatAudit.entries.forEach { support ->
                        Column {
                            Text(
                                text = support.displayName,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(formatNoteRes(support)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showFormatDialog = false }) {
                    Text(stringResource(R.string.cd_close))
                }
            }
        )
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
        modifier = Modifier.padding(top = 4.dp)
    )
}

private fun fieldLabelRes(field: MetadataField): Int = when (field) {
    MetadataField.TITLE -> R.string.metadata_field_title
    MetadataField.COMMENT -> R.string.metadata_field_comment
    MetadataField.CREATOR -> R.string.metadata_field_creator
    MetadataField.COPYRIGHT -> R.string.metadata_field_copyright
    MetadataField.CAPTURE_DATE -> R.string.metadata_field_capture_date
    MetadataField.LATITUDE -> R.string.metadata_field_latitude
    MetadataField.LONGITUDE -> R.string.metadata_field_longitude
    MetadataField.HEADLINE -> R.string.metadata_field_headline
    MetadataField.KEYWORDS -> R.string.metadata_field_keywords
    MetadataField.CREDIT -> R.string.metadata_field_credit
    MetadataField.SOURCE -> R.string.metadata_field_source
    MetadataField.LOCATION_CITY -> R.string.metadata_field_city
    MetadataField.LOCATION_SUBLOCATION -> R.string.metadata_field_sublocation
    MetadataField.LOCATION_COUNTRY -> R.string.metadata_field_country
    MetadataField.RATING -> R.string.metadata_field_rating
    MetadataField.LABEL -> R.string.metadata_field_label
}

private fun formatNoteRes(support: MetadataFormatSupport): Int = when (support.id) {
    "jpeg" -> R.string.metadata_format_jpeg_note
    "png" -> R.string.metadata_format_png_note
    "webp" -> R.string.metadata_format_webp_note
    "heif" -> R.string.metadata_format_heif_note
    "tiff" -> R.string.metadata_format_tiff_note
    "raw" -> R.string.metadata_format_raw_note
    "video" -> R.string.metadata_format_video_note
    else -> R.string.metadata_format_unknown_note
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "—"
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
    return String.format(Locale.US, "%.1f MB", kb / 1024.0)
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
