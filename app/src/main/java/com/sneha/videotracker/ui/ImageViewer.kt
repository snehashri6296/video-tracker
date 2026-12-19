package com.sneha.videotracker.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.compose.SubcomposeAsyncImage
import com.sneha.videotracker.core.plugin.Plugins
import com.sneha.videotracker.data.VideoWithSource

/**
 * Full-screen viewer for image-board posts: swipe between posts, pinch or double-tap to zoom, tap to show or hide
 * the controls. Clips (mp4 / webm) open in the app's player; GIFs animate.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun ImageViewerScreen(vm: MainViewModel, state: ViewerState, items: List<VideoWithSource>, canLoadMore: Boolean, onLoadMore: () -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    if (items.isEmpty()) { LaunchedEffect(Unit) { onBack() }; return }
    val start = remember(state) { items.indexOfFirst { "${it.video.sourceId}|${it.video.videoKey}" == state.startKey }.coerceAtLeast(0) }
    val pager = rememberPagerState(initialPage = start) { items.size }
    var chrome by remember { mutableStateOf(true) }
    val media by vm.postMedia.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val current = items.getOrNull(pager.currentPage) ?: items.last()

    LaunchedEffect(pager.currentPage, items.size) {
        if (canLoadMore && pager.currentPage >= items.size - 5) onLoadMore()
        if (!current.video.isWatched && current.video.sourceId >= 0 &&
            vm.layout.value.watchedMode == com.sneha.videotracker.data.WatchedMode.ON_OPEN) vm.setWatched(current.video, true)
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), beyondViewportPageCount = 1,
            key = { i -> items.getOrNull(i)?.let { "${it.video.sourceId}|${it.video.videoKey}" } ?: i }) { i ->
            val v = items[i]
            if (v.video.isPicture) LaunchedEffect(v.video.link) { vm.resolvePostMedia(v) }
            val found = media[v.video.link]
            val isVideo = !v.video.isPicture || found?.mediaType == "video"
            if (isVideo) {
                Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onTap = { chrome = !chrome }) }, contentAlignment = Alignment.Center) {
                    AsyncImage(v.video.thumbnail, v.video.title, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    FilledIconButton(onClick = { vm.open(found?.fileUrl?.let { f -> v.copy(video = v.video.copy(mediaType = "video", fileUrl = f)) } ?: v) },
                        modifier = Modifier.size(72.dp)) { Icon(Icons.Filled.PlayArrow, "Play", Modifier.size(48.dp)) }
                }
            } else ZoomableImage(v.video.mediaUrl ?: found?.mediaUrl ?: v.video.thumbnail, v.video.thumbnail, v.video.title, onTap = { chrome = !chrome })
        }

        if (chrome) {
            val tags = current.video.tags?.split(", ")?.filter { it.isNotBlank() }.orEmpty()
            val plugin = Plugins.forUrl(current.video.link)?.takeIf { it.search != null }
            val original = current.video.fileUrl ?: media[current.video.link]?.fileUrl ?: current.video.mediaUrl ?: media[current.video.link]?.mediaUrl
            Row(
                Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.55f)).statusBarsPadding().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Back", tint = Color.White) }
                Text("${pager.currentPage + 1} / ${items.size}" + if (canLoadMore) "+" else "", color = Color.White,
                    style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (current.video.sourceId >= 0) IconButton(onClick = { vm.toggleFavorite(current.video) }) {
                    Icon(if (current.video.isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, "Favourite",
                        tint = if (current.video.isFavorite) Color(0xFFFF5252) else Color.White)
                }
                IconButton(onClick = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(current.video.link))) } }) {
                    Icon(AppIcons.OpenInNew, "Open the post page", tint = Color.White)
                }
                IconButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, original ?: current.video.link)
                    runCatching { ctx.startActivity(Intent.createChooser(send, "Share")) }
                }) { Icon(Icons.Filled.Share, "Share", tint = Color.White) }
                IconButton(onClick = { original?.let { vm.saveImage(it, current.video.title, current.video.link) } }, enabled = original != null) {
                    Icon(AppIcons.Download, "Save image", tint = if (original != null) Color.White else Color.Gray)
                }
            }
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.55f)).navigationBarsPadding()
                    .heightIn(max = 220.dp).verticalScroll(rememberScrollState()).padding(10.dp),
            ) {
                Text(listOfNotNull(current.video.title, current.video.info, current.sourceName).joinToString(" · "),
                    color = Color.White, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (tags.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        tags.forEach { t ->
                            Text(t, color = Color.White, style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.18f))
                                    .then(if (plugin != null) Modifier.clickable { vm.openSiteSearch(plugin, t); onBack() } else Modifier)
                                    .padding(horizontal = 8.dp, vertical = 3.dp))
                        }
                    }
                    if (plugin != null) Text("Tap a tag to search it", color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

/** Pinch to zoom (1–6×), drag to pan while zoomed, double-tap to zoom in / reset. At 1× drags go to the pager. */
@Composable
private fun ZoomableImage(model: String?, placeholder: String?, desc: String, onTap: () -> Unit) {
    var scale by remember(model) { mutableFloatStateOf(1f) }
    var offset by remember(model) { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    fun clamp(o: Offset, s: Float): Offset {
        val mx = size.width * (s - 1f) / 2f; val my = size.height * (s - 1f) / 2f
        return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }
    Box(
        Modifier.fillMaxSize().clipToBounds()
            .onSizeChanged { size = it }
            .pointerInput(model) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { p ->
                        if (scale > 1.05f) { scale = 1f; offset = Offset.Zero }
                        else { scale = 2.5f; offset = clamp(Offset((size.width / 2f - p.x) * 1.5f, (size.height / 2f - p.y) * 1.5f), 2.5f) }
                    },
                )
            }
            .pointerInput(model) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        if (fingers > 1 || scale > 1.01f) {
                            val z = event.calculateZoom(); val pan = event.calculatePan()
                            scale = (scale * z).coerceIn(1f, 6f)
                            offset = if (scale <= 1.01f) Offset.Zero else clamp(offset + pan, scale)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        SubcomposeAsyncImage(
            model = model, contentDescription = desc, contentScale = ContentScale.Fit,
            loading = {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (placeholder != null) AsyncImage(placeholder, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    CircularProgressIndicator(color = Color.White)
                }
            },
            error = {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (placeholder != null) AsyncImage(placeholder, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    Text("Couldn't load the full image", color = Color.White, modifier = Modifier.background(Color.Black.copy(alpha = 0.6f), CircleShape).padding(8.dp))
                }
            },
            modifier = Modifier.fillMaxSize().graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
        )
    }
}
