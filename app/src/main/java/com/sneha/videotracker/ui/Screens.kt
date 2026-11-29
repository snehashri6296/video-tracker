package com.sneha.videotracker.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.sneha.videotracker.data.SourceEntity
import com.sneha.videotracker.data.VideoWithSource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoTrackerApp(vm: MainViewModel, sharedUrl: String?, onSharedUrlConsumed: () -> Unit) {
    var showSources by rememberSaveable { mutableStateOf(false) }
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var addPrefill by remember { mutableStateOf("") }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(sharedUrl) {
        if (sharedUrl != null) { addPrefill = sharedUrl; showAdd = true; onSharedUrlConsumed() }
    }
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }

    if (showSources) {
        BackHandler { showSources = false }
        SourcesScreen(vm, onBack = { showSources = false }, onAdd = { addPrefill = ""; showAdd = true }, snackbar)
    } else {
        FeedScreen(vm, onOpenSources = { showSources = true }, onAdd = { addPrefill = ""; showAdd = true }, snackbar)
    }
    if (showAdd) AddSourceDialog(vm, addPrefill, onDismiss = { showAdd = false; vm.addError.value = null })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FeedScreen(vm: MainViewModel, onOpenSources: () -> Unit, onAdd: () -> Unit, snackbar: SnackbarHostState) {
    val videos by vm.videos.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    val selected by vm.selectedSource.collectAsStateWithLifecycle()
    val newOnly by vm.newOnly.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val context = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Video Tracker") },
                actions = {
                    IconButton(onClick = vm::refresh) { Icon(Icons.Filled.Refresh, "Refresh") }
                    IconButton(onClick = onOpenSources) { Icon(Icons.Filled.Settings, "Manage sources") }
                },
            )
        },
        floatingActionButton = { FloatingActionButton(onClick = onAdd) { Icon(Icons.Filled.Add, "Add source") } },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (sources.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item { FilterChip(selected = newOnly, onClick = { vm.newOnly.value = !newOnly }, label = { Text("New only") }) }
                    item { FilterChip(selected = selected == null, onClick = { vm.selectedSource.value = null }, label = { Text("All") }) }
                    items(sources, key = { it.id }) { s ->
                        FilterChip(
                            selected = selected == s.id,
                            onClick = { vm.selectedSource.value = if (selected == s.id) null else s.id },
                            label = { Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp)) },
                        )
                    }
                }
            }
            PullToRefreshBox(isRefreshing = refreshing, onRefresh = vm::refresh, modifier = Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (videos.isEmpty()) {
                        item {
                            Text(
                                when {
                                    sources.isEmpty() -> "Tap + to add a YouTube channel, RSS feed or website. Then pull down to check for new videos."
                                    newOnly -> "No new videos since the last refresh."
                                    else -> "No videos yet. Pull down to refresh."
                                },
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(24.dp),
                            )
                        }
                    }
                    items(videos, key = { "${it.video.sourceId}|${it.video.videoKey}" }) { v ->
                        VideoRow(v) { openLink(context, v.video.link) }
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoRow(item: VideoWithSource, onClick: () -> Unit) {
    val v = item.video
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.Top) {
            Box(
                Modifier.width(140.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (v.thumbnail != null) {
                    AsyncImage(model = v.thumbnail, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    Icon(Icons.Filled.PlayArrow, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (v.isNew) {
                    Text(
                        "NEW",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onError,
                        modifier = Modifier.align(Alignment.TopStart).padding(4.dp)
                            .background(MaterialTheme.colorScheme.error, RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(v.title, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Text(item.sourceName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    (if (v.publishedAt != null) "" else "Found ") +
                        DateUtils.getRelativeTimeSpanString(v.publishedAt ?: v.firstSeenAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourcesScreen(vm: MainViewModel, onBack: () -> Unit, onAdd: () -> Unit, snackbar: SnackbarHostState) {
    val sources by vm.sources.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf<SourceEntity?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Sources") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Back") } },
            )
        },
        floatingActionButton = { FloatingActionButton(onClick = onAdd) { Icon(Icons.Filled.Add, "Add source") } },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (sources.isEmpty()) item { Text("No sources yet.", Modifier.padding(16.dp)) }
            items(sources, key = { it.id }) { s ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(s.name, style = MaterialTheme.typography.titleSmall)
                            Text(s.inputUrl, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (s.type == "FEED") "Feed" else "Page scan (no feed found)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            s.lastError?.let { Text("Last refresh failed: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
                        }
                        IconButton(onClick = { confirmDelete = s }) { Icon(Icons.Filled.Delete, "Remove") }
                    }
                }
            }
        }
    }
    confirmDelete?.let { s ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Remove ${s.name}?") },
            text = { Text("Its videos will be removed from your feed.") },
            confirmButton = { TextButton(onClick = { vm.removeSource(s.id); confirmDelete = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun AddSourceDialog(vm: MainViewModel, prefill: String, onDismiss: () -> Unit) {
    var url by rememberSaveable { mutableStateOf(prefill) }
    val adding by vm.adding.collectAsStateWithLifecycle()
    val error by vm.addError.collectAsStateWithLifecycle()
    AlertDialog(
        onDismissRequest = { if (!adding) onDismiss() },
        title = { Text("Add a source") },
        text = {
            Column {
                Text("Paste a YouTube channel, RSS/Atom feed or website link.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = url, onValueChange = { url = it }, singleLine = true, enabled = !adding,
                    placeholder = { Text("https://www.youtube.com/@channel") },
                    isError = error != null, modifier = Modifier.fillMaxWidth(),
                )
                if (adding) { Spacer(Modifier.height(12.dp)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                error?.let { Spacer(Modifier.height(8.dp)); Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(enabled = !adding && url.isNotBlank(), onClick = { vm.addSource(url, onDismiss) }) { Text("Add") } },
        dismissButton = { TextButton(enabled = !adding, onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun openLink(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) { }
}
