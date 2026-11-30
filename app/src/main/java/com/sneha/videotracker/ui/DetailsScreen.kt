package com.sneha.videotracker.ui

import android.app.Activity
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.sneha.videotracker.core.SourceFetcher
import com.sneha.videotracker.core.Stream
import com.sneha.videotracker.core.VideoDetails
import com.sneha.videotracker.data.WatchedMode

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DetailsScreen(vm: MainViewModel, onBack: () -> Unit) {
    SaveSheet(vm)
    val downloadsOn by vm.downloadsEnabled.collectAsStateWithLifecycle()
    val video by vm.openVideo.collectAsStateWithLifecycle()
    val state by vm.details.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val d = state.details
    val v = video

    var streamIndex by remember(d) { mutableIntStateOf(0) }
    var playing by remember(d) { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(false) }
    val layout by vm.layout.collectAsStateWithLifecycle()
    val player = remember(d) { if (d == null || d.streams.isEmpty()) null else buildPlayer(context, d.pageUrl) }
    var playerError by remember(d) { mutableStateOf<String?>(null) }
    DisposableEffect(player) {
        // If a stream fails, try the next one; after the last, show why
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val streams = d?.streams.orEmpty()
                val msg = describePlaybackError(error, streams.getOrNull(streamIndex))
                if (streamIndex + 1 < streams.size) {
                    playerError = "Stream ${streamIndex + 1} failed ($msg), trying the next one…"
                    streamIndex += 1
                } else {
                    playerError = "Couldn't play this video: $msg"
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == androidx.media3.common.Player.STATE_READY) playerError = null
            }
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener); player?.release() }
    }
    // "After playing 80%": check progress while the player is active
    LaunchedEffect(player, playing, layout.watchedMode) {
        val p = player ?: return@LaunchedEffect
        if (!playing || layout.watchedMode != WatchedMode.AFTER_80) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(2000)
            val dur = p.duration
            if (dur > 0 && p.currentPosition >= dur * 0.8) { vm.markOpenWatched(); break }
        }
    }
    LaunchedEffect(player, streamIndex, playing) {
        val p = player ?: return@LaunchedEffect
        val s = d?.streams?.getOrNull(streamIndex) ?: return@LaunchedEffect
        if (!playing) return@LaunchedEffect
        val pos = p.currentPosition
        p.setMediaItem(MediaItem.Builder().setUri(s.url).apply { if (s.isHls) setMimeType(MimeTypes.APPLICATION_M3U8) }.build(), pos)
        p.prepare()
        p.play()
    }
    FullscreenEffect(fullscreen)
    BackHandler { if (fullscreen) fullscreen = false else onBack() }

    if (fullscreen && player != null) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            PlayerSurface(player, isFullscreen = true) { fullscreen = false }
        }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(d?.siteName ?: v?.networkName ?: v?.sourceName ?: "Video", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, "Back") } },
                actions = {
                    if (v != null) IconButton(onClick = { vm.toggleFavorite(v.video) }) {
                        Icon(if (v.video.isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, "Favourite",
                            tint = if (v.video.isFavorite) Color(0xFFE53935) else LocalContentColor.current)
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState())) {
            // Player / poster
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black), contentAlignment = Alignment.Center) {
                if (playing && player != null) {
                    PlayerSurface(player, isFullscreen = false) { fullscreen = true }
                } else {
                    AsyncImage(d?.thumbnail ?: v?.video?.thumbnail, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    when {
                        state.loading -> CircularProgressIndicator()
                        d?.youTubeId != null || player != null -> Box(
                            Modifier.size(64.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).clickable {
                                if (d?.youTubeId != null && player == null) openYouTube(context, d.youTubeId) else playing = true
                            },
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Filled.PlayArrow, "Play", tint = Color.White, modifier = Modifier.size(40.dp)) }
                    }
                }
            }
            Column(Modifier.padding(16.dp)) {
                Text(d?.title ?: v?.video?.title.orEmpty(), style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(4.dp))
                val date = d?.publishedAt ?: v?.video?.publishedAt
                Text(
                    listOfNotNull(
                        v?.networkName?.let { n -> if (n != v.sourceName) "$n · ${v.sourceName}" else n } ?: v?.sourceName,
                        date?.let { DateUtils.formatDateTime(context, it, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR) },
                        d?.durationSeconds?.let { DateUtils.formatElapsedTime(it) },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                )
                (d?.studio ?: v?.video?.studio)?.let { st ->
                    Text("Studio / site: $st", style = MaterialTheme.typography.bodyMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                }
                state.error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text("Couldn't load details: ${it.lineSequence().first()}", color = MaterialTheme.colorScheme.error)
                    CopyErrorButton(it, d?.pageUrl ?: v?.video?.link ?: "")
                }
                playerError?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it.lineSequence().first(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    CopyErrorButton(it + "\nPage: " + (d?.pageUrl ?: "") + "\nStreams:\n" + d?.streams?.joinToString("\n") { s -> s.label + " " + s.url }, "player")
                }
                if (d != null && !state.loading && d.streams.isEmpty() && d.youTubeId == null) {
                    Spacer(Modifier.height(8.dp))
                    Text("No public video stream found on this page. Use Open page to watch it on the site.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                Spacer(Modifier.height(12.dp))
                if (v != null) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = v.video.watchLater, onClick = { vm.toggleWatchLater(v.video) },
                            leadingIcon = { Icon(AppIcons.WatchLater, null, Modifier.size(18.dp)) }, label = { Text(if (v.video.watchLater) "In watch later" else "Watch later") })
                        FilterChip(selected = v.video.isWatched, onClick = { vm.setWatched(v.video, !v.video.isWatched) },
                            leadingIcon = { Icon(Icons.Filled.CheckCircle, null, Modifier.size(18.dp)) }, label = { Text(if (v.video.isWatched) "Watched" else "Mark watched") })
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (d?.youTubeId != null) Button(onClick = { openYouTube(context, d.youTubeId) }) { Text("Play in YouTube") }
                    if (player != null && !playing) Button(onClick = { playing = true }) { Text(if (d!!.streams.first().label.contains("Trailer", true)) "Play trailer" else "Play") }
                    if (downloadsOn) d?.downloadUrl?.let { url ->
                        OutlinedButton(onClick = { vm.startDownload(url, d.title, v, d.thumbnail) }) { Text(if (d.streams.any { it.label.contains("Trailer", true) }) "Download trailer" else "Download") }
                    }
                    if (downloadsOn) (d?.pageUrl ?: v?.video?.link)?.let { page ->
                        OutlinedButton(onClick = { vm.checkSave(page) }) { Text("Save video") }
                    }
                    OutlinedButton(onClick = { openBrowser(context, d?.pageUrl ?: v?.video?.link ?: return@OutlinedButton) }) { Text("Open page") }
                }
                if (d != null && d.streams.size > 1) {
                    Spacer(Modifier.height(8.dp))
                    QualityPicker(d.streams, streamIndex) { streamIndex = it; playing = true }
                }
                d?.performers?.takeIf { it.isNotEmpty() }?.let { Labeled("With", it.joinToString(", ")) }
                d?.description?.let { Spacer(Modifier.height(12.dp)); Text(it, style = MaterialTheme.typography.bodyMedium) }
                d?.tags?.takeIf { it.isNotEmpty() }?.let { tags ->
                    Spacer(Modifier.height(12.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        tags.forEach { t -> AssistChip(onClick = {}, label = { Text(t) }) }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun Labeled(label: String, text: String) {
    Spacer(Modifier.height(12.dp))
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(text, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun QualityPicker(streams: List<Stream>, selected: Int, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text("Quality: ${streams.getOrNull(selected)?.label ?: "-"} ▾") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            streams.sortedByDescending { it.height }.forEach { s ->
                DropdownMenuItem(text = { Text(s.label) }, onClick = { open = false; onSelect(streams.indexOf(s)) })
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
fun PlayerSurface(player: ExoPlayer, isFullscreen: Boolean, onToggleFullscreen: () -> Unit) {
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                this.player = player
                setShowNextButton(false); setShowPreviousButton(false)
                setFullscreenButtonClickListener { onToggleFullscreen() }
            }
        },
        update = { it.player = player },
        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(0.dp)),
    )
}

@Composable
fun FullscreenEffect(fullscreen: Boolean) {
    val activity = LocalContext.current.findActivity() ?: return
    DisposableEffect(fullscreen) {
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        if (fullscreen) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

fun openBrowser(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "No browser found", Toast.LENGTH_SHORT).show()
    }
}

private fun openYouTube(context: Context, id: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$id")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        openBrowser(context, "https://www.youtube.com/watch?v=$id")
    }
}

/**
 * ExoPlayer that can play http(s), HLS, file:// and content:// (downloads). Network requests go through the same
 * OkHttp client (same User-Agent, same connection/IP) that loaded the page, with the page as Referer, because some
 * sites' stream links only work for the IP and referrer that requested the page.
 */
@OptIn(UnstableApi::class)
fun buildPlayer(context: Context, pageUrl: String? = null): ExoPlayer {
    // The site's plugin can turn the Referer/Origin off or add player headers
    val plugin = com.sneha.videotracker.core.plugin.Plugins.forUrl(pageUrl)
    val headers = buildMap {
        pageUrl?.let { runCatching { java.net.URI(it) }.getOrNull() }?.let { u ->
            if (plugin?.playerReferer != false) put("Referer", "${u.scheme}://${u.host}/")
            if (plugin?.playerOrigin != false) put("Origin", "${u.scheme}://${u.host}")
        }
        plugin?.playerHeaders?.let { putAll(it) }
    }
    val http = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(SourceFetcher.sharedClient)
        .setUserAgent(SourceFetcher.APP_UA)
        .setDefaultRequestProperties(headers)
    return ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http)))
        .build()
}

@OptIn(UnstableApi::class)
private fun describePlaybackError(e: androidx.media3.common.PlaybackException, s: Stream?): String {
    var cause: Throwable? = e.cause
    var http: String? = null
    while (cause != null) {
        if (cause is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) { http = "HTTP ${cause.responseCode}"; break }
        if (cause is java.net.UnknownHostException) { http = "can't look up the video server (blocked by your network?)"; break }
        cause = cause.cause
    }
    return listOfNotNull(http, e.errorCodeName, s?.label).joinToString(" · ")
}


/** yt-dlp "Save video" sheet: shows the licence / reason and, only when permitted, the permitted formats. */
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SaveSheet(vm: MainViewModel) {
    val st by vm.saveSheet.collectAsStateWithLifecycle()
    val s = st ?: return
    val video by vm.openVideo.collectAsStateWithLifecycle()
    val details by vm.details.collectAsStateWithLifecycle()
    val context = LocalContext.current
    ModalBottomSheet(onDismissRequest = { vm.dismissSave() }) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState())) {
            Text("Save video", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            when (s) {
                is MainViewModel.SaveState.Checking -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(12.dp))
                    Text("Checking whether this video may be downloaded…")
                }
                is MainViewModel.SaveState.Failed -> Text(s.message, color = MaterialTheme.colorScheme.error)
                is MainViewModel.SaveState.Ready -> {
                    val dec = s.probe.decision
                    Text(s.probe.title, style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(8.dp))
                    Text("Licence: ${dec.licence ?: "not stated"}", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    if (!dec.allowed) {
                        Text(com.sneha.videotracker.core.ytdlp.DownloadPolicy.REFUSED, color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.titleSmall)
                        Text(dec.reason, style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(8.dp))
                        Text("Videos can be saved only when they are Creative Commons or public domain, or the site itself offers the file for download.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Text("Allowed: ${dec.reason}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(12.dp))
                        Text("Choose quality", style = MaterialTheme.typography.labelLarge)
                        dec.options.forEach { o ->
                            ListItem(
                                headlineContent = { Text(o.label) },
                                supportingContent = o.sizeBytes?.let { b -> { Text(android.text.format.Formatter.formatShortFileSize(context, b)) } },
                                modifier = Modifier.clickable {
                                    vm.startSave(s.probe, o, video, details.details?.pageUrl ?: video?.video?.link ?: "")
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
