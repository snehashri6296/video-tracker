package com.sneha.videotracker.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Searches a site through its plugin's search block. Results load page by page as you scroll. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SiteSearchScreen(vm: MainViewModel, st: SiteSearchState, snackbar: SnackbarHostState) {
    BackHandler { vm.closeSiteSearch() }
    val layout by vm.layout.collectAsStateWithLifecycle()
    val suggestions by vm.suggestions.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (st.url == null) focus.requestFocus() }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = vm::closeSiteSearch) { Icon(Icons.Filled.ArrowBack, "Close search") } },
                title = {
                    TextField(
                        value = st.query, onValueChange = vm::setSiteQuery, singleLine = true,
                        placeholder = { Text(st.placeholder, maxLines = 1) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { vm.runSiteSearch() }),
                        colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                },
                actions = {
                    if (st.query.isNotEmpty()) IconButton(onClick = { vm.setSiteQuery("") }) { Icon(Icons.Filled.Clear, "Clear") }
                    IconButton(onClick = vm::runSiteSearch) { Icon(Icons.Filled.Search, "Search") }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Track this search as a source") }, enabled = st.url != null,
                                leadingIcon = { Icon(Icons.Filled.Add, null) }, onClick = { menu = false; vm.trackSiteSearch() })
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Text(st.pluginName + if (st.tags) " · tags: space-separated, -tag excludes" else "",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
            if (suggestions.isNotEmpty()) {
                ElevatedCard(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                    LazyColumn(Modifier.heightIn(max = 300.dp)) {
                        items(suggestions, key = { it.value }) { s ->
                            Text(s.label, style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.fillMaxWidth().clickable { vm.pickSuggestion(s.value) }.padding(horizontal = 16.dp, vertical = 10.dp))
                        }
                    }
                }
            }
            if (st.removed.isNotEmpty()) Text("Not searched (always blocked): ${st.removed.joinToString(" ")}", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            st.error?.let { err ->
                Card(Modifier.fillMaxWidth().padding(8.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(err, style = MaterialTheme.typography.bodyMedium)
                        Row {
                            if (st.needsBrowser && st.url != null) Button(onClick = { vm.openBrowser(st.url, null) }) { Text("Open in browser") }
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(onClick = vm::runSiteSearch) { Text("Retry") }
                        }
                        if (st.needsBrowser) Text("Pass the site's check in the browser, tap Done, and the search runs again. Or add an API key under Plugins > ${st.pluginName} > Settings.",
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
            val empty = when {
                st.url == null -> "Type a search and press Search."
                st.loading -> "Searching…"
                else -> "Nothing found."
            }
            val footer: (@Composable () -> Unit)? = if (st.loading && st.items.isNotEmpty()) ({
                Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }) else if (st.next == null && st.items.isNotEmpty()) ({
                Text("End of results", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(12.dp))
            }) else null
            if (st.loading && st.items.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (st.image) ImageGrid(st.items, layout, empty, onOpen = { vm.openViewer(it, fromSearch = true) }, onNearEnd = vm::siteSearchMore, footer = footer)
            else VideoCollection(listOf(VideoGroup(null, null, st.items)), layout, empty, onOpen = vm::open, onFavorite = {}, footer = footer, onNearEnd = vm::siteSearchMore)
        }
    }
}
