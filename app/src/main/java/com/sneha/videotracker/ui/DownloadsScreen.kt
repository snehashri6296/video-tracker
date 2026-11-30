package com.sneha.videotracker.ui

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import coil.compose.AsyncImage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(vm: MainViewModel, onMenu: () -> Unit) {
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val playing by vm.playingDownload.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var confirm by remember { mutableStateOf<DownloadInfo?>(null) }

    playing?.let { d ->
        OfflinePlayer(d, onClose = { vm.playingDownload.value = null })
        return
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Downloads") },
                navigationIcon = { IconButton(onClick = onMenu) { Icon(Icons.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (downloads.isEmpty()) item {
                Text("Nothing downloaded yet. Use Download or Save video on a video's details screen.",
                    Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(downloads, key = { it.entity.id }) { d ->
                Card(Modifier.fillMaxWidth().clickable(enabled = d.done) { vm.playingDownload.value = d }) {
                    Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(120.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center) {
                            Icon(AppIcons.Download, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            d.entity.thumbnail?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                            if (d.done) Icon(Icons.Filled.PlayArrow, "Play", tint = Color.White,
                                modifier = Modifier.size(36.dp).background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(18.dp)))
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(d.entity.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val size = if (d.total > 0) Formatter.formatShortFileSize(context, d.total) else null
                            when {
                                d.done -> Text("Downloaded${size?.let { " · $it" } ?: ""} · tap to play", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary)
                                d.failed -> Text(if (d.status == -1) "File removed" else "Download failed${d.error?.let { ": $it" } ?: ""}", maxLines = 3, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error)
                                d.percent != null -> {
                                    Text("${"%.0f".format(d.percent)}%", style = MaterialTheme.typography.bodySmall)
                                    Spacer(Modifier.height(4.dp))
                                    LinearProgressIndicator(progress = { d.percent / 100f }, modifier = Modifier.fillMaxWidth())
                                }
                                else -> {
                                    Text("${Formatter.formatShortFileSize(context, d.bytes)}${size?.let { " of $it" } ?: ""}", style = MaterialTheme.typography.bodySmall)
                                    Spacer(Modifier.height(4.dp))
                                    if (d.total > 0) LinearProgressIndicator(progress = { d.bytes.toFloat() / d.total }, modifier = Modifier.fillMaxWidth())
                                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                                }
                            }
                        }
                        IconButton(onClick = { confirm = d }) { Icon(Icons.Filled.Delete, "Delete") }
                    }
                }
            }
        }
    }
    confirm?.let { d ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Delete download?") },
            text = { Text(if (d.done) "The file will be deleted from your phone." else "The download will be cancelled.") },
            confirmButton = { TextButton(onClick = { vm.deleteDownload(d); confirm = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OfflinePlayer(d: DownloadInfo, onClose: () -> Unit) {
    val context = LocalContext.current
    val player = remember(d.entity.id) { buildPlayer(context) }
    var fullscreen by remember { mutableStateOf(false) }
    DisposableEffect(player) {
        d.localUri?.let { player.setMediaItem(MediaItem.fromUri(it)); player.prepare(); player.play() }
        onDispose { player.release() }
    }
    FullscreenEffect(fullscreen)
    BackHandler { if (fullscreen) fullscreen = false else onClose() }
    if (fullscreen) {
        Box(Modifier.fillMaxSize().background(Color.Black)) { PlayerSurface(player, true) { fullscreen = false } }
        return
    }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(d.entity.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Filled.ArrowBack, "Back") } })
        },
    ) { pad ->
        Column(Modifier.padding(pad)) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)) { PlayerSurface(player, false) { fullscreen = true } }
            Text("Playing offline from your phone.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
