package com.sneha.videotracker.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sneha.videotracker.subs.ModelManager
import com.sneha.videotracker.subs.SubsPrefs
import com.sneha.videotracker.subs.WhisperModel
import kotlinx.coroutines.launch

/** Offline speech models: pick the active one, download (progress, resumes), delete. Used in Settings and in the player prompt. */
@Composable
fun ModelList(onMessage: (String) -> Unit) {
    val ctx = LocalContext.current
    val settings by SubsPrefs.state.collectAsStateWithLifecycle()
    val downloads by ModelManager.downloads.collectAsStateWithLifecycle()
    var tick by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    Column {
        WhisperModel.entries.filter { it.live }.forEach { m ->
            val ready = remember(tick, downloads) { ModelManager.isReady(ctx, m) }
            val partial = remember(tick, downloads) { ModelManager.partialBytes(ctx, m) }
            val p = downloads[m]
            Row(Modifier.fillMaxWidth().clickable { SubsPrefs.update(ctx) { it.copy(model = m) } }.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = settings.model == m, onClick = null)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("${m.label} · ${m.sizeLabel}")
                    val sub = when {
                        p != null -> "Downloading ${(p * 100).toInt()}%"
                        ready -> "Installed" + if (settings.model == m) " · active" else ""
                        partial > 0 -> "Paused at ${(partial * 100 / m.bytes)}% (resumes)"
                        else -> "Not downloaded"
                    }
                    Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                }
                if (ready) TextButton(onClick = { ModelManager.delete(ctx, m); tick++; onMessage("${m.label.substringBefore(' ')} model deleted") }) { Text("Delete") }
                else if (p == null) TextButton(onClick = {
                    SubsPrefs.update(ctx) { it.copy(model = m) }
                    scope.launch {
                        runCatching { ModelManager.ensure(ctx, m) }
                            .onSuccess { onMessage("${m.label.substringBefore(' ')} model ready") }
                            .onFailure { onMessage(it.message ?: "Download failed") }
                        tick++
                    }
                }) { Text(if (partial > 0) "Resume" else "Download") }
            }
        }
        Row(Modifier.fillMaxWidth().clickable { SubsPrefs.update(ctx) { it.copy(mobileDownload = !it.mobileDownload) } }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Download on mobile data")
                Text("Off: models download only on Wi-Fi", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = settings.mobileDownload, onCheckedChange = null)
        }
    }
}

/** Asked when offline subtitles are on but no model is installed. */
@Composable
fun ModelPickerDialog(onDismiss: () -> Unit, onMessage: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pick an offline speech model") },
        text = {
            Column {
                Text("Offline subtitles run on your phone and need a one-time model download. Bigger is more accurate but slower.", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                ModelList(onMessage)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

/**
 * The "Generate subs" queue's model list: every model including the big ones, with size, estimated speed on a
 * Snapdragon 865, RAM warnings, and which can translate. Also the queue's engine (Groq when a key is set) and language.
 */
@Composable
fun QueueModelList(onMessage: (String) -> Unit) {
    val ctx = LocalContext.current
    val settings by SubsPrefs.state.collectAsStateWithLifecycle()
    val downloads by ModelManager.downloads.collectAsStateWithLifecycle()
    var tick by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    Column {
        Text("Language", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = settings.queueTranslate, onClick = { SubsPrefs.update(ctx) { it.copy(queueTranslate = true) } }, label = { Text("English (translate)") })
            FilterChip(selected = !settings.queueTranslate, onClick = { SubsPrefs.update(ctx) { it.copy(queueTranslate = false) } }, label = { Text("Original language") })
        }
        if (settings.queueTranslate) Text("For translating to English, Medium is the recommended choice.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        if (settings.groqKey.isNotBlank()) Row(Modifier.fillMaxWidth().clickable { SubsPrefs.update(ctx) { it.copy(queueGroq = !it.queueGroq) } }.padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Use Groq (online) instead")
                Text("Much faster; audio is uploaded in ~5 min pieces (under Groq's 25 MB limit)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = settings.queueGroq, onCheckedChange = null)
        }
        Text("On-phone model", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        WhisperModel.entries.forEach { m ->
            val ready = remember(tick, downloads) { ModelManager.isReady(ctx, m) }
            val p = downloads[m]
            val disabled = settings.queueGroq && settings.groqKey.isNotBlank()
            Row(Modifier.fillMaxWidth().clickable(enabled = !disabled) { SubsPrefs.update(ctx) { it.copy(queueModel = m) } }.padding(horizontal = 16.dp, vertical = 4.dp)
                .testTag("queue-model-${m.name}"), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = settings.queueModel == m && !disabled, onClick = null, enabled = !disabled)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("${m.label} · ${m.sizeLabel}")
                    Text(m.speedLabel + " (est. on Snapdragon 865) · ~${"%.1f".format(m.ramMb / 1024.0)} GB RAM" +
                        (if (ready) " · installed" else if (p != null) " · downloading ${(p * 100).toInt()}%" else ""),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!m.canTranslate) Text("Original language only (no translation)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                    if (m.note.isNotEmpty()) Text(m.note, style = MaterialTheme.typography.bodySmall, color = if (m.bigRam) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                }
                if (ready) TextButton(onClick = { ModelManager.delete(ctx, m); tick++ }) { Text("Delete") }
                else if (p == null) TextButton(onClick = {
                    scope.launch { runCatching { ModelManager.ensure(ctx, m) }.onSuccess { onMessage("${m.short} model ready") }.onFailure { onMessage(it.message ?: "Download failed") }; tick++ }
                }) { Text("Download") }
            }
        }
        Text("Models download on first use (Wi-Fi only unless mobile data is allowed in Settings > Subtitles).", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
    }
}
