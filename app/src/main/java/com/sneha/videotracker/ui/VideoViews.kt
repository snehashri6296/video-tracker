package com.sneha.videotracker.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.sneha.videotracker.data.CardSize
import com.sneha.videotracker.data.LayoutMode
import com.sneha.videotracker.data.LayoutPrefs
import com.sneha.videotracker.data.VideoWithSource

/** Renders groups of videos as a list, compact list or grid. One grid handles all three so headers can span. */
@Composable
fun VideoCollection(
    groups: List<VideoGroup>,
    layout: LayoutPrefs,
    empty: String,
    onOpen: (VideoWithSource) -> Unit,
    onFavorite: (VideoWithSource) -> Unit,
    onWatchLater: (VideoWithSource) -> Unit = {},
    footer: (@Composable () -> Unit)? = null,
    /** Endless scroll: called when the last cards come into view. */
    onNearEnd: (() -> Unit)? = null,
) {
    val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val total = groups.sumOf { it.videos.size }
    if (onNearEnd != null) androidx.compose.runtime.LaunchedEffect(gridState, total) {
        androidx.compose.runtime.snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { last -> if (total > 0 && last >= gridState.layoutInfo.totalItemsCount - 6) onNearEnd() }
    }
    val columns = when (layout.mode) {
        LayoutMode.GRID -> GridCells.Adaptive(when (layout.size) { CardSize.SMALL -> 120.dp; CardSize.MEDIUM -> 170.dp; CardSize.LARGE -> 260.dp })
        else -> GridCells.Fixed(1)
    }
    val gap = if (layout.mode == LayoutMode.COMPACT) 6.dp else 10.dp
    LazyVerticalGrid(
        columns = columns,
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(gap),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (groups.all { it.videos.isEmpty() }) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(empty, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
            }
        }
        groups.filter { it.videos.isNotEmpty() }.forEach { g ->
            if (g.title != null) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "header:${g.title}") {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)) {
                        Logo(g.logo, g.title, 28.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("${g.title} (${g.videos.size})", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            items(g.videos, key = { "${g.title}|${it.video.sourceId}|${it.video.videoKey}" }) { v ->
                Box(Modifier.alpha(if (v.video.isWatched) 0.55f else 1f)) {
                    when (layout.mode) {
                        LayoutMode.GRID -> GridCard(v, layout.size, { onOpen(v) }, { onFavorite(v) }, { onWatchLater(v) })
                        LayoutMode.LIST -> RowCard(v, compact = false, layout.size, { onOpen(v) }, { onFavorite(v) }, { onWatchLater(v) })
                        LayoutMode.COMPACT -> RowCard(v, compact = true, layout.size, { onOpen(v) }, { onFavorite(v) }, { onWatchLater(v) })
                    }
                }
            }
        }
        if (footer != null) item(span = { GridItemSpan(maxLineSpan) }, key = "footer") { footer() }
    }
}

@Composable
fun Logo(url: String?, name: String, size: Dp) {
    Box(
        Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (url != null) AsyncImage(url, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Text(name.take(1).uppercase(), color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun Thumb(v: VideoWithSource, modifier: Modifier, onFavorite: () -> Unit, onWatchLater: () -> Unit, showButtons: Boolean = true, buttonsInRow: Boolean = false) {
    Box(modifier.aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        val t = v.video.thumbnail
        if (t != null) AsyncImage(t, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Icon(Icons.Filled.PlayArrow, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        if (v.video.isNew) {
            Text(
                "NEW", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onError,
                modifier = Modifier.align(Alignment.TopStart).padding(4.dp)
                    .background(MaterialTheme.colorScheme.error, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        if (v.video.isWatched) {
            Row(
                Modifier.align(Alignment.BottomStart).padding(4.dp).background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.CheckCircle, null, tint = Color(0xFF69F0AE), modifier = Modifier.size(12.dp))
                Spacer(Modifier.width(3.dp))
                Text("Watched", color = Color.White, style = MaterialTheme.typography.labelSmall)
            }
        }
        if (showButtons) {
            val buttons: @Composable () -> Unit = {
                OverlayButton(
                    if (v.video.isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    if (v.video.isFavorite) "Remove from favourites" else "Add to favourites",
                    if (v.video.isFavorite) Color(0xFFFF5252) else Color.White, onFavorite,
                )
                OverlayButton(
                    AppIcons.WatchLater, if (v.video.watchLater) "Remove from watch later" else "Watch later",
                    if (v.video.watchLater) Color(0xFF40C4FF) else Color.White, onWatchLater,
                )
                if (!v.video.isPicture) SubsOverlayButton(v.video.link, v.video.sourceId, v.video.videoKey, v.video.title, v.video.thumbnail)
            }
            if (buttonsInRow) Row(Modifier.align(Alignment.TopEnd).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) { buttons() }
            else Column(Modifier.align(Alignment.TopEnd).padding(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { buttons() }
        }
    }
}

@Composable
private fun OverlayButton(icon: androidx.compose.ui.graphics.vector.ImageVector, desc: String, tint: Color, onClick: () -> Unit) {
    Box(
        Modifier.size(30.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = desc, tint = tint, modifier = Modifier.size(18.dp)) }
}

private fun whenText(v: VideoWithSource): String {
    val t = v.video.publishedAt ?: v.video.firstSeenAt
    // Day-only dates (stored as local midnight): show the day, not "7 hours ago"
    if (v.video.publishedAt != null && isLocalMidnight(t)) {
        val days = ((startOfToday() - t) / 86_400_000L).toInt()
        return when {
            days <= 0 -> "Today"
            days == 1 -> "Yesterday"
            else -> java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(t))
        }
    }
    return (if (v.video.publishedAt != null) "" else "Found ") +
        DateUtils.getRelativeTimeSpanString(t, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
}

@Composable
private fun RowCard(v: VideoWithSource, compact: Boolean, size: CardSize, onClick: () -> Unit, onFavorite: () -> Unit, onWatchLater: () -> Unit) {
    val thumbW = if (compact) when (size) { CardSize.SMALL -> 72.dp; CardSize.MEDIUM -> 96.dp; CardSize.LARGE -> 128.dp }
    else when (size) { CardSize.SMALL -> 110.dp; CardSize.MEDIUM -> 140.dp; CardSize.LARGE -> 190.dp }
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(if (compact) 6.dp else 8.dp), verticalAlignment = if (compact) Alignment.CenterVertically else Alignment.Top) {
            Thumb(v, Modifier.width(thumbW), onFavorite, onWatchLater, showButtons = !compact, buttonsInRow = true)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(v.video.title, style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleSmall,
                    maxLines = if (compact) 1 else 3, overflow = TextOverflow.Ellipsis)
                if (!compact) Spacer(Modifier.height(4.dp))
                Text(
                    (v.video.studio?.let { "$it · " } ?: "") + if (compact) "${v.networkName ?: v.sourceName} · ${whenText(v)}" else v.networkName?.let { "$it · ${v.sourceName}" } ?: v.sourceName,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (!compact) Text(whenText(v), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (compact) {
                if (!v.video.isPicture) SubsIconButton(v.video.link, v.video.sourceId, v.video.videoKey, v.video.title, v.video.thumbnail)
                IconButton(onClick = onWatchLater) {
                    Icon(AppIcons.WatchLater, "Watch later", tint = if (v.video.watchLater) Color(0xFF0288D1) else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onFavorite) {
                    Icon(if (v.video.isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, "Favourite",
                        tint = if (v.video.isFavorite) Color(0xFFE53935) else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun GridCard(v: VideoWithSource, size: CardSize, onClick: () -> Unit, onFavorite: () -> Unit, onWatchLater: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column {
            Thumb(v, Modifier.fillMaxWidth(), onFavorite, onWatchLater, buttonsInRow = size == CardSize.SMALL)
            Column(Modifier.padding(8.dp)) {
                Text(v.video.title, style = if (size == CardSize.SMALL) MaterialTheme.typography.bodySmall else MaterialTheme.typography.titleSmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(v.video.studio ?: v.networkName ?: v.sourceName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (size != CardSize.SMALL) Text(whenText(v), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun isLocalMidnight(t: Long): Boolean {
    val c = java.util.Calendar.getInstance().apply { timeInMillis = t }
    return c.get(java.util.Calendar.HOUR_OF_DAY) == 0 && c.get(java.util.Calendar.MINUTE) == 0 && c.get(java.util.Calendar.SECOND) == 0 && c.get(java.util.Calendar.MILLISECOND) == 0
}

private fun startOfToday(): Long = java.util.Calendar.getInstance().apply {
    set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
}.timeInMillis


/**
 * Image sources: a thumbnail-only staggered grid. Columns follow Settings > Layout: Grid = adaptive by panel size
 * (small 110 dp, medium 160 dp, large 240 dp), List = 3 / 2 / 1 columns, Compact = 5 / 4 / 3 columns.
 */
@Composable
fun ImageGrid(
    items: List<VideoWithSource>,
    layout: LayoutPrefs,
    empty: String,
    onOpen: (VideoWithSource) -> Unit,
    onNearEnd: (() -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
) {
    val cells = when (layout.mode) {
        LayoutMode.GRID -> androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells.Adaptive(when (layout.size) { CardSize.SMALL -> 110.dp; CardSize.MEDIUM -> 160.dp; CardSize.LARGE -> 240.dp })
        LayoutMode.LIST -> androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells.Fixed(when (layout.size) { CardSize.SMALL -> 3; CardSize.MEDIUM -> 2; CardSize.LARGE -> 1 })
        LayoutMode.COMPACT -> androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells.Fixed(when (layout.size) { CardSize.SMALL -> 5; CardSize.MEDIUM -> 4; CardSize.LARGE -> 3 })
    }
    val state = androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState()
    if (onNearEnd != null) androidx.compose.runtime.LaunchedEffect(state, items.size) {
        androidx.compose.runtime.snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .collect { last -> if (items.isNotEmpty() && last >= items.size - 10) onNearEnd() }
    }
    val full = androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan.FullLine
    androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid(
        columns = cells,
        state = state,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(6.dp),
        verticalItemSpacing = 4.dp,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (items.isEmpty()) item(span = full) {
            Text(empty, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
        }
        items(items.size, key = { i -> "${items[i].video.sourceId}|${items[i].video.videoKey}" }) { i ->
            val v = items[i]
            ImageTile(v) { onOpen(v) }
        }
        if (footer != null) item(span = full, key = "footer") { footer() }
    }
}

@Composable
private fun ImageTile(v: VideoWithSource, onClick: () -> Unit) {
    var loaded by androidx.compose.runtime.remember(v.video.thumbnail) { androidx.compose.runtime.mutableStateOf<Float?>(null) }
    val ratio = (v.video.aspect ?: loaded ?: 1f).coerceIn(0.33f, 3f)
    Box(
        Modifier.fillMaxWidth().aspectRatio(ratio).clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            v.video.thumbnail, contentDescription = v.video.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            onSuccess = { s -> val d = s.result.drawable; if (d.intrinsicWidth > 0 && d.intrinsicHeight > 0) loaded = d.intrinsicWidth.toFloat() / d.intrinsicHeight },
        )
        val badge = when (v.video.mediaType) { "video" -> "▶"; "gif" -> "GIF"; else -> null }
        if (badge != null) Text(
            badge, color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.TopStart).padding(4.dp).background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                .padding(horizontal = 5.dp, vertical = 1.dp),
        )
        if (v.video.isFavorite) Icon(Icons.Filled.Favorite, "Favourite", tint = Color(0xFFFF5252), modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(16.dp))
        if (v.video.isWatched) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.25f)))
    }
}
