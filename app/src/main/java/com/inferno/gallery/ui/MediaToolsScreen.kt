package com.inferno.gallery.ui

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.inferno.gallery.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Locale

private data class VideoInfoData(
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val bitrate: Long,
    val mime: String,
    val sizeBytes: Long,
    val rotation: Int
)

private data class ChecksumData(
    val name: String,
    val sizeBytes: Long,
    val sha256: String
)

private data class MediaToolItem(
    val iconRes: Int,
    val title: String,
    val subtitle: String,
    val onClick: () -> Unit
)

private fun readVideoInfo(context: Context, uri: Uri): VideoInfoData? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        fun meta(key: Int): String? = retriever.extractMetadata(key)
        val size = runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
        }.getOrNull() ?: 0L
        VideoInfoData(
            durationMs = meta(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
            width = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0,
            height = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0,
            bitrate = meta(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L,
            mime = meta(MediaMetadataRetriever.METADATA_KEY_MIMETYPE).orEmpty(),
            sizeBytes = size,
            rotation = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        )
    } catch (_: Exception) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}

private fun computeChecksum(context: Context, uri: Uri): ChecksumData? {
    val stream = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull() ?: return null
    return stream.use { input ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
            total += read
        }
        val hex = digest.digest().joinToString("") { String.format(Locale.US, "%02x", it) }
        val name = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "file" } ?: "file"
        ChecksumData(name, total, hex)
    }
}

private fun formatDuration(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

@Composable
fun MediaToolsScreen(
    onBack: () -> Unit,
    onOpenEditor: (String) -> Unit,
    onOpenMetadataEditor: (Uri) -> Unit,
    onOpenVideoTrimmer: (Uri) -> Unit,
    onOpenFrameExtractor: (Uri) -> Unit,
    onOpenCollage: (List<String>) -> Unit,
    onOpenStitch: (List<String>) -> Unit,
    onOpenDuplicateCleaner: () -> Unit,
    onOpenManualIndexing: () -> Unit = {},
    onOpenBatchMetadataEditor: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val selectTwoToast = stringResource(R.string.toast_select_at_least_two_photos)
    val toolEditorTitle = stringResource(R.string.tool_editor_title)
    val toolEditorSubtitle = stringResource(R.string.tool_editor_sub)
    val toolMetadataTitle = stringResource(R.string.tool_metadata_title)
    val toolMetadataSubtitle = stringResource(R.string.tool_metadata_sub)
    val toolCollageTitle = stringResource(R.string.tool_collage_title)
    val toolCollageSubtitle = stringResource(R.string.tool_collage_sub)
    val toolStitchTitle = stringResource(R.string.tool_stitch_title)
    val toolStitchSubtitle = stringResource(R.string.tool_stitch_sub)
    val toolDuplicatesTitle = stringResource(R.string.tool_duplicates_title)
    val toolDuplicatesSubtitle = stringResource(R.string.tool_duplicates_sub)
    val toolVideoTrimTitle = stringResource(R.string.tool_video_trim_title)
    val toolVideoTrimSubtitle = stringResource(R.string.tool_video_trim_sub)
    val toolFrameExtractTitle = stringResource(R.string.tool_frame_extract_title)
    val toolFrameExtractSubtitle = stringResource(R.string.tool_frame_extract_sub)
    val toolVideoInfoTitle = stringResource(R.string.tool_video_info_title)
    val toolVideoInfoSubtitle = stringResource(R.string.tool_video_info_sub)
    val toolChecksumTitle = stringResource(R.string.tool_checksum_title)
    val toolChecksumSubtitle = stringResource(R.string.tool_checksum_sub)
    val toolBatchMetadataTitle = stringResource(R.string.tool_batch_metadata_title)
    val toolBatchMetadataSubtitle = stringResource(R.string.tool_batch_metadata_sub)
    val toolManualIndexingTitle = stringResource(R.string.tool_manual_indexing_title)
    val toolManualIndexingSubtitle = stringResource(R.string.tool_manual_indexing_sub)

    var query by remember { mutableStateOf("") }
    var videoInfo by remember { mutableStateOf<VideoInfoData?>(null) }
    var videoInfoFailed by remember { mutableStateOf(false) }
    var checksum by remember { mutableStateOf<ChecksumData?>(null) }
    var checksumRunning by remember { mutableStateOf(false) }
    var checksumFailed by remember { mutableStateOf(false) }

    val pickEditor = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onOpenEditor(uri.toString())
    }
    val pickMetadata = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onOpenMetadataEditor(uri)
    }
    val pickTrimmer = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onOpenVideoTrimmer(uri)
    }
    val pickFrames = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onOpenFrameExtractor(uri)
    }
    val pickVideoInfo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val info = withContext(Dispatchers.IO) { readVideoInfo(context, uri) }
                if (info == null) videoInfoFailed = true else videoInfo = info
            }
        }
    }
    val pickChecksum = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            checksumRunning = true
            scope.launch {
                val result = withContext(Dispatchers.IO) { runCatching { computeChecksum(context, uri) }.getOrNull() }
                checksumRunning = false
                if (result == null) checksumFailed = true else checksum = result
            }
        }
    }
    val pickCollage = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 9)
    ) { uris ->
        if (uris.size >= 2) onOpenCollage(uris.map { it.toString() })
        else if (uris.isNotEmpty()) Toast.makeText(context, selectTwoToast, Toast.LENGTH_SHORT).show()
    }
    val pickStitch = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10)
    ) { uris ->
        if (uris.size >= 2) onOpenStitch(uris.map { it.toString() })
        else if (uris.isNotEmpty()) Toast.makeText(context, selectTwoToast, Toast.LENGTH_SHORT).show()
    }

    val imageRequest = remember { PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly) }
    val videoRequest = remember { PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly) }

    val imageTools = remember(pickEditor, pickMetadata, pickCollage, pickStitch, onOpenBatchMetadataEditor, toolEditorTitle, toolEditorSubtitle, toolMetadataTitle, toolMetadataSubtitle, toolCollageTitle, toolCollageSubtitle, toolStitchTitle, toolStitchSubtitle, toolDuplicatesTitle, toolDuplicatesSubtitle, toolBatchMetadataTitle, toolBatchMetadataSubtitle) {
        listOf(
            MediaToolItem(R.drawable.ic_ms_tune, toolEditorTitle, toolEditorSubtitle) {
                pickEditor.launch(imageRequest)
            },
            MediaToolItem(R.drawable.ic_ms_info, toolMetadataTitle, toolMetadataSubtitle) {
                pickMetadata.launch(imageRequest)
            },
            MediaToolItem(R.drawable.ic_ms_description, toolBatchMetadataTitle, toolBatchMetadataSubtitle, onOpenBatchMetadataEditor),
            MediaToolItem(R.drawable.ic_ms_dashboard, toolCollageTitle, toolCollageSubtitle) {
                pickCollage.launch(imageRequest)
            },
            MediaToolItem(R.drawable.ic_ms_merge, toolStitchTitle, toolStitchSubtitle) {
                pickStitch.launch(imageRequest)
            },
            MediaToolItem(R.drawable.ic_ms_cleaning_services, toolDuplicatesTitle, toolDuplicatesSubtitle, onOpenDuplicateCleaner)
        )
    }
    val videoTools = remember(pickTrimmer, pickFrames, pickVideoInfo, toolVideoTrimTitle, toolVideoTrimSubtitle, toolFrameExtractTitle, toolFrameExtractSubtitle, toolVideoInfoTitle, toolVideoInfoSubtitle) {
        listOf(
            MediaToolItem(R.drawable.ic_ms_crop, toolVideoTrimTitle, toolVideoTrimSubtitle) {
                pickTrimmer.launch(videoRequest)
            },
            MediaToolItem(R.drawable.ic_ms_image, toolFrameExtractTitle, toolFrameExtractSubtitle) {
                pickFrames.launch(videoRequest)
            },
            MediaToolItem(R.drawable.ic_ms_videocam, toolVideoInfoTitle, toolVideoInfoSubtitle) {
                pickVideoInfo.launch(videoRequest)
            }
        )
    }
    val utilityTools = remember(pickChecksum, onOpenManualIndexing, toolChecksumTitle, toolChecksumSubtitle, toolManualIndexingTitle, toolManualIndexingSubtitle) {
        listOf(
            MediaToolItem(R.drawable.ic_ms_fingerprint, toolChecksumTitle, toolChecksumSubtitle) {
                pickChecksum.launch(arrayOf("*/*"))
            },
            MediaToolItem(R.drawable.ic_ms_refresh, toolManualIndexingTitle, toolManualIndexingSubtitle, onOpenManualIndexing)
        )
    }

    val searchLocale = LocalLocale.current.platformLocale
    val normalizedQuery = query.trim().lowercase(searchLocale)
    fun filterTools(tools: List<MediaToolItem>): List<MediaToolItem> =
        if (normalizedQuery.isEmpty()) tools
        else tools.filter {
            it.title.lowercase(searchLocale).contains(normalizedQuery) ||
                it.subtitle.lowercase(searchLocale).contains(normalizedQuery)
        }
    val filteredImage = filterTools(imageTools)
    val filteredVideo = filterTools(videoTools)
    val filteredUtility = filterTools(utilityTools)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        MediaToolsTopBar(onBack)
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            placeholder = { Text(stringResource(R.string.media_tools_search_hint)) },
            leadingIcon = {
                Icon(
                    imageVector = ImageVector.vectorResource(R.drawable.ic_ms_search),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        )
        Spacer(modifier = Modifier.height(8.dp))
        if (filteredImage.isEmpty() && filteredVideo.isEmpty() && filteredUtility.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.media_tools_empty),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            MediaToolsList(filteredImage, filteredVideo, filteredUtility)
        }
    }

    MediaToolDialogs(
        checksumRunning = checksumRunning,
        checksum = checksum,
        checksumFailed = checksumFailed,
        videoInfo = videoInfo,
        videoInfoFailed = videoInfoFailed,
        onDismissChecksum = { checksum = null; checksumFailed = false },
        onDismissVideoInfo = { videoInfo = null; videoInfoFailed = false }
    )
}

@Composable
private fun MediaToolsTopBar(onBack: () -> Unit) {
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
                text = stringResource(R.string.media_tools_title),
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
            )
            Text(
                text = stringResource(R.string.media_tools_sub),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun MediaToolsList(
    imageTools: List<MediaToolItem>,
    videoTools: List<MediaToolItem>,
    utilityTools: List<MediaToolItem>
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (imageTools.isNotEmpty()) {
            item(key = "header_image") { ToolSectionHeader(stringResource(R.string.media_tools_cat_image)) }
            items(imageTools, key = { it.title }) { tool -> ToolRow(tool) }
        }
        if (videoTools.isNotEmpty()) {
            item(key = "header_video") { ToolSectionHeader(stringResource(R.string.media_tools_cat_video)) }
            items(videoTools, key = { it.title }) { tool -> ToolRow(tool) }
        }
        if (utilityTools.isNotEmpty()) {
            item(key = "header_utility") { ToolSectionHeader(stringResource(R.string.media_tools_cat_utility)) }
            items(utilityTools, key = { it.title }) { tool -> ToolRow(tool) }
        }
    }
}

@Composable
private fun MediaToolDialogs(
    checksumRunning: Boolean,
    checksum: ChecksumData?,
    checksumFailed: Boolean,
    videoInfo: VideoInfoData?,
    videoInfoFailed: Boolean,
    onDismissChecksum: () -> Unit,
    onDismissVideoInfo: () -> Unit
) {
    val context = LocalContext.current
    if (checksumRunning) {
        AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            title = { Text(stringResource(R.string.tool_checksum_dialog_title)) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.size(12.dp))
                    Text(stringResource(R.string.tool_checksum_computing))
                }
            }
        )
    }
    checksum?.let { data ->
        AlertDialog(
            onDismissRequest = onDismissChecksum,
            confirmButton = { TextButton(onClick = onDismissChecksum) { Text(stringResource(R.string.cd_close)) } },
            title = { Text(stringResource(R.string.tool_checksum_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    InfoRow(stringResource(R.string.tool_info_name), data.name)
                    InfoRow(
                        stringResource(R.string.tool_info_size),
                        android.text.format.Formatter.formatShortFileSize(context, data.sizeBytes)
                    )
                    Text(
                        text = data.sha256,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        )
    }
    if (checksumFailed) {
        AlertDialog(
            onDismissRequest = onDismissChecksum,
            confirmButton = { TextButton(onClick = onDismissChecksum) { Text(stringResource(R.string.cd_close)) } },
            title = { Text(stringResource(R.string.tool_checksum_dialog_title)) },
            text = { Text(stringResource(R.string.tool_checksum_failed)) }
        )
    }
    videoInfo?.let { info ->
        AlertDialog(
            onDismissRequest = onDismissVideoInfo,
            confirmButton = { TextButton(onClick = onDismissVideoInfo) { Text(stringResource(R.string.cd_close)) } },
            title = { Text(stringResource(R.string.tool_video_info_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    InfoRow(stringResource(R.string.tool_info_duration), formatDuration(info.durationMs))
                    InfoRow(
                        stringResource(R.string.tool_info_resolution),
                        if (info.width > 0 && info.height > 0) {
                            "${info.width} × ${info.height}" + if (info.rotation != 0) " (${info.rotation}°)" else ""
                        } else "—"
                    )
                    InfoRow(
                        stringResource(R.string.tool_info_bitrate),
                        if (info.bitrate > 0) "${info.bitrate / 1000} kbps" else "—"
                    )
                    InfoRow(stringResource(R.string.tool_info_format), info.mime.ifBlank { "—" })
                    InfoRow(
                        stringResource(R.string.tool_info_size),
                        android.text.format.Formatter.formatShortFileSize(context, info.sizeBytes)
                    )
                }
            }
        )
    }
    if (videoInfoFailed) {
        AlertDialog(
            onDismissRequest = onDismissVideoInfo,
            confirmButton = { TextButton(onClick = onDismissVideoInfo) { Text(stringResource(R.string.cd_close)) } },
            title = { Text(stringResource(R.string.tool_video_info_dialog_title)) },
            text = { Text(stringResource(R.string.tool_video_info_failed)) }
        )
    }
}

@Composable
private fun ToolSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
    )
}

@Composable
private fun ToolRow(tool: MediaToolItem) {
    Surface(
        onClick = tool.onClick,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.size(42.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = ImageVector.vectorResource(tool.iconRes),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            Column(modifier = Modifier.padding(start = 12.dp).weight(1f)) {
                Text(
                    text = tool.title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = tool.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
    }
}
