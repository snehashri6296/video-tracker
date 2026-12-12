package com.sneha.videotracker.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import com.sneha.videotracker.BuildConfig
import com.sneha.videotracker.core.SecureDns
import com.sneha.videotracker.core.plugin.PluginManager
import com.sneha.videotracker.data.CardSize
import com.sneha.videotracker.data.LayoutMode
import com.sneha.videotracker.data.WatchedMode

/** Every preference in one place. Values live under the same keys as before, so saved settings carry over. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel, onBack: () -> Unit, onSources: () -> Unit, onNetworks: () -> Unit, onPlugins: () -> Unit, onStore: () -> Unit,
                   snackbar: SnackbarHostState) {
    val layout by vm.layout.collectAsStateWithLifecycle()
    val theme by vm.theme.collectAsStateWithLifecycle()
    val dns by vm.secureDns.collectAsStateWithLifecycle()
    val dlOn by vm.downloadsEnabled.collectAsStateWithLifecycle()
    val folder by vm.storeFolder.collectAsStateWithLifecycle()
    val apiKey by vm.driveApiKey.collectAsStateWithLifecycle()
    val storagePrefs by vm.storagePrefs.collectAsStateWithLifecycle()
    val storage by vm.storage.collectAsStateWithLifecycle()
    var confirmCookies by remember { mutableStateOf(false) }
    var confirmClean by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.refreshStorage() }

    @Composable fun Group(title: String) = Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp))
    @Composable fun Label(t: String) = Text(t, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
    @Composable fun Radio(text: String, selected: Boolean, onClick: () -> Unit) =
        Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = selected, onClick = null); Spacer(Modifier.width(12.dp)); Text(text); Spacer(Modifier.height(36.dp))
        }
    @Composable fun Switch(text: String, hint: String?, on: Boolean, onChange: (Boolean) -> Unit) =
        Row(Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(text); hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
            androidx.compose.material3.Switch(checked = on, onCheckedChange = null)
        }
    @Composable fun Nav(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, onClick: () -> Unit) =
        ListItem(headlineContent = { Text(text) }, leadingContent = { Icon(icon, null) }, trailingContent = { Icon(Icons.Filled.KeyboardArrowRight, null) },
            modifier = Modifier.clickable(onClick = onClick))

    Scaffold(
        topBar = { TopAppBar(title = { Text("Settings") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Back") } }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            val subs by com.sneha.videotracker.subs.SubsPrefs.state.collectAsStateWithLifecycle()
            val ctx = androidx.compose.ui.platform.LocalContext.current
            fun upd(f: (com.sneha.videotracker.subs.SubsSettings) -> com.sneha.videotracker.subs.SubsSettings) = com.sneha.videotracker.subs.SubsPrefs.update(ctx, f)
            Section("Sources and plugins", "Networks, sources, plugins, plugin store") {
                Nav(Icons.Filled.Edit, "Manage networks", onNetworks)
                Nav(Icons.Filled.Settings, "Manage sources", onSources)
                Nav(Icons.Filled.Build, "Plugins", onPlugins)
                Nav(Icons.Filled.ShoppingCart, "Plugin store", onStore)
                var f by remember(folder) { mutableStateOf(folder) }
                var k by remember(apiKey) { mutableStateOf(apiKey) }
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Spacer(Modifier.height(4.dp))
                    OutlinedTextField(f, { f = it }, label = { Text("Plugin store Drive folder (link or ID)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text("The folder must be shared as \"Anyone with the link: Viewer\". No sign-in is needed.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(k, { k = it }, label = { Text("Google API key (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row {
                        TextButton(onClick = { vm.saveStoreSettings(f, k); vm.messages.tryEmit("Plugin store saved") }) { Text("Save store settings") }
                        TextButton(onClick = { f = PluginManager.DEFAULT_STORE_FOLDER }) { Text("Reset folder") }
                    }
                }

            }
            Section("Layout", "Theme, grid or list, card size, endless scroll") {
                Label("Theme")
                listOf("system" to "Follow system", "light" to "Light", "dark" to "Dark").forEach { (k, l) -> Radio(l, theme == k) { vm.setTheme(k) } }
                Label("Layout")
                LayoutMode.entries.forEach { m -> Radio(m.label, layout.mode == m) { vm.setLayout(layout.copy(mode = m)) } }
                Label(if (layout.mode == LayoutMode.GRID) "Panel (card) size" else "Panel (thumbnail) size")
                CardSize.entries.forEach { s -> Radio(s.label, layout.size == s) { vm.setLayout(layout.copy(size = s)) } }
                Switch("Hide watched videos", null, layout.hideWatched) { vm.setLayout(layout.copy(hideWatched = it)) }
                Switch("Endless scroll", "Load the next page automatically at the end of the list. Image sources always do this.", layout.endlessScroll) { vm.setLayout(layout.copy(endlessScroll = it)) }

            }
            Section("Player", "Watched, downloads, background audio, picture-in-picture") {
                Label("Mark as watched")
                WatchedMode.entries.forEach { m -> Radio(m.label, layout.watchedMode == m) { vm.setLayout(layout.copy(watchedMode = m)) } }
                Switch("Download button", "Direct download of a playable file to Movies/VideoTracker", dlOn) { vm.setDownloadsEnabled(it) }
                Text("Save video sends the page link to the YTDLnis app (install it separately). It isn't affected by the switch above.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))

                Switch("Background audio", "Keep playing with a media notification when you leave the app", subs.backgroundAudio) { v -> upd { it.copy(backgroundAudio = v) } }
                Switch("Resume where I left off", "Start each video from where you stopped it", subs.resume) { v -> upd { it.copy(resume = v) } }
                Switch("Picture-in-picture", "Shrink the playing video into a small window when you go home", subs.pip) { v -> upd { it.copy(pip = v) } }

            }
            Section("Subtitles", if (subs.enabled) "On · ${if (subs.online) "online (Groq)" else "on phone"}" else "Off") {
                Switch("Live subtitles", "Subtitles for any spoken language in the app player (CC button). Not for videos played in the browser.", subs.enabled) { v -> upd { it.copy(enabled = v) } }
                Label("Engine")
                com.sneha.videotracker.subs.SubsMode.entries.forEach { m -> Radio(m.label, subs.mode == m) { upd { it.copy(mode = m) } } }
                var key by remember { mutableStateOf(subs.groqKey) }
                var showKey by remember { mutableStateOf(false) }
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(key, { key = it }, label = { Text("Groq API key") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        visualTransformation = if (showKey) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        trailingIcon = { TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide" else "Show") } })
                    Text("Free key at console.groq.com (API Keys). Online sends ~25 s audio pieces of the playing video to Groq (Whisper large-v3). Free tier limits apply.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row {
                        TextButton(onClick = { upd { it.copy(groqKey = key.trim()) }; vm.messages.tryEmit(if (key.isBlank()) "Groq key removed" else "Groq key saved") }) { Text("Save key") }
                        if (subs.groqKey.isNotBlank()) TextButton(onClick = { key = ""; upd { it.copy(groqKey = "") } }) { Text("Remove key") }
                    }
                }
                Label("Subtitle language")
                Radio("English (translate any language)", subs.translate) { upd { it.copy(translate = true) } }
                Radio("Original language (transcript)", !subs.translate) { upd { it.copy(translate = false) } }
                Label("Subtitle size")
                com.sneha.videotracker.subs.SubsSize.entries.forEach { z -> Radio(z.label, subs.size == z) { upd { it.copy(size = z) } } }
                Label("Offline model (downloaded once, not in the app)")
                ModelList { vm.messages.tryEmit(it) }
                var askModel by remember { mutableStateOf(false) }
                LaunchedEffect(subs.enabled, subs.mode, subs.groqKey.isBlank()) {
                    if (subs.enabled && !subs.online && com.sneha.videotracker.subs.ModelManager.installed(ctx).isEmpty() && com.sneha.videotracker.subs.ModelManager.downloads.value.isEmpty()) askModel = true
                }
                if (askModel) ModelPickerDialog({ askModel = false }) { vm.messages.tryEmit(it) }
                if (!com.sneha.videotracker.subs.WhisperJni.available) Text("This phone can't run offline subtitles (needs 64-bit ARMv8.2). Use Online.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp))
                TextButton(onClick = { com.sneha.videotracker.core.subs.SubtitleCache(java.io.File(ctx.filesDir, "subtitles")).clear(); vm.messages.tryEmit("Saved subtitles cleared") },
                    modifier = Modifier.padding(horizontal = 8.dp)) { Text("Clear saved subtitles") }

            }
            Section("Network", "Secure DNS, browser fallback") {
                Label("Secure DNS")
                SecureDns.Provider.entries.forEach { p -> Radio(p.label, dns == p) { vm.setSecureDns(p) } }
                Label("Browser fallback")
                Text("When a site blocks the app, open it in the browser screen from the source or the refresh message. The page and the site's cookies are reused for later refreshes until the site rejects them.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
                TextButton(onClick = { confirmCookies = true }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Clear site cookies") }

            }
            Section("Storage", "Cache and cleanup") {
                Text("The app keeps a row for every video it has seen, plus thumbnails and a short-lived browser cache. Favourites, Watch later and downloads are never removed automatically.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                val sizes = storage
                if (sizes == null) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(12.dp)); Text("Measuring…")
                    }
                } else {
                    val fmt = com.sneha.videotracker.data.AppStorage::formatSize
                    listOf(
                        Triple("Database", sizes.database, "${sizes.videos} video${if (sizes.videos == 1) "" else "s"}"),
                        Triple("Thumbnails", sizes.thumbnails, "Up to ${fmt(com.sneha.videotracker.data.AppStorage.THUMBNAIL_CACHE_BYTES)}"),
                        Triple("Page cache", sizes.httpCache, "Up to ${fmt(com.sneha.videotracker.data.AppStorage.HTTP_CACHE_BYTES)}"),
                        Triple("Browser cache", sizes.browserCache, ""),
                        Triple("Other", sizes.other, "Plugins, logos, cookies"),
                    ).forEach { (label, bytes, extra) ->
                        ListItem(headlineContent = { Text(label) }, trailingContent = { Text(fmt(bytes)) },
                            supportingContent = if (extra.isNotEmpty()) {{ Text(extra) }} else null)
                    }
                    ListItem(headlineContent = { Text("Total") }, trailingContent = { Text(fmt(sizes.total), style = MaterialTheme.typography.titleSmall) })
                }
                Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { vm.clearThumbnails() }) { Text("Clear thumbnails") }
                    TextButton(onClick = { vm.clearBrowserCache() }) { Text("Clear browser cache") }
                }
                TextButton(onClick = { confirmClean = true }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Clean old videos now") }
                Label("Keep videos for")
                listOf(14 to "14 days", 30 to "30 days", 60 to "60 days", 90 to "90 days", 180 to "6 months", 365 to "1 year", 0 to "No age limit").forEach { (d, l) ->
                    Radio(l, storagePrefs.pruneDays == d) { vm.setStoragePrefs(storagePrefs.copy(pruneDays = d)) }
                }
                Label("At most per source")
                listOf(100, 250, 500, 1000, 2000, 0).forEach { n ->
                    Radio(if (n == 0) "No cap" else "$n videos", storagePrefs.maxPerSource == n) { vm.setStoragePrefs(storagePrefs.copy(maxPerSource = n)) }
                }

            }
            Section("About and crash log", "Video Tracker ${BuildConfig.VERSION_NAME}") {
                ListItem(headlineContent = { Text("Video Tracker ${BuildConfig.VERSION_NAME}") }, supportingContent = { Text("Free software, GPL-3.0") })
                CrashLogView { vm.messages.tryEmit(it) }
            }
        }
    }
    if (confirmCookies) AlertDialog(
        onDismissRequest = { confirmCookies = false },
        title = { Text("Clear site cookies?") },
        text = { Text("Sites that needed the browser will ask for it again on the next refresh.") },
        confirmButton = { TextButton(onClick = { confirmCookies = false; vm.clearSiteCookies() }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { confirmCookies = false }) { Text("Cancel") } },
    )
    if (confirmClean) AlertDialog(
        onDismissRequest = { confirmClean = false },
        title = { Text("Clean old videos?") },
        text = {
            val p = storagePrefs
            val age = if (p.pruneDays <= 0) "any age" else "older than ${p.pruneDays} days"
            val cap = if (p.maxPerSource <= 0) "no per-source cap" else "beyond ${p.maxPerSource} per source"
            Text("Removes videos that are $age, or $cap. Favourites, Watch later and downloads are kept.")
        },
        confirmButton = { TextButton(onClick = { confirmClean = false; vm.cleanOldVideos() }) { Text("Clean") } },
        dismissButton = { TextButton(onClick = { confirmClean = false }) { Text("Cancel") } },
    )
}
