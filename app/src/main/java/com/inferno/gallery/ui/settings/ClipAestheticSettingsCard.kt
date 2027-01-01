package com.inferno.gallery.ui.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.getWorkInfosForUniqueWorkFlow
import com.inferno.gallery.data.ai.ClipAestheticModelManager
import com.inferno.gallery.data.ai.AestheticScoreEntity
import com.inferno.gallery.data.db.DatabaseProvider
import com.inferno.gallery.workers.ClipAestheticScoreWorker
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import coil3.compose.AsyncImage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClipAestheticSettingsCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val workManager = remember(context) { WorkManager.getInstance(context) }
    val workInfos by remember(workManager) {
        workManager.getWorkInfosForUniqueWorkFlow(ClipAestheticScoreWorker.UNIQUE_WORK_NAME)
    }.collectAsState(initial = emptyList())

    var modelReady by remember { mutableStateOf(ClipAestheticModelManager.isDownloaded(context)) }
    var downloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableIntStateOf(0) }
    var downloadError by remember { mutableStateOf<String?>(null) }
    var showTopRated by remember { mutableStateOf(false) }
    var topScores by remember { mutableStateOf<List<AestheticScoreEntity>>(emptyList()) }

    val workInfo = workInfos.firstOrNull()
    val scored = workInfo?.progress?.getInt("processed", 0) ?: 0
    val total = workInfo?.progress?.getInt("total", 0) ?: 0
    val isScoring = workInfo?.state == androidx.work.WorkInfo.State.RUNNING ||
        workInfo?.state == androidx.work.WorkInfo.State.ENQUEUED

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("CLIP aesthetic scoring", style = MaterialTheme.typography.titleMedium)
            Text(
                "Rate photos locally with CLIP ViT-B/32 and the LAION aesthetic predictor. The model is optional and downloaded once (about 176 MB).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "Scores are stored on-device. The MIT-licensed model provides an aesthetic estimate, not an objective measure of photographic quality.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (downloading) {
                LinearProgressIndicator(progress = { downloadProgress / 100f }, modifier = Modifier.fillMaxWidth())
                Text("Downloading model… $downloadProgress%", style = MaterialTheme.typography.labelMedium)
            }
            downloadError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }

            val stateText = when (workInfo?.state) {
                androidx.work.WorkInfo.State.RUNNING -> if (total > 0) "Scoring $scored of $total photos" else "Scoring photos…"
                androidx.work.WorkInfo.State.ENQUEUED, androidx.work.WorkInfo.State.BLOCKED -> "Photo scoring is queued"
                androidx.work.WorkInfo.State.SUCCEEDED -> "Scoring complete · ${workInfo.outputData.getInt("updated", 0)} photos rated"
                androidx.work.WorkInfo.State.FAILED -> "Scoring failed · check photo access and model availability"
                androidx.work.WorkInfo.State.CANCELLED -> "Scoring cancelled"
                else -> if (modelReady) "Model ready" else "Model not downloaded"
            }
            Text(stateText, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (isScoring && total > 0) {
                LinearProgressIndicator(
                    progress = { (scored.toFloat() / total.toFloat()).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !downloading && !modelReady,
                    onClick = {
                        scope.launch {
                            downloading = true
                            downloadError = null
                            val result = ClipAestheticModelManager.download(context) { progress ->
                                scope.launch(Dispatchers.Main.immediate) { downloadProgress = progress }
                            }
                            result.onSuccess {
                                modelReady = true
                                Toast.makeText(context, "CLIP aesthetic model ready", Toast.LENGTH_SHORT).show()
                            }.onFailure {
                                downloadError = it.localizedMessage ?: "Model download failed"
                            }
                            downloading = false
                        }
                    }
                ) {
                    Text(if (modelReady) "Model downloaded" else "Download model")
                }
                Button(
                    enabled = modelReady && !isScoring,
                    onClick = {
                        val request = OneTimeWorkRequestBuilder<ClipAestheticScoreWorker>().build()
                        workManager.enqueueUniqueWork(
                            ClipAestheticScoreWorker.UNIQUE_WORK_NAME,
                            ExistingWorkPolicy.KEEP,
                            request
                        )
                    }
                ) {
                    Text("Rate photos")
                }
                Button(
                    enabled = modelReady,
                    onClick = { showTopRated = true }
                ) {
                    Text("Top rated")
                }
            }
        }
    }

    if (showTopRated) {
        LaunchedEffect(showTopRated) {
            topScores = withContext(Dispatchers.IO) {
                DatabaseProvider.getDatabase(context).aestheticScoreDao().getTop(100)
            }
        }
        ModalBottomSheet(onDismissRequest = { showTopRated = false }) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Top-rated photos", style = MaterialTheme.typography.titleLarge)
                if (topScores.isEmpty()) {
                    Text(
                        "No scores yet. Run Rate photos to analyse your local photo library.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().height(440.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(topScores, key = { it.mediaUri }) { item ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                AsyncImage(
                                    model = item.mediaUri,
                                    contentDescription = null,
                                    modifier = Modifier.size(64.dp),
                                    contentScale = ContentScale.Crop
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        item.mediaUri.substringAfterLast('/').substringBefore('?'),
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1
                                    )
                                    Text(
                                        "${"%.1f".format(item.score)} / 10",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}
