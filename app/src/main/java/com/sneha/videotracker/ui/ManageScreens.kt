package com.sneha.videotracker.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.sneha.videotracker.data.NetworkEntity
import com.sneha.videotracker.data.SourceEntity
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourcesScreen(vm: MainViewModel, onBack: () -> Unit, onAdd: () -> Unit, snackbar: SnackbarHostState) {
    val sources by vm.sources.collectAsStateWithLifecycle()
    val networks by vm.networks.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf<SourceEntity?>(null) }
    var studioFor by remember { mutableStateOf<SourceEntity?>(null) }
    studioFor?.let { s -> StudioFilterDialog(vm, s, onDismiss = { studioFor = null }) }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Sources") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Back") } })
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
                                when (s.type) { "FEED" -> "Feed"; "GAMMA" -> "Site video search"; else -> "Page scan (no feed found)" },
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            s.lastError?.let { err ->
                                Text("Last refresh failed: ${err.lineSequence().first()}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                                if (com.sneha.videotracker.core.BrowserNeeded.isMarked(err))
                                    TextButton(onClick = { vm.openBrowser(s.fetchUrl, s.id) }, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("Open in browser") }
                                CopyErrorButton(err, s.name)
                            }
                            NetworkPicker(networks, s.networkId, { vm.setSourceNetwork(s.id, it) })
                            TextButton(onClick = { studioFor = s }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                                Text(if (s.studioTerms.isEmpty()) "Studios / sites: all" else "Studios / sites: ${s.studioFilter}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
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
            text = { Text("Its videos (including favourites) will be removed from the app.") },
            confirmButton = { TextButton(onClick = { vm.removeSource(s.id); confirmDelete = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworksScreen(vm: MainViewModel, onBack: () -> Unit) {
    val networks by vm.networks.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<NetworkEntity?>(null) }
    var creating by remember { mutableStateOf(false) }

    if (creating || editing != null) {
        BackHandler { creating = false; editing = null }
        NetworkEditor(vm, editing, onDone = { creating = false; editing = null })
        return
    }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Networks") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Back") } })
        },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { creating = true }, icon = { Icon(Icons.Filled.Add, null) }, text = { Text("New network") }) },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (networks.isEmpty()) item {
                Text("A network groups several sources (for example all the sites of one studio) under one name and logo. " +
                    "Networks show up in the left menu with their own videos and favourites.", Modifier.padding(16.dp))
            }
            items(networks, key = { it.id }) { n ->
                val members = sources.filter { it.networkId == n.id }
                Card(Modifier.fillMaxWidth().clickable { editing = n }) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Logo(n.logoUrl, n.name, 48.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(n.name, style = MaterialTheme.typography.titleMedium)
                            Text(if (members.isEmpty()) "No sources" else members.joinToString { it.name },
                                style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Icon(Icons.Filled.Edit, "Edit")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NetworkEditor(vm: MainViewModel, existing: NetworkEntity?, onDone: () -> Unit) {
    val sources by vm.sources.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf(existing?.name.orEmpty()) }
    var logo by remember { mutableStateOf(existing?.logoUrl) }
    var members by remember { mutableStateOf(sources.filter { existing != null && it.networkId == existing.id }.map { it.id }.toSet()) }
    var candidates by remember { mutableStateOf<List<String>>(emptyList()) }
    var confirmDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { vm.importLogo(uri)?.let { logo = it } }
    }
    LaunchedEffect(members) { candidates = vm.logoCandidates(existing?.id, members) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (existing == null) "New network" else "Edit network") },
                navigationIcon = { IconButton(onClick = onDone) { Icon(Icons.Filled.Close, "Cancel") } },
                actions = {
                    if (existing != null) IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "Delete network") }
                    TextButton(enabled = name.isNotBlank(), onClick = { vm.saveNetwork(existing, name, logo, members); onDone() }) { Text("Save") }
                },
            )
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Logo(logo, name.ifBlank { "?" }, 64.dp)
                    Spacer(Modifier.width(16.dp))
                    OutlinedTextField(name, { name = it }, label = { Text("Network name") }, singleLine = true, modifier = Modifier.weight(1f))
                }
            }
            item {
                Text("Logo", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                Text("Pick a site icon or a video thumbnail, or choose an image from your gallery.", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("From gallery") }
                    if (logo != null) TextButton(onClick = { logo = null }) { Text("No logo") }
                }
                Spacer(Modifier.height(8.dp))
                if (candidates.isEmpty()) Text("Add sources below to get logo suggestions.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(candidates) { url ->
                        val isFavicon = url.contains("s2/favicons")
                        AsyncImage(
                            url, null, contentScale = ContentScale.Crop,
                            modifier = Modifier.height(64.dp).width(if (isFavicon) 64.dp else 112.dp).clip(RoundedCornerShape(8.dp))
                                .border(if (logo == url) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(8.dp))
                                .clickable { logo = url },
                        )
                    }
                }
            }
            item { Text("Sources in this network", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp)) }
            if (sources.isEmpty()) item { Text("Add some sources first.", style = MaterialTheme.typography.bodySmall) }
            items(sources, key = { it.id }) { s ->
                Row(Modifier.fillMaxWidth().clickable { members = if (s.id in members) members - s.id else members + s.id }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = s.id in members, onCheckedChange = { members = if (it) members + s.id else members - s.id })
                    Column(Modifier.weight(1f)) {
                        Text(s.name)
                        Text(s.inputUrl, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    if (confirmDelete && existing != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${existing.name}?") },
            text = { Text("Its sources and videos stay in the app; they just won't be grouped any more.") },
            confirmButton = { TextButton(onClick = { vm.deleteNetwork(existing.id); confirmDelete = false; onDone() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

/** Copies the full error (with diagnostics) so it can be pasted into a chat. */
@Composable
fun CopyErrorButton(error: String, label: String) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val context = androidx.compose.ui.platform.LocalContext.current
    TextButton(onClick = {
        clipboard.setText(androidx.compose.ui.text.AnnotatedString("Video Tracker ${com.sneha.videotracker.BuildConfig.VERSION_NAME} – $label\n$error"))
        android.widget.Toast.makeText(context, "Error details copied", android.widget.Toast.LENGTH_SHORT).show()
    }, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("Copy error details") }
}

/** Pick which studios a source keeps: tap studios found in its videos, or type names (comma-separated, partial names match). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StudioFilterDialog(vm: MainViewModel, source: SourceEntity, onDismiss: () -> Unit) {
    val seen by remember(source.id) { vm.studiosFor(source.id) }.collectAsStateWithLifecycle(emptyList())
    var text by remember(source.id) { mutableStateOf(source.studioFilter.orEmpty()) }
    val terms = com.sneha.videotracker.data.studioTerms(text)
    fun toggle(name: String) {
        val list = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        text = (if (list.any { it.equals(name, true) }) list.filterNot { it.equals(name, true) } else list + name).joinToString(", ")
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Studios / sites for ${source.name}") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                Text("Only videos from these studios or sub-sites are shown for this source. Leave empty to show all.", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("Studio names, comma-separated") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                if (seen.isEmpty()) Text("No studios found yet. Refresh or load older videos to discover them.", style = MaterialTheme.typography.bodySmall)
                else {
                    Text("Found in this source (latest pages)", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(4.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        seen.forEach { st ->
                            FilterChip(
                                selected = terms.any { it in st.studio.lowercase() },
                                onClick = { toggle(st.studio) },
                                label = { Text("${st.studio} (${st.count})", maxLines = 1) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { vm.setStudioFilter(source.id, text); onDismiss() }) { Text("Save") } },
        dismissButton = {
            Row {
                TextButton(onClick = { vm.setStudioFilter(source.id, null); onDismiss() }) { Text("Show all") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
