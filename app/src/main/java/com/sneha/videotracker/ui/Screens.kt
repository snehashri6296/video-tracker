package com.sneha.videotracker.ui

import androidx.activity.compose.BackHandler
import androidx.compose.ui.window.Dialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import com.sneha.videotracker.data.SourceEntity
import com.sneha.videotracker.data.WatchedMode
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.launch

private enum class Page { FEED, SOURCES, NETWORKS, DOWNLOADS, PLUGINS, STORE, SETTINGS, SUBTITLES }

@Composable
fun VideoTrackerApp(vm: MainViewModel, sharedUrl: String?, onSharedUrlConsumed: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(Page.FEED) }
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var addPrefill by remember { mutableStateOf("") }
    val snackbar = remember { SnackbarHostState() }
    val openKey by vm.openVideoKey.collectAsStateWithLifecycle()
    val viewer by vm.viewer.collectAsStateWithLifecycle()
    val siteSearch by vm.siteSearch.collectAsStateWithLifecycle()

    LaunchedEffect(sharedUrl) {
        if (sharedUrl != null) { addPrefill = sharedUrl; showAdd = true; onSharedUrlConsumed() }
    }
    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }
    val browser = rememberLauncherForActivityResult(OpenInBrowser()) { vm.onBrowserResult(it) }
    LaunchedEffect(Unit) { vm.browserLaunch.collect { browser.launch(it) } }
    LaunchedEffect(Unit) {
        vm.browserPrompt.collect { req ->
            val r = snackbar.showSnackbar(req.message, actionLabel = "Open in browser", duration = SnackbarDuration.Long)
            if (r == SnackbarResult.ActionPerformed) vm.openBrowser(req.url, req.sourceId)
        }
    }
    BackupDialogs(vm)
    RecommendedPluginsDialog(vm)
    val openAdd = { addPrefill = ""; showAdd = true }

    SubsHost(vm, onOpenTab = { vm.closeVideo(); page = Page.SUBTITLES }) {
        when {
            openKey != null -> DetailsScreen(vm, onBack = vm::closeVideo)
            viewer != null -> {
                val v = viewer!!
                val groups by vm.groups.collectAsStateWithLifecycle()
                val canMore by vm.canLoadMore.collectAsStateWithLifecycle()
                val ss = siteSearch
                if (v.fromSearch && ss != null) ImageViewerScreen(vm, v, ss.items, ss.next != null, onLoadMore = vm::siteSearchMore, onBack = vm::closeViewer)
                else ImageViewerScreen(vm, v, groups.flatMap { it.videos }.distinctBy { "${it.video.sourceId}|${it.video.videoKey}" }, canMore,
                    onLoadMore = { vm.loadMore(quiet = true) }, onBack = vm::closeViewer)
            }
            siteSearch != null -> SiteSearchScreen(vm, siteSearch!!, snackbar)
            page == Page.SOURCES -> { BackHandler { page = Page.FEED }; SourcesScreen(vm, onBack = { page = Page.FEED }, onAdd = openAdd, snackbar) }
            page == Page.NETWORKS -> { BackHandler { page = Page.FEED }; NetworksScreen(vm, onBack = { page = Page.FEED }) }
            page == Page.SUBTITLES -> { BackHandler { page = Page.FEED }
                val jobs by vm.subJobs.collectAsStateWithLifecycle()
                var pickModel by remember { mutableStateOf(false) }
                val scopeS = rememberCoroutineScope()
                SubtitlesScreen(jobs.values.toList(), onBack = { page = Page.FEED }, onOpen = { vm.openSubJob(it) }, onRetry = { vm.subsRetry(it.key) },
                    onCancel = { vm.subsCancel(it.key) }, onRemove = { vm.subsRemove(it.key) }, onModels = { pickModel = true })
                if (pickModel) QueueModelDialog({ pickModel = false }) { m -> scopeS.launch { snackbar.showSnackbar(m) } }
            }
            page == Page.DOWNLOADS -> { BackHandler { page = Page.FEED }; DownloadsScreen(vm, onMenu = { page = Page.FEED }) }
            page == Page.PLUGINS -> { BackHandler { page = Page.FEED }; PluginsScreen(vm, onBack = { page = Page.FEED }, onStore = { page = Page.STORE }, snackbar) }
            page == Page.STORE -> { BackHandler { page = Page.PLUGINS }; StoreScreen(vm, onBack = { page = Page.PLUGINS }, snackbar) }
            page == Page.SETTINGS -> { BackHandler { page = Page.FEED }
                SettingsScreen(vm, onBack = { page = Page.FEED }, onSources = { page = Page.SOURCES }, onNetworks = { page = Page.NETWORKS },
                    onPlugins = { page = Page.PLUGINS }, onStore = { page = Page.STORE }, snackbar = snackbar) }
            else -> MainShell(vm, snackbar, onAdd = openAdd, onSources = { page = Page.SOURCES }, onNetworks = { page = Page.NETWORKS },
                onDownloads = { page = Page.DOWNLOADS }, onSubtitles = { page = Page.SUBTITLES }, onPlugins = { page = Page.PLUGINS }, onStore = { page = Page.STORE },
                onSettings = { page = Page.SETTINGS })
        }
    }
    if (showAdd) AddSourceDialog(vm, addPrefill, onDismiss = { showAdd = false; vm.addError.value = null })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainShell(vm: MainViewModel, snackbar: SnackbarHostState, onAdd: () -> Unit, onSources: () -> Unit, onNetworks: () -> Unit, onDownloads: () -> Unit, onSubtitles: () -> Unit = {},
                      onPlugins: () -> Unit, onStore: () -> Unit, onSettings: () -> Unit) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val section by vm.section.collectAsStateWithLifecycle()
    val networks by vm.networks.collectAsStateWithLifecycle()
    val favorites by vm.favorites.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    val watchLaterCount by vm.watchLaterCount.collectAsStateWithLifecycle()
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val subSites by vm.networkSubSites.collectAsStateWithLifecycle()
    val search by vm.search.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf(setOf<Long>()) }
    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
    BackHandler(enabled = !drawer.isOpen && section != Section.Home) { vm.go(Section.Home) }

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ModalDrawerSheet(Modifier.widthIn(max = 320.dp)) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                    Text("Video Tracker", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(16.dp))
                    fun pick(s: Section) { vm.go(s); scope.launch { drawer.close() } }
                    NavigationDrawerItem(icon = { Icon(Icons.Filled.Home, null) }, label = { Text("Home") },
                        selected = section == Section.Home, onClick = { pick(Section.Home) })
                    NavigationDrawerItem(icon = { Icon(Icons.Filled.List, null) }, label = { Text("All videos") },
                        selected = section == Section.All, onClick = { pick(Section.All) })
                    NavigationDrawerItem(icon = { Icon(Icons.Filled.Favorite, null) }, label = { Text("Favourites") },
                        badge = { if (favorites.isNotEmpty()) Text("${favorites.size}") },
                        selected = section == Section.Favorites, onClick = { pick(Section.Favorites) })
                    NavigationDrawerItem(icon = { Icon(AppIcons.WatchLater, null) }, label = { Text("Watch later") },
                        badge = { if (watchLaterCount > 0) Text("$watchLaterCount") },
                        selected = section == Section.WatchLater, onClick = { pick(Section.WatchLater) })
                    val subJobs by vm.subJobs.collectAsStateWithLifecycle()
                    NavigationDrawerItem(icon = { Icon(AppIcons.Subtitles, null) }, label = { Text("Subtitles") },
                        badge = { val active = subJobs.values.count { it.state == "RUNNING" || it.state == "QUEUED" }; val ready = subJobs.values.count { it.state == "READY" }
                            if (active + ready > 0) Text(if (active > 0) "$active ⟳ · $ready" else "$ready") },
                        selected = false, onClick = { scope.launch { drawer.close() }; onSubtitles() })
                    NavigationDrawerItem(icon = { Icon(AppIcons.Download, null) }, label = { Text("Downloads") },
                        badge = { if (downloads.isNotEmpty()) Text("${downloads.size}") },
                        selected = false, onClick = { scope.launch { drawer.close() }; onDownloads() })
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Text("Networks", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    if (networks.isEmpty()) {
                        Text("Group your sources into networks to browse them here.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
                    }
                    networks.forEach { n ->
                        val favCount = favorites.count { it.networkId == n.id }
                        val sites = subSites[n.id].orEmpty()
                        val open = n.id in expanded
                        val inNet = (section as? Section.Network)?.id == n.id
                        NavigationDrawerItem(
                            icon = { Logo(n.logoUrl, n.name, 28.dp) },
                            label = { Text(n.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            badge = {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("${sources.count { it.networkId == n.id }}")
                                    Icon(AppIcons.Link, contentDescription = "Sources", modifier = Modifier.size(14.dp))
                                    if (favCount > 0) Text(" · ♥$favCount")
                                    if (sites.size > 1) IconButton(onClick = { expanded = if (open) expanded - n.id else expanded + n.id }, modifier = Modifier.size(32.dp)) {
                                        Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, if (open) "Hide sites" else "Show sites")
                                    }
                                }
                            },
                            selected = inNet && search.studio == null,
                            onClick = { pick(Section.Network(n.id)) },
                        )
                        if (open && sites.size > 1) sites.forEach { (site, count) ->
                            NavigationDrawerItem(
                                label = { Text(site, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium) },
                                badge = { Text("$count") },
                                selected = inNet && search.studio == site,
                                onClick = { vm.goSubSite(n.id, site); scope.launch { drawer.close() } },
                                modifier = Modifier.padding(start = 40.dp).height(44.dp),
                            )
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    NavigationDrawerItem(icon = { Icon(Icons.Filled.Edit, null) }, label = { Text("Manage networks") },
                        selected = false, onClick = { scope.launch { drawer.close() }; onNetworks() })
                    NavigationDrawerItem(icon = { Icon(Icons.Filled.Settings, null) }, label = { Text("Manage sources") },
                        selected = false, onClick = { scope.launch { drawer.close() }; onSources() })
                    NavigationDrawerItem(icon = { Icon(Icons.Filled.Build, null) }, label = { Text("Plugins") },
                        selected = false, onClick = { scope.launch { drawer.close() }; onPlugins() })
                    NavigationDrawerItem(icon = { Icon(Icons.Filled.ShoppingCart, null) }, label = { Text("Plugin store") },
                        selected = false, onClick = { scope.launch { drawer.close() }; onStore() })
                    NavigationDrawerItem(icon = { Icon(Icons.Filled.Settings, null) }, label = { Text("Settings") },
                        selected = false, onClick = { scope.launch { drawer.close() }; onSettings() })
                    Spacer(Modifier.height(16.dp))
                }
            }
        },
    ) {
        FeedScreen(vm, snackbar, onMenu = { scope.launch { drawer.open() } }, onAdd = onAdd, networks = networks, onSettings = onSettings)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FeedScreen(vm: MainViewModel, snackbar: SnackbarHostState, onMenu: () -> Unit, onAdd: () -> Unit, networks: List<NetworkEntity>, onSettings: () -> Unit) {
    val groups by vm.groups.collectAsStateWithLifecycle()
    val chipSources by vm.chipSources.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    val section by vm.section.collectAsStateWithLifecycle()
    val tab by vm.networkTab.collectAsStateWithLifecycle()
    val selected by vm.selectedSource.collectAsStateWithLifecycle()
    val search by vm.search.collectAsStateWithLifecycle()
    val canLoadMore by vm.canLoadMore.collectAsStateWithLifecycle()
    val loadingMore by vm.loadingMore.collectAsStateWithLifecycle()
    val loadMoreNote by vm.loadMoreNote.collectAsStateWithLifecycle()
    var searching by rememberSaveable { mutableStateOf(false) }
    var showFilters by remember { mutableStateOf(false) }
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val layout by vm.layout.collectAsStateWithLifecycle()
    val searchPlugin by vm.searchPlugin.collectAsStateWithLifecycle()
    /** Mostly pictures (an image board): thumbnail-only grid, endless scroll, full-screen viewer. */
    val pictureMode = remember(groups) { val all = groups.flatMap { it.videos }; all.isNotEmpty() && all.count { it.video.isPicture } * 2 > all.size }
    val endless = pictureMode || layout.endlessScroll
    val network = (section as? Section.Network)?.let { s -> networks.firstOrNull { it.id == s.id } }

    Scaffold(
        topBar = {
            if (searching) {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = { searching = false; vm.search.value = search.copy(query = "") }) { Icon(Icons.Filled.ArrowBack, "Close search") } },
                    title = {
                        val focus = remember { androidx.compose.ui.focus.FocusRequester() }
                        LaunchedEffect(Unit) { focus.requestFocus() }
                        TextField(
                            value = search.query, onValueChange = { vm.search.value = search.copy(query = it) },
                            placeholder = { Text("Title, performer, tag, site…") }, singleLine = true,
                            colors = TextFieldDefaults.colors(focusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                                unfocusedContainerColor = androidx.compose.ui.graphics.Color.Transparent),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        )
                    },
                    actions = { if (search.query.isNotEmpty()) IconButton(onClick = { vm.search.value = search.copy(query = "") }) { Icon(Icons.Filled.Clear, "Clear") } },
                )
            } else TopAppBar(
                navigationIcon = { IconButton(onClick = onMenu) { Icon(Icons.Filled.Menu, "Menu") } },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (network != null) { Logo(network.logoUrl, network.name, 30.dp); Spacer(Modifier.width(10.dp)) }
                        Text(when (section) { Section.Home -> "Networks"; Section.All -> "All videos"; Section.Favorites -> "Favourites"; Section.WatchLater -> "Watch later"; is Section.Network -> network?.name ?: "Network" },
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                actions = {
                    searchPlugin?.let { p -> if (section != Section.Home) IconButton(onClick = { vm.openSiteSearch(p) }) { Icon(AppIcons.ImageSearch, "Search ${p.name}") } }
                    if (section != Section.Home) IconButton(onClick = { searching = true }) { Icon(Icons.Filled.Search, "Filter loaded items") }
                    IconButton(onClick = { vm.refresh() }) { Icon(Icons.Filled.Refresh, "Refresh") }
                    LayoutMenu(vm, onSettings)
                },
            )
        },
        floatingActionButton = { if (section == Section.Home || section == Section.All || section is Section.Network) FloatingActionButton(onClick = onAdd) { Icon(Icons.Filled.Add, "Add source") } },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        if (showFilters) FilterSheet(vm, onDismiss = { showFilters = false })
        if (section == Section.Home) {
            HomeNetworksList(vm, networks, sources, refreshing, Modifier.padding(pad))
        } else Column(Modifier.padding(pad).fillMaxSize()) {
            if (section is Section.Network) {
                TabRow(selectedTabIndex = tab) {
                    Tab(selected = tab == 0, onClick = { vm.networkTab.value = 0 }, text = { Text("Videos") })
                    Tab(selected = tab == 1, onClick = { vm.networkTab.value = 1 }, text = { Text("Favourites") })
                }
            }
            val showSourceChips = section == Section.All || (section is Section.Network && tab == 0)
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FilterChip(selected = search.count > 0 || search.sort != SortOrder.NEWEST, onClick = { showFilters = true },
                        leadingIcon = { Icon(AppIcons.FilterList, null, Modifier.size(18.dp)) },
                        label = { Text(if (search.count > 0) "Filters (${search.count})" else "Filters") })
                }
                item { FilterChip(selected = search.unwatchedOnly, onClick = { vm.search.value = search.copy(unwatchedOnly = !search.unwatchedOnly) }, label = { Text("Unwatched") }) }
                item { FilterChip(selected = search.newOnly, onClick = { vm.search.value = search.copy(newOnly = !search.newOnly) }, label = { Text("New") }) }
                if (showSourceChips && chipSources.size > 1) {
                    item { FilterChip(selected = selected == null, onClick = { vm.selectedSource.value = null }, label = { Text("All sources") }) }
                    items(chipSources, key = { it.id }) { s ->
                        FilterChip(
                            selected = selected == s.id,
                            onClick = { vm.selectedSource.value = if (selected == s.id) null else s.id },
                            label = { Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp)) },
                        )
                    }
                }
            }
            PullToRefreshBox(isRefreshing = refreshing, onRefresh = { vm.refresh() }, modifier = Modifier.fillMaxSize()) {
                val emptyText = when {
                    sources.isEmpty() -> "Tap + to add a YouTube channel, RSS feed or website. Then pull down to check for new videos."
                    search.query.isNotBlank() || search.count > 0 -> "No videos match your search and filters."
                    section == Section.WatchLater -> "Nothing in watch later. Tap the clock on a video to save it for later."
                    section == Section.Favorites || (section is Section.Network && tab == 1) -> "No favourites yet. Tap the heart on a video to save it here."
                    section is Section.Network && chipSources.isEmpty() -> "This network has no sources yet. Add some under Manage networks."
                    else -> "No videos yet. Pull down to refresh."
                }
                val footer: (@Composable () -> Unit)? = if (!canLoadMore) null else ({
                    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                        if (loadingMore) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            loadMoreNote?.let { Spacer(Modifier.height(6.dp)); Text(it, style = MaterialTheme.typography.bodySmall) }
                        }
                        else OutlinedButton(onClick = { vm.loadMore() }) { Text(if (pictureMode) "Load more" else "Load older videos") }
                    }
                })
                val nearEnd: (() -> Unit)? = if (endless && canLoadMore) ({ vm.loadMore(quiet = true) }) else null
                if (pictureMode) ImageGrid(
                    items = groups.flatMap { it.videos }.distinctBy { "${it.video.sourceId}|${it.video.videoKey}" },
                    layout = layout, empty = emptyText,
                    onOpen = { v -> vm.openViewer(v, fromSearch = false) },
                    onNearEnd = nearEnd, footer = footer,
                ) else VideoCollection(
                    groups = groups,
                    layout = layout,
                    empty = emptyText,
                    onOpen = { v -> if (v.video.isPicture) vm.openViewer(v, fromSearch = false) else vm.open(v) },
                    onFavorite = { vm.toggleFavorite(it.video) },
                    onWatchLater = { vm.toggleWatchLater(it.video) },
                    footer = footer,
                    onNearEnd = nearEnd,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeNetworksList(vm: MainViewModel, networks: List<NetworkEntity>, sources: List<SourceEntity>, refreshing: Boolean, modifier: Modifier = Modifier) {
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = { vm.refresh() }, modifier = modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
            if (networks.isEmpty()) {
                item {
                    Text(
                        if (sources.isEmpty()) "Tap + to add a YouTube channel, RSS feed or website. Sources can be grouped into networks."
                        else "No networks yet. Open Manage networks in the menu to group your sources, or see All videos for everything in one list.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            items(networks, key = { it.id }) { n ->
                val count = sources.count { it.networkId == n.id }
                ListItem(
                    headlineContent = { Text(n.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(AppIcons.Link, contentDescription = null, modifier = Modifier.size(14.dp))
                            Text(if (count == 1) "1 source" else "$count sources")
                        }
                    },
                    leadingContent = { Logo(n.logoUrl, n.name, 48.dp) },
                    trailingContent = { Icon(Icons.Filled.KeyboardArrowRight, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth().clickable { vm.go(Section.Network(n.id)) },
                )
                HorizontalDivider()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun FilterSheet(vm: MainViewModel, onDismiss: () -> Unit) {
    val f by vm.search.collectAsStateWithLifecycle()
    val networks by vm.networks.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    var pickRange by remember { mutableStateOf(false) }
    fun set(x: SearchFilters) { vm.search.value = x }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Filters", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = { set(SearchFilters(query = f.query)) }) { Text("Reset") }
            }
            @Composable fun Label(t: String) = Text(t, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
            Label("Sort")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SortOrder.entries.forEach { o -> FilterChip(selected = f.sort == o, onClick = { set(f.copy(sort = o)) }, label = { Text(o.label) }) }
            }
            Label("Show only")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = f.favoritesOnly, onClick = { set(f.copy(favoritesOnly = !f.favoritesOnly)) }, label = { Text("Favourites") })
                FilterChip(selected = f.unwatchedOnly, onClick = { set(f.copy(unwatchedOnly = !f.unwatchedOnly)) }, label = { Text("Unwatched") })
                FilterChip(selected = f.newOnly, onClick = { set(f.copy(newOnly = !f.newOnly)) }, label = { Text("New") })
            }
            Label("Date")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DatePreset.entries.forEach { p ->
                    FilterChip(selected = f.datePreset == p, onClick = { if (p == DatePreset.CUSTOM) pickRange = true else set(f.copy(datePreset = p, from = null, to = null)) },
                        label = {
                            val from = f.from
                            val ctx = androidx.compose.ui.platform.LocalContext.current
                            Text(if (p == DatePreset.CUSTOM && f.datePreset == p && from != null)
                                android.text.format.DateUtils.formatDateRange(ctx, from, f.to ?: from, android.text.format.DateUtils.FORMAT_ABBREV_MONTH)
                            else p.label)
                        })
                }
            }
            if (networks.isNotEmpty()) {
                Label("Network")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = f.networkId == null, onClick = { set(f.copy(networkId = null)) }, label = { Text("Any") })
                    networks.forEach { n -> FilterChip(selected = f.networkId == n.id, onClick = { set(f.copy(networkId = n.id, sourceId = null)) }, label = { Text(n.name) }) }
                }
            }
            val studios by vm.allStudios.collectAsStateWithLifecycle()
            if (studios.isNotEmpty()) {
                Label("Studio / site")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = f.studio == null, onClick = { set(f.copy(studio = null)) }, label = { Text("Any") })
                    studios.take(40).forEach { st -> FilterChip(selected = f.studio == st, onClick = { set(f.copy(studio = st)) }, label = { Text(st, maxLines = 1) }) }
                }
            }
            Label("Source")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = f.sourceId == null, onClick = { set(f.copy(sourceId = null)) }, label = { Text("Any") })
                sources.filter { f.networkId == null || it.networkId == f.networkId }.forEach { s ->
                    FilterChip(selected = f.sourceId == s.id, onClick = { set(f.copy(sourceId = s.id)) }, label = { Text(s.name, maxLines = 1) })
                }
            }
        }
    }
    if (pickRange) {
        val state = rememberDateRangePickerState(initialSelectedStartDateMillis = f.from, initialSelectedEndDateMillis = f.to)
        DatePickerDialog(
            onDismissRequest = { pickRange = false },
            confirmButton = {
                TextButton(enabled = state.selectedStartDateMillis != null, onClick = {
                    // Picker gives UTC midnight; include the whole end day
                    set(f.copy(datePreset = DatePreset.CUSTOM, from = state.selectedStartDateMillis,
                        to = (state.selectedEndDateMillis ?: state.selectedStartDateMillis!!) + 86_399_999L))
                    pickRange = false
                }) { Text("Apply") }
            },
            dismissButton = { TextButton(onClick = { pickRange = false }) { Text("Cancel") } },
        ) { DateRangePicker(state, modifier = Modifier.weight(1f)) }
    }
}

/** The three-dot menu: Settings plus the backup actions. All preferences live on the Settings screen. */
@Composable
private fun LayoutMenu(vm: MainViewModel, onSettings: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) vm.exportBackup(uri)
    }
    // .rse is our own extension, so accept any file and check its contents
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.readBackup(uri) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, "More") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Settings") }, leadingIcon = { Icon(Icons.Filled.Settings, null) }, onClick = { open = false; onSettings() })
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Export backup (.rse)") }, leadingIcon = { Icon(AppIcons.Download, null) },
                onClick = { open = false; exporter.launch(vm.backupFileName()) })
            DropdownMenuItem(text = { Text("Import backup") }, leadingIcon = { Icon(Icons.Filled.Refresh, null) },
                onClick = { open = false; importer.launch(arrayOf("*/*")) })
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
    var studios by rememberSaveable { mutableStateOf("") }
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
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = studios, onValueChange = { studios = it }, singleLine = true, enabled = !adding,
                    label = { Text("Only these studios / sites (optional)") },
                    placeholder = { Text("e.g. Studio A, Studio B") },
                    supportingText = { Text("Leave empty for all. You can pick from the studios found later in Sources.") },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (adding) { Spacer(Modifier.height(12.dp)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it.lineSequence().first(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    if (com.sneha.videotracker.core.BrowserNeeded.isMarked(it))
                        TextButton(onClick = { vm.openBrowser(com.sneha.videotracker.core.SourceFetcher.normalize(url), null) }) { Text("Open in browser") }
                    CopyErrorButton(it, url)
                }
            }
        },
        confirmButton = { TextButton(enabled = !adding && url.isNotBlank(), onClick = { vm.addSource(url, networkId, onDismiss, studios) }) { Text("Add") } },
        dismissButton = { TextButton(enabled = !adding, onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Merge / Replace choice for a picked backup, the busy indicator, and the summary afterwards. */
@Composable
private fun BackupDialogs(vm: MainViewModel) {
    val pending by vm.pendingImport.collectAsStateWithLifecycle()
    val summary by vm.importSummary.collectAsStateWithLifecycle()
    val busy by vm.backupBusy.collectAsStateWithLifecycle()
    var confirmReplace by remember { mutableStateOf(false) }
    pending?.let { p ->
        val date = p.exportedAt?.let { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(it)) }
        if (confirmReplace) AlertDialog(
            onDismissRequest = { confirmReplace = false },
            title = { Text("Replace everything?") },
            text = { Text("All your current sources, networks, videos, favourites and watch later will be deleted and replaced by the backup. Downloaded files are kept.") },
            confirmButton = { TextButton(onClick = { confirmReplace = false; vm.runImport(com.sneha.videotracker.data.ImportMode.REPLACE) }) { Text("Replace all") } },
            dismissButton = { TextButton(onClick = { confirmReplace = false }) { Text("Cancel") } },
        ) else AlertDialog(
            onDismissRequest = { vm.pendingImport.value = null },
            title = { Text("Import backup") },
            text = {
                Text((date?.let { "Backup from $it\n" } ?: "") + "${p.networks} networks, ${p.sources} sources, ${p.videos} videos.\n\n" +
                    "Merge adds what's missing and keeps both sets of favourites / watch later / watched marks.\n" +
                    "Replace all deletes your current data first and restores the backup's layout settings too.")
            },
            confirmButton = { TextButton(onClick = { vm.runImport(com.sneha.videotracker.data.ImportMode.MERGE) }) { Text("Merge") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { confirmReplace = true }) { Text("Replace all") }
                    TextButton(onClick = { vm.pendingImport.value = null }) { Text("Cancel") }
                }
            },
        )
    }
    summary?.let { s ->
        AlertDialog(
            onDismissRequest = { vm.importSummary.value = null },
            title = { Text("Import finished") },
            text = { Text(s) },
            confirmButton = { TextButton(onClick = { vm.importSummary.value = null }) { Text("OK") } },
        )
    }
    if (busy) Dialog(onDismissRequest = {}) {
        Card { Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(); Spacer(Modifier.width(16.dp)); Text("Working on the backup…")
        } }
    }
}
