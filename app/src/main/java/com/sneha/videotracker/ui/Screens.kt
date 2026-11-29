package com.sneha.videotracker.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sneha.videotracker.data.CardSize
import com.sneha.videotracker.data.LayoutMode
import com.sneha.videotracker.data.NetworkEntity
import kotlinx.coroutines.launch

private enum class Page { FEED, SOURCES, NETWORKS }

@Composable
fun VideoTrackerApp(vm: MainViewModel, sharedUrl: String?, onSharedUrlConsumed: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(Page.FEED) }
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var addPrefill by remember { mutableStateOf("") }
    val snackbar = remember { SnackbarHostState() }
    val openKey by vm.openVideoKey.collectAsStateWithLifecycle()

    LaunchedEffect(sharedUrl) {
        if (sharedUrl != null) { addPrefill = sharedUrl; showAdd = true; onSharedUrlConsumed() }
    }
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }
    val openAdd = { addPrefill = ""; showAdd = true }

    when {
        openKey != null -> DetailsScreen(vm, onBack = vm::closeVideo)
        page == Page.SOURCES -> { BackHandler { page = Page.FEED }; SourcesScreen(vm, onBack = { page = Page.FEED }, onAdd = openAdd, snackbar) }
        page == Page.NETWORKS -> { BackHandler { page = Page.FEED }; NetworksScreen(vm, onBack = { page = Page.FEED }) }
        else -> MainShell(vm, snackbar, onAdd = openAdd, onSources = { page = Page.SOURCES }, onNetworks = { page = Page.NETWORKS })
    }
    if (showAdd) AddSourceDialog(vm, addPrefill, onDismiss = { showAdd = false; vm.addError.value = null })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainShell(vm: MainViewModel, snackbar: SnackbarHostState, onAdd: () -> Unit, onSources: () -> Unit, onNetworks: () -> Unit) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val section by vm.section.collectAsStateWithLifecycle()
    val networks by vm.networks.collectAsStateWithLifecycle()
    val favorites by vm.favorites.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
    BackHandler(enabled = !drawer.isOpen && section != Section.All) { vm.go(Section.All) }

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ModalDrawerSheet(Modifier.widthIn(max = 320.dp)) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                    Text("Video Tracker", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(16.dp))
                    fun pick(s: Section) { vm.go(s); scope.launch { drawer.close() } }
                    NavigationDrawerItem(icon = { Icon(Icons.Filled.Home, null) }, label = { Text("All videos") },
                        selected = section == Section.All, onClick = { pick(Section.All) })
                    NavigationDrawerItem(icon = { Icon(Icons.Filled.Favorite, null) }, label = { Text("Favourites") },
                        badge = { if (favorites.isNotEmpty()) Text("${favorites.size}") },
                        selected = section == Section.Favorites, onClick = { pick(Section.Favorites) })
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Text("Networks", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    if (networks.isEmpty()) {
                        Text("Group your sources into networks to browse them here.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
                    }
                    networks.forEach { n ->
                        val favCount = favorites.count { it.networkId == n.id }
                        NavigationDrawerItem(
                            icon = { Logo(n.logoUrl, n.name, 28.dp) },
                            label = { Text(n.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            badge = { Text("${sources.count { it.networkId == n.id }} src" + if (favCount > 0) " · ♥$favCount" else "") },
                            selected = (section as? Section.Network)?.id == n.id,
                            onClick = { pick(Section.Network(n.id)) },
                        )
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    NavigationDrawerItem(icon = { Icon(Icons.Filled.Edit, null) }, label = { Text("Manage networks") },
                        selected = false, onClick = { scope.launch { drawer.close() }; onNetworks() })
                    NavigationDrawerItem(icon = { Icon(Icons.Filled.Settings, null) }, label = { Text("Manage sources") },
                        selected = false, onClick = { scope.launch { drawer.close() }; onSources() })
                    Spacer(Modifier.height(16.dp))
                }
            }
        },
    ) {
        FeedScreen(vm, snackbar, onMenu = { scope.launch { drawer.open() } }, onAdd = onAdd, networks = networks)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FeedScreen(vm: MainViewModel, snackbar: SnackbarHostState, onMenu: () -> Unit, onAdd: () -> Unit, networks: List<NetworkEntity>) {
    val groups by vm.groups.collectAsStateWithLifecycle()
    val chipSources by vm.chipSources.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    val section by vm.section.collectAsStateWithLifecycle()
    val tab by vm.networkTab.collectAsStateWithLifecycle()
    val selected by vm.selectedSource.collectAsStateWithLifecycle()
    val newOnly by vm.newOnly.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val layout by vm.layout.collectAsStateWithLifecycle()
    val network = (section as? Section.Network)?.let { s -> networks.firstOrNull { it.id == s.id } }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onMenu) { Icon(Icons.Filled.Menu, "Menu") } },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (network != null) { Logo(network.logoUrl, network.name, 30.dp); Spacer(Modifier.width(10.dp)) }
                        Text(when (section) { Section.All -> "Video Tracker"; Section.Favorites -> "Favourites"; is Section.Network -> network?.name ?: "Network" },
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                actions = {
                    IconButton(onClick = vm::refresh) { Icon(Icons.Filled.Refresh, "Refresh") }
                    LayoutMenu(vm)
                },
            )
        },
        floatingActionButton = { if (section != Section.Favorites) FloatingActionButton(onClick = onAdd) { Icon(Icons.Filled.Add, "Add source") } },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (section is Section.Network) {
                TabRow(selectedTabIndex = tab) {
                    Tab(selected = tab == 0, onClick = { vm.networkTab.value = 0 }, text = { Text("Videos") })
                    Tab(selected = tab == 1, onClick = { vm.networkTab.value = 1 }, text = { Text("Favourites") })
                }
            }
            val showChips = section == Section.All || (section is Section.Network && tab == 0)
            if (showChips && chipSources.isNotEmpty()) {
                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { FilterChip(selected = newOnly, onClick = { vm.newOnly.value = !newOnly }, label = { Text("New only") }) }
                    item { FilterChip(selected = selected == null, onClick = { vm.selectedSource.value = null }, label = { Text("All") }) }
                    items(chipSources, key = { it.id }) { s ->
                        FilterChip(
                            selected = selected == s.id,
                            onClick = { vm.selectedSource.value = if (selected == s.id) null else s.id },
                            label = { Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp)) },
                        )
                    }
                }
            }
            PullToRefreshBox(isRefreshing = refreshing, onRefresh = vm::refresh, modifier = Modifier.fillMaxSize()) {
                VideoCollection(
                    groups = groups,
                    layout = layout,
                    empty = when {
                        sources.isEmpty() -> "Tap + to add a YouTube channel, RSS feed or website. Then pull down to check for new videos."
                        section == Section.Favorites || tab == 1 -> "No favourites yet. Tap the heart on a video to save it here."
                        section is Section.Network && chipSources.isEmpty() -> "This network has no sources yet. Add some under Manage networks."
                        newOnly -> "No new videos since the last refresh."
                        else -> "No videos yet. Pull down to refresh."
                    },
                    onOpen = vm::open,
                    onFavorite = { vm.toggleFavorite(it.video) },
                )
            }
        }
    }
}

@Composable
private fun LayoutMenu(vm: MainViewModel) {
    val layout by vm.layout.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, "Layout options") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text("Layout", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            LayoutMode.entries.forEach { m ->
                DropdownMenuItem(
                    text = { Text(m.label) },
                    leadingIcon = { RadioButton(selected = layout.mode == m, onClick = null) },
                    onClick = { vm.setLayout(layout.copy(mode = m)) },
                )
            }
            HorizontalDivider()
            Text(if (layout.mode == LayoutMode.GRID) "Card size" else "Thumbnail size", style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            CardSize.entries.forEach { s ->
                DropdownMenuItem(
                    text = { Text(s.label) },
                    leadingIcon = { RadioButton(selected = layout.size == s, onClick = null) },
                    onClick = { vm.setLayout(layout.copy(size = s)) },
                )
            }
        }
    }
}

@Composable
fun NetworkPicker(networks: List<NetworkEntity>, selected: Long?, onSelect: (Long?) -> Unit, prefix: String = "Network") {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, contentPadding = PaddingValues(horizontal = 4.dp)) {
            Text("$prefix: ${networks.firstOrNull { it.id == selected }?.name ?: "None"} ▾", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("None") }, onClick = { open = false; onSelect(null) })
            networks.forEach { n ->
                DropdownMenuItem(text = { Text(n.name) }, leadingIcon = { Logo(n.logoUrl, n.name, 24.dp) }, onClick = { open = false; onSelect(n.id) })
            }
        }
    }
}

@Composable
private fun AddSourceDialog(vm: MainViewModel, prefill: String, onDismiss: () -> Unit) {
    var url by rememberSaveable { mutableStateOf(prefill) }
    val adding by vm.adding.collectAsStateWithLifecycle()
    val error by vm.addError.collectAsStateWithLifecycle()
    val networks by vm.networks.collectAsStateWithLifecycle()
    val section by vm.section.collectAsStateWithLifecycle()
    var networkId by remember { mutableStateOf((section as? Section.Network)?.id) }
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
                if (networks.isNotEmpty()) NetworkPicker(networks, networkId, { networkId = it }, "Add to network")
                if (adding) { Spacer(Modifier.height(12.dp)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                error?.let { Spacer(Modifier.height(8.dp)); Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(enabled = !adding && url.isNotBlank(), onClick = { vm.addSource(url, networkId, onDismiss) }) { Text("Add") } },
        dismissButton = { TextButton(enabled = !adding, onClick = onDismiss) { Text("Cancel") } },
    )
}
