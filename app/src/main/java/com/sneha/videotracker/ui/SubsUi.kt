package com.sneha.videotracker.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import androidx.compose.material.icons.filled.PlayArrow
import com.sneha.videotracker.core.subs.SubJobState
import com.sneha.videotracker.core.subs.SubQueueRules
import com.sneha.videotracker.core.subs.SubTap
import com.sneha.videotracker.data.SubJobEntity
import com.sneha.videotracker.subs.ModelManager
import com.sneha.videotracker.subs.SubsPrefs
import com.sneha.videotracker.subs.SubsQueue
import com.sneha.videotracker.subs.engineShort
import com.sneha.videotracker.subs.modelOf
import com.sneha.videotracker.subs.toJob
import kotlinx.coroutines.launch

/** Queue state for every card, and what a tap on a card's subtitles icon does. */
class SubsUiState(val jobs: Map<String, SubJobEntity>, val onTap: (key: String, sourceId: Long, videoKey: String, title: String, thumb: String?) -> Unit)

val LocalSubs = compositionLocalOf { SubsUiState(emptyMap()) { _, _, _, _, _ -> } }

internal val SubsGreen = Color(0xFF69F0AE)
internal val SubsAmber = Color(0xFFFFD740)
internal val SubsRed = Color(0xFFFF5252)

fun SubJobEntity?.st(): SubJobState? = this?.let { runCatching { SubJobState.valueOf(it.state) }.getOrNull() }

/** Icon description that tests and TalkBack read. */
fun subsIconDesc(j: SubJobEntity?): String = when (j.st()) {
    null, SubJobState.CANCELLED -> "Generate subs"
    SubJobState.QUEUED -> "Subs queued"
    SubJobState.RUNNING -> "Generating subs ${((j!!.toJob().progress ?: 0f) * 100).toInt()}%"
    SubJobState.READY -> "Subs ready"
    SubJobState.FAILED -> "Subs failed"
}

/** The card overlay button (same look as favourite / watch later): a ring shows progress, colour shows state. */
@Composable
fun SubsOverlayButton(key: String, sourceId: Long, videoKey: String, title: String, thumb: String?) {
    val s = LocalSubs.current
    val j = s.jobs[key]
    val st = j.st()
    Box(Modifier.size(30.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)).clickable { s.onTap(key, sourceId, videoKey, title, thumb) }
        .semantics { contentDescription = subsIconDesc(j) }.testTag("subs-icon"), contentAlignment = Alignment.Center) {
        SubsGlyph(j, st, Color.White, 18)
    }
}

/** The plain icon button for compact rows. */
@Composable
fun SubsIconButton(key: String, sourceId: Long, videoKey: String, title: String, thumb: String?) {
    val s = LocalSubs.current
    val j = s.jobs[key]
    IconButton(onClick = { s.onTap(key, sourceId, videoKey, title, thumb) }, modifier = Modifier.semantics { contentDescription = subsIconDesc(j) }.testTag("subs-icon")) {
        SubsGlyph(j, j.st(), MaterialTheme.colorScheme.onSurfaceVariant, 22)
    }
}

@Composable
internal fun SubsGlyph(j: SubJobEntity?, st: SubJobState?, idle: Color, size: Int) {
    val tint = when (st) { SubJobState.READY -> SubsGreen; SubJobState.FAILED -> SubsRed; SubJobState.QUEUED, SubJobState.RUNNING -> SubsAmber; else -> idle }
    Box(Modifier.size((size + 6).dp), contentAlignment = Alignment.Center) {
        if (st == SubJobState.RUNNING) {
            val p = j?.toJob()?.progress
            if (p != null) CircularProgressIndicator(progress = { p }, modifier = Modifier.size((size + 6).dp), strokeWidth = 2.dp, color = SubsAmber, trackColor = Color.White.copy(alpha = 0.25f))
            else CircularProgressIndicator(modifier = Modifier.size((size + 6).dp), strokeWidth = 2.dp, color = SubsAmber)
        }
        Icon(AppIcons.Subtitles, null, tint = tint, modifier = Modifier.size(if (st == SubJobState.RUNNING) (size - 4).dp else size.dp))
        val badge = when (st) { SubJobState.QUEUED -> "…"; SubJobState.READY -> "✓"; SubJobState.FAILED -> "!"; else -> null }
        if (badge != null) Box(Modifier.align(Alignment.BottomEnd).offset(x = (-2).dp, y = (-2).dp).size((size * 0.5f).dp).background(tint, CircleShape), contentAlignment = Alignment.Center) {
            Text(badge, fontSize = (size * 0.38f).sp, lineHeight = (size * 0.38f).sp, fontWeight = FontWeight.Bold, color = Color.Black)
        }
    }
}

/**
 * Provides [LocalSubs] to everything inside, and owns the tap behaviour: first tap queues (asking for the notification
 * permission on Android 13+, and warning first when a big model may not fit in free memory); a tap on a queued /
 * running / ready / failed video opens a small menu (cancel, remove, retry, open the Subtitles tab).
 */
@Composable
fun SubsHost(vm: MainViewModel, onOpenTab: () -> Unit, content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val jobs by vm.subJobs.collectAsState()
    val scope = rememberCoroutineScope()
    var menuFor by remember { mutableStateOf<SubJobEntity?>(null) }
    var ramAsk by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val state = remember(jobs) {
        SubsUiState(jobs) { key, sid, vkey, title, thumb ->
            val j = jobs[key]
            if (SubsQueue.tap(j.st()) == SubTap.ENQUEUE) {
                val go = {
                    if (Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                        runCatching { notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS) }
                    scope.launch { SubsQueue.enqueue(ctx, key, sid, vkey, title, thumb) }
                    Unit
                }
                val s = SubsPrefs.state.value
                val m = s.queueModel
                val warn = if (s.queueEngine != "groq" && m.bigRam) ModelManager.ramWarning(ctx, m) else null
                if (warn != null) ramAsk = warn to go else go()
            } else menuFor = j
        }
    }
    CompositionLocalProvider(LocalSubs provides state) { content() }
    ramAsk?.let { (msg, go) ->
        AlertDialog(onDismissRequest = { ramAsk = null }, title = { Text("Low free memory") }, text = { Text(msg) },
            confirmButton = { TextButton(onClick = { ramAsk = null; go() }) { Text("Queue anyway") } },
            dismissButton = { TextButton(onClick = { ramAsk = null }) { Text("Cancel") } })
    }
    menuFor?.let { j ->
        val st = j.st()
        AlertDialog(onDismissRequest = { menuFor = null }, title = { Text(j.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = { Text(statusLine(j)) },
            confirmButton = {
                Row {
                    if (st == SubJobState.FAILED || st == SubJobState.CANCELLED) TextButton(onClick = { menuFor = null; scope.launch { SubsQueue.retry(ctx, j.key) } }) { Text("Retry") }
                    if (st?.active == true) TextButton(onClick = { menuFor = null; scope.launch { SubsQueue.cancel(ctx, j.key) } }) { Text("Cancel") }
                    TextButton(onClick = { menuFor = null; scope.launch { SubsQueue.remove(ctx, j.key) } }) { Text("Remove") }
                }
            },
            dismissButton = { TextButton(onClick = { menuFor = null; onOpenTab() }) { Text("Subtitles tab") } })
    }
}

/** "Recognising chunk 12 of 80 · 15% · ~40 min left · Small" */
fun statusLine(j: SubJobEntity): String {
    val job = j.toJob()
    val pct = job.progress?.let { "${(it * 100).toInt()}%" }
    val model = engineShort(j.engine) + if (j.translate) " · to English" else " · original language"
    return when (job.state) {
        SubJobState.QUEUED -> listOfNotNull("Queued", pct?.takeIf { j.chunksDone > 0 }?.let { "$it done" }, model).joinToString(" · ")
        SubJobState.RUNNING -> listOfNotNull(j.stage.ifBlank { "Starting" }, pct, j.etaMs.takeIf { it > 0 }?.let { SubQueueRules.fmtEta(it) }, model).joinToString(" · ")
        SubJobState.READY -> listOfNotNull("Ready", j.language, model).joinToString(" · ")
        SubJobState.FAILED -> "Failed: ${j.error ?: "unknown error"}"
        SubJobState.CANCELLED -> "Cancelled"
    }
}

fun SubsQueue.tap(s: SubJobState?) = SubQueueRules.tap(s)

/** The Subtitles tab: every queued, running, finished and failed video with its progress. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubtitlesScreen(jobs: List<SubJobEntity>, onBack: () -> Unit, onOpen: (SubJobEntity) -> Unit, onRetry: (SubJobEntity) -> Unit,
                    onCancel: (SubJobEntity) -> Unit, onRemove: (SubJobEntity) -> Unit, onModels: () -> Unit) {
    Scaffold(topBar = {
        TopAppBar(title = { Text("Subtitles") }, navigationIcon = { TextButton(onClick = onBack) { Text("Back") } },
            actions = { TextButton(onClick = onModels) { Text("Model") } })
    }) { pad ->
        if (jobs.isEmpty()) Box(Modifier.padding(pad).fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text("No subtitles yet. Tap the subtitles icon on a video to generate them in the background, then watch with them ready.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val order = listOf(SubJobState.RUNNING, SubJobState.QUEUED, SubJobState.FAILED, SubJobState.READY, SubJobState.CANCELLED)
            items(jobs.sortedWith(compareBy({ order.indexOf(it.st()) }, { -it.createdAt })), key = { it.key }) { j -> SubJobCard(j, onOpen, onRetry, onCancel, onRemove) }
        }
    }
}

@Composable
private fun SubJobCard(j: SubJobEntity, onOpen: (SubJobEntity) -> Unit, onRetry: (SubJobEntity) -> Unit, onCancel: (SubJobEntity) -> Unit, onRemove: (SubJobEntity) -> Unit) {
    val st = j.st()
    val job = j.toJob()
    Card(Modifier.fillMaxWidth().clickable { onOpen(j) }.testTag("subjob-${st?.name}")) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.Top) {
            Box(Modifier.width(112.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.12f))) {
                if (j.thumbnail == null) Icon(androidx.compose.material.icons.Icons.Filled.PlayArrow, null, Modifier.align(Alignment.Center), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                if (j.thumbnail != null) AsyncImage(j.thumbnail, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                Box(Modifier.align(Alignment.TopEnd).padding(3.dp).size(26.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                    SubsGlyph(j, st, Color.White, 15)
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(j.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val (label, color) = when (st) {
                    SubJobState.RUNNING -> "Generating" to SubsAmber.copy(red = 0.85f, green = 0.6f)
                    SubJobState.QUEUED -> "Queued" to MaterialTheme.colorScheme.onSurfaceVariant
                    SubJobState.READY -> "Ready to watch" to Color(0xFF2E7D32)
                    SubJobState.FAILED -> "Failed" to MaterialTheme.colorScheme.error
                    else -> "Cancelled" to MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text(label, style = MaterialTheme.typography.labelLarge, color = color)
                if (st == SubJobState.RUNNING || (st == SubJobState.QUEUED && j.chunksDone > 0)) {
                    val p = job.progress
                    if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                    else LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
                }
                Text(statusLine(j), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row {
                    when (st) {
                        SubJobState.FAILED, SubJobState.CANCELLED -> TextButton(onClick = { onRetry(j) }) { Text("Retry") }
                        SubJobState.QUEUED, SubJobState.RUNNING -> TextButton(onClick = { onCancel(j) }) { Text("Cancel") }
                        SubJobState.READY -> TextButton(onClick = { onOpen(j) }) { Text("Watch") }
                        null -> {}
                    }
                    TextButton(onClick = { onRemove(j) }) { Text("Remove") }
                }
            }
        }
    }
}

/** Model picker for the queue (its own choice, separate from live subtitles). */
@Composable
fun QueueModelDialog(onDismiss: () -> Unit, onMessage: (String) -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Model for generating subtitles") },
        text = { Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) { QueueModelList(onMessage) } },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } })
}


/** Details page chip, next to Watch later: same toggle behaviour as the card icon. */
@Composable
fun SubsDetailsChip(key: String, sourceId: Long, videoKey: String, title: String, thumb: String?) {
    val s = LocalSubs.current
    val j = s.jobs[key]
    val st = j.st()
    val label = when (st) {
        null, SubJobState.CANCELLED -> "Generate subs"
        SubJobState.QUEUED -> "Subs queued"
        SubJobState.RUNNING -> "Subs ${((j!!.toJob().progress ?: 0f) * 100).toInt()}%"
        SubJobState.READY -> "Subs ready"
        SubJobState.FAILED -> "Subs failed"
    }
    FilterChip(selected = st != null && st != SubJobState.CANCELLED, onClick = { s.onTap(key, sourceId, videoKey, title, thumb) },
        leadingIcon = { SubsGlyph(j, st, MaterialTheme.colorScheme.onSurfaceVariant, 18) }, label = { Text(label) },
        modifier = Modifier.testTag("subs-chip"))
}
