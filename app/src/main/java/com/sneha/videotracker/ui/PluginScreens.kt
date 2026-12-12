package com.sneha.videotracker.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sneha.videotracker.core.plugin.PluginManager
import com.sneha.videotracker.core.plugin.PluginOffer

/** Installed plugins: enable/disable, last error, remove; add by URL or index; update check. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginsScreen(vm: MainViewModel, onBack: () -> Unit, onStore: () -> Unit, snackbar: SnackbarHostState) {
    val installed by vm.installedPlugins.collectAsStateWithLifecycle()
    val rejected by vm.rejectedPlugins.collectAsStateWithLifecycle()
    val busy by vm.pluginBusy.collectAsStateWithLifecycle()
    val offers by vm.indexOffers.collectAsStateWithLifecycle()
    val indexes by vm.indexUrls.collectAsStateWithLifecycle()
    var showAdd by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf<String?>(null) }
    var editSettings by remember { mutableStateOf<com.sneha.videotracker.core.plugin.SitePlugin?>(null) }
    LaunchedEffect(Unit) { vm.reloadPlugins() }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Plugins") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = vm::checkPluginUpdates, enabled = busy == null) { Icon(Icons.Filled.Refresh, "Check for updates") }
                    IconButton(onClick = onStore) { Icon(Icons.Filled.ShoppingCart, "Plugin store") }
                })
        },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { showAdd = true }, icon = { Icon(Icons.Filled.Add, null) }, text = { Text("Add by URL") }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            busy?.let { item { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text(it) } } }
            item {
                Text("Each site works through a plugin: a small rules file kept in this app's plugins folder. Nothing site-specific is built into the app, and plugins never contain code.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (installed.isEmpty()) item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("No plugins installed", style = MaterialTheme.typography.titleMedium)
                        Text("Sites other than RSS feeds and YouTube need their plugin.", style = MaterialTheme.typography.bodySmall)
                        Row { Button(onClick = vm::installRecommended, enabled = busy == null) { Text("Install recommended plugins") }; Spacer(Modifier.width(8.dp)); OutlinedButton(onClick = onStore) { Text("Open store") } }
                    }
                }
            }
            items(installed, key = { it.plugin.id }) { ip ->
                val p = ip.plugin
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(p.name, style = MaterialTheme.typography.titleMedium)
                                Text("v${p.version} · ${p.engine}" + (p.author?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(checked = ip.enabled, onCheckedChange = { vm.setPluginEnabled(p.id, it) })
                        }
                        p.description?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                        Text("Source: " + (ip.sourceUrl ?: "copied onto the phone"), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        ip.lastError?.let {
                            Text("Last error: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            CopyErrorButton(it, "Copy error details")
                        }
                        Row {
                            if (p.settings.isNotEmpty()) TextButton(onClick = { editSettings = p }) { Text("Settings") }
                            Spacer(Modifier.weight(1f)); TextButton(onClick = { confirmRemove = p.id }) { Text("Remove") }
                        }
                    }
                }
            }
            if (rejected.isNotEmpty()) {
                item { Text("Rejected files", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error) }
                items(rejected, key = { "rej:" + it.fileName }) { r ->
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(r.fileName, style = MaterialTheme.typography.bodyMedium)
                            Text(r.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            val available = offers.filter { o -> installed.none { it.plugin.id == o.id } }.distinctBy { it.id }
            if (available.isNotEmpty()) {
                item { Text("Available from your plugin indexes", style = MaterialTheme.typography.titleSmall) }
                items(available, key = { "off:" + it.id }) { o -> OfferRow(o, vm.storeStatus(o), busy == null) { vm.installOffer(o) } }
            }
            item {
                Text("Plugin indexes", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                indexes.forEach { u ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(u, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        IconButton(onClick = { vm.removeIndex(u) }) { Icon(Icons.Filled.Close, "Remove index") }
                    }
                }
                Text("Add an index by pasting its index.json link with Add by URL.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (showAdd) {
        var url by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { showAdd = false },
            title = { Text("Add plugin") },
            text = {
                Column {
                    Text("Paste a link to a .rse-plugin file, a plugin index (index.json), or a Google Drive file or folder.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(url, { url = it }, singleLine = true, label = { Text("Plugin or index URL") }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = { vm.installPluginUrl(url) { showAdd = false } }, enabled = url.isNotBlank() && busy == null) { Text("Add") } },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text("Cancel") } })
    }
    editSettings?.let { p ->
        val values = remember(p.id) { mutableStateMapOf<String, String>().apply { putAll(vm.pluginSettings(p.id)) } }
        AlertDialog(onDismissRequest = { editSettings = null },
            title = { Text("${p.name} settings") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Kept only on this phone (not in backups).", style = MaterialTheme.typography.bodySmall)
                    p.settings.forEach { st ->
                        OutlinedTextField(values[st.key].orEmpty(), { values[st.key] = it }, singleLine = true, label = { Text(st.label) },
                            visualTransformation = if (st.secret) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                            modifier = Modifier.fillMaxWidth())
                        st.help?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { vm.savePluginSettings(p.id, values.toMap()); editSettings = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { editSettings = null }) { Text("Cancel") } })
    }
    confirmRemove?.let { id ->
        AlertDialog(onDismissRequest = { confirmRemove = null }, title = { Text("Remove plugin?") },
            text = { Text("Sources for this site keep their videos but won't refresh until the plugin is installed again.") },
            confirmButton = { TextButton(onClick = { vm.removePlugin(id); confirmRemove = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } })
    }
}

@Composable
private fun OfferRow(o: PluginOffer, status: String, enabled: Boolean, onInstall: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(o.name, style = MaterialTheme.typography.titleMedium)
                Text("v${o.version}" + (o.sites.takeIf { it.isNotBlank() }?.let { " · ${it.removePrefix("https://").removePrefix("www.")}" } ?: ""),
                    style = MaterialTheme.typography.bodySmall)
                if (o.hosts.size > 1) Text("Covers ${o.hosts.size} site addresses", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (o.description.isNotBlank()) Text(o.description, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(8.dp))
            when (status) {
                PluginManager.STATUS_INSTALLED -> AssistChip(onClick = {}, label = { Text("Installed") }, leadingIcon = { Icon(Icons.Filled.Check, null, Modifier.size(16.dp)) })
                PluginManager.STATUS_UPDATE -> Button(onClick = onInstall, enabled = enabled) { Text("Update") }
                else -> Button(onClick = onInstall, enabled = enabled) { Text("Install") }
            }
        }
    }
}

/** Plugin store: every plugin in the configured public Google Drive folder. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoreScreen(vm: MainViewModel, onBack: () -> Unit, snackbar: SnackbarHostState) {
    val offers by vm.storeOffers.collectAsStateWithLifecycle()
    val loading by vm.storeLoading.collectAsStateWithLifecycle()
    val error by vm.storeError.collectAsStateWithLifecycle()
    val busy by vm.pluginBusy.collectAsStateWithLifecycle()
    val folder by vm.storeFolder.collectAsStateWithLifecycle()
    val apiKey by vm.driveApiKey.collectAsStateWithLifecycle()
    vm.installedPlugins.collectAsStateWithLifecycle() // recompose statuses after installs
    LaunchedEffect(Unit) { if (offers.isEmpty()) vm.loadStore() }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Plugin store") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Back") } })
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        PullToRefreshBox(isRefreshing = loading, onRefresh = vm::loadStore, modifier = Modifier.padding(pad).fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                busy?.let { item { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text(it) } } }
                item { Text("From Google Drive folder $folder", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                error?.let { e ->
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text("Couldn't load the store", style = MaterialTheme.typography.titleSmall)
                                Text(e, style = MaterialTheme.typography.bodySmall)
                                Row { TextButton(onClick = vm::loadStore) { Text("Try again") }; CopyErrorButton(e, "Copy error details") }
                            }
                        }
                    }
                }
                if (!loading && error == null && offers.isEmpty()) item { Text("No plugins in the store folder yet. Pull down to refresh.") }
                items(offers, key = { it.id }) { o -> OfferRow(o, vm.storeStatus(o), busy == null) { vm.installOffer(o) } }
            }
        }
    }
}

/** First run with no plugins: one tap installs the recommended set from the default index (nothing is bundled). */
@Composable
fun RecommendedPluginsDialog(vm: MainViewModel) {
    val show by vm.offerRecommended.collectAsStateWithLifecycle()
    if (!show) return
    AlertDialog(onDismissRequest = vm::dismissRecommended,
        title = { Text("Install recommended plugins?") },
        text = { Text("Video Tracker 3 reads each site through a downloadable plugin. Install the recommended set (the sites from earlier versions) from the plugin index on GitHub? Your existing sources resume once their plugin is installed.") },
        confirmButton = { TextButton(onClick = vm::installRecommended) { Text("Install") } },
        dismissButton = { TextButton(onClick = vm::dismissRecommended) { Text("Not now") } })
}
