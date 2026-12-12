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
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.ui.layout.onGloballyPositioned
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
    var sniffedStream by remember(d) { mutableStateOf<Stream?>(null) }
    val streams = remember(d, sniffedStream) { d?.streams.orEmpty() + listOfNotNull(sniffedStream) }
    val player = remember(d, sniffedStream) { if (streams.isEmpty()) null else buildPlayer(context, sniffedStream?.referer ?: d?.pageUrl ?: v?.video?.link, sniffedStream) }
    var playerError by remember(d, sniffedStream) { mutableStateOf<String?>(null) }
    val resumeKey = d?.pageUrl ?: v?.video?.link ?: ""
    var rotationLocked by remember { mutableStateOf(false) }
    var fullscreenByButton by remember { mutableStateOf(false) }
    val inPip by PlaybackHub.inPip.collectAsStateWithLifecycle()
    val subsOn by com.sneha.videotracker.subs.SubsPrefs.state.collectAsStateWithLifecycle()
    // Rotating to landscape while playing goes fullscreen; back to portrait leaves it (unless the button asked for it)
    val orientation = androidx.compose.ui.platform.LocalConfiguration.current.orientation
    LaunchedEffect(orientation, playing) {
        if (!playing || player == null) return@LaunchedEffect
        if (orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) fullscreen = true
        else if (!fullscreenByButton) fullscreen = false
    }
    fun adopt(found: FoundStream?, label: String) {
        if (found == null) return
        sniffedStream = Stream(found.media, label, referer = found.referer, headers = found.headers, audioUrl = found.audioUrl)
        streamIndex = d?.streams?.size ?: 0
        playing = true
    }
    val playInBrowser = rememberLauncherForActivityResult(PlayInBrowser()) { adopt(it, "From browser") }
    val findStream = rememberLauncherForActivityResult(FindStream()) { adopt(it, "From player") }
    val pagePlugin = com.sneha.videotracker.core.plugin.Plugins.forUrl(d?.pageUrl ?: v?.video?.link)
    fun findRequest(): FindRequest? {
        val page = d?.pageUrl ?: v?.video?.link
        val embed = d?.playerEmbed ?: return page?.let { FindRequest(it) }
        return FindRequest(embed, referer = page, preferHost = pagePlugin?.preferStreamHost, minMainSec = pagePlugin?.minMainSeconds ?: 120)
    }
    fun startPlay() {
        if (player != null) playing = true
        else if (d?.youTubeId != null) openYouTube(context, d.youTubeId)
        else findRequest()?.let { findStream.launch(it) }
    }
    DisposableEffect(player) {
        // If a stream fails, try the next one; after the last, show why
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val list = streams
                val msg = describePlaybackError(error, list.getOrNull(streamIndex))
                if (streamIndex + 1 < list.size) {
                    playerError = "Stream ${streamIndex + 1} failed ($msg), trying the next one…"
                    streamIndex += 1
                } else {
                    playerError = "Couldn't play this video ($msg)"
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == androidx.media3.common.Player.STATE_READY) playerError = null
            }
        }
        player?.addListener(listener)
        onDispose {
            player?.removeListener(listener)
            player?.let { p -> vm.savePosition(resumeKey, p.currentPosition, p.duration) }
            if (PlaybackHub.player === player) PlaybackHub.player = null
            runCatching { context.stopService(Intent(context, PlaybackService::class.java)) }
            player?.release()
        }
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
        val s = streams.getOrNull(streamIndex) ?: return@LaunchedEffect
        if (!playing) return@LaunchedEffect
        var pos = p.currentPosition
        // Room can resume this coroutine on its own thread; the player may only be touched on the main thread
        val resumeAt = if (pos <= 0L && resumeKey.isNotEmpty() && com.sneha.videotracker.subs.SubsPrefs.state.value.resume)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { vm.loadPosition(resumeKey) } else null
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
        resumeAt?.let { (saved, dur) ->
            if (saved > 5_000 && (dur <= 0 || saved < dur - 10_000)) pos = saved
        }
        val hls = mediaSourceFor(p, s)
        if (hls != null) p.setMediaSource(hls, pos)
        else p.setMediaItem(MediaItem.Builder().setUri(s.url).apply { if (s.isHls) setMimeType(MimeTypes.APPLICATION_M3U8) }.build(), pos)
        p.prepare()
        p.play()
        }
        while (true) { kotlinx.coroutines.delay(5000); if (p.isPlaying) vm.savePosition(resumeKey, p.currentPosition, p.duration) }
    }
    FullscreenEffect(fullscreen, forceLandscape = fullscreenByButton, rotationLocked = rotationLocked)
    val toggleFs = { if (fullscreen) { fullscreen = false; fullscreenByButton = false } else { fullscreen = true; fullscreenByButton = true } }
    BackHandler { if (fullscreen) { fullscreen = false; fullscreenByButton = false; if (orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE && !rotationLocked) context.findActivity()?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT } else onBack() }

    // v4.3.1: the player is composed exactly once, at one fixed place in the tree. Fullscreen and picture-in-picture
    // only change where that same node is laid out (it is measured to the whole screen and drawn above the details),
    // so going fullscreen, rotating or toggling CC never re-parents the player or its AndroidView.
    val pipFull = inPip && player != null
    val full = pipFull || (fullscreen && player != null && playing)
    var slot by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    var rootCoords by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    Box(Modifier.fillMaxSize().onGloballyPositioned { rootCoords = it }) {
    if (!full) Scaffold(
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
            // Placeholder: the player itself is laid out over this box (see the single player node below), never inside it
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)
                .onGloballyPositioned { c ->
                    val r = rootCoords
                    if (r != null && r.isAttached && c.isAttached) {
                        val o = r.localPositionOf(c, androidx.compose.ui.geometry.Offset.Zero)
                        slot = androidx.compose.ui.geometry.Rect(o.x, o.y, o.x + c.size.width, o.y + c.size.height)
                    }
                }, contentAlignment = Alignment.Center) {
                if (!(playing && player != null)) {
                    AsyncImage(d?.thumbnail ?: v?.video?.thumbnail, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    when {
                        state.loading -> CircularProgressIndicator()
                        d?.youTubeId != null || player != null || d?.playerEmbed != null -> Box(
                            Modifier.size(64.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).clickable { startPlay() },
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
                    Text(it.lineSequence().first(), color = MaterialTheme.colorScheme.error)
                    CopyErrorButton(it, d?.pageUrl ?: v?.video?.link ?: "")
                    if (state.needsBrowser || com.sneha.videotracker.core.BrowserNeeded.isMarked(it)) {
                        Spacer(Modifier.height(4.dp))
                        Button(onClick = { vm.openBrowserForDetails(d?.pageUrl ?: v?.video?.link ?: return@Button) }) { Text("Open in browser") }
                    }
                }
                playerError?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it.lineSequence().first(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    CopyErrorButton(it + "\nPage: " + (d?.pageUrl ?: "") + "\nStreams:\n" + streams.joinToString("\n") { s -> s.label + " " + s.url }, "player")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { findRequest()?.let { playInBrowser.launch(it) } }) { Text("Play in browser") }
                        if (subsOn.enabled) Text("Subtitles work in the app player only", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton(onClick = { sendToYtdlnis(context, streams.getOrNull(streamIndex)?.url ?: d?.pageUrl ?: v?.video?.link ?: return@OutlinedButton) }) { Text("Send to YTDLnis") }
                        OutlinedButton(onClick = {
                            val extra = it + "\nStreams: " + streams.joinToString("; ") { s -> s.label + " " + com.sneha.videotracker.core.StreamDebug.short(s.url) }
                            val report = com.sneha.videotracker.core.StreamDebug.report(
                                com.sneha.videotracker.core.StreamDebug.last.takeIf { sniffedStream != null }, extra,
                                com.sneha.videotracker.BuildConfig.VERSION_NAME,
                            )
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("Video Tracker debug", report))
                            Toast.makeText(context, "Debug info copied", Toast.LENGTH_SHORT).show()
                        }) { Text("Copy debug info") }
                    }
                }
                if (d != null && !state.loading && streams.isEmpty() && d.youTubeId == null && d.playerEmbed == null && state.error == null) {
                    Spacer(Modifier.height(8.dp))
                    Text("No playable source found on this page.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                Spacer(Modifier.height(12.dp))
                if (v != null) {
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = v.video.watchLater, onClick = { vm.toggleWatchLater(v.video) },
                            leadingIcon = { Icon(AppIcons.WatchLater, null, Modifier.size(18.dp)) }, label = { Text(if (v.video.watchLater) "In watch later" else "Watch later") })
                        SubsDetailsChip(v.video.link, v.video.sourceId, v.video.videoKey, v.video.title, v.video.thumbnail)
                        FilterChip(selected = v.video.isWatched, onClick = { vm.setWatched(v.video, !v.video.isWatched) },
                            leadingIcon = { Icon(Icons.Filled.CheckCircle, null, Modifier.size(18.dp)) }, label = { Text(if (v.video.isWatched) "Watched" else "Mark watched") })
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (d?.youTubeId != null) Button(onClick = { openYouTube(context, d.youTubeId) }) { Text("Play in YouTube") }
                    if (player == null && d?.playerEmbed != null && d.youTubeId == null) Button(onClick = { startPlay() }) { Text("Play") }
                    if (player != null && !playing) Button(onClick = { playing = true }) { Text(if (streams.first().label.contains("Trailer", true)) "Play trailer" else "Play") }
                    if (downloadsOn) d?.downloadUrl?.let { url ->
                        OutlinedButton(onClick = { vm.startDownload(url, d.title, v, d.thumbnail) }) { Text(if (streams.any { it.label.contains("Trailer", true) }) "Download trailer" else "Download") }
                    }
                    (d?.pageUrl ?: v?.video?.link)?.let { page ->
                        OutlinedButton(onClick = { sendToYtdlnis(context, page) }) { Text("Save video") }
                    }
                    val page = d?.pageUrl ?: v?.video?.link
                    if (state.needsBrowser || (d != null && streams.isEmpty() && d.youTubeId == null && d.playerEmbed == null)) {
                        OutlinedButton(onClick = { page?.let(vm::openBrowserForDetails) }) { Text("Open in browser") }
                    }
                    if (page != null) OutlinedButton(onClick = { findRequest()?.let { playInBrowser.launch(it) } }) { Text("Play in browser") }
                    OutlinedButton(onClick = { openBrowser(context, page ?: return@OutlinedButton) }) { Text("Open page") }
                }
                if (streams.size > 1) {
                    Spacer(Modifier.height(8.dp))
                    QualityPicker(streams, streamIndex) { streamIndex = it; playing = true }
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
    // The one player node (inline over the placeholder, or expanded to the screen in fullscreen / PiP)
    if (playing && player != null) {
        val p = player!!
        val m = if (full) Modifier.fillMaxSize().background(Color.Black).then(if (pipFull) Modifier else Modifier.windowInsetsPadding(WindowInsets.displayCutout))
        else slot?.let { r ->
            Modifier.offset { androidx.compose.ui.unit.IntOffset(r.left.toInt(), r.top.toInt()) }
                .size(with(density) { r.width.toDp() }, with(density) { r.height.toDp() })
        } ?: Modifier.size(0.dp)
        Box(m) {
            VideoPlayer(p, streams.getOrNull(streamIndex), sniffedStream?.referer ?: d?.pageUrl ?: v?.video?.link, full, toggleFs,
                rotationLocked, { rotationLocked = !rotationLocked }, streams, streamIndex, { streamIndex = it; playing = true }, inPip, generatedKey = v?.video?.link)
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
fun FullscreenEffect(fullscreen: Boolean, forceLandscape: Boolean = true, rotationLocked: Boolean = false) {
    val activity = LocalContext.current.findActivity() ?: return
    DisposableEffect(fullscreen, forceLandscape, rotationLocked) {
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        activity.requestedOrientation = when {
            rotationLocked -> ActivityInfo.SCREEN_ORIENTATION_LOCKED
            fullscreen && forceLandscape -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED // follows the sensor (and the phone's auto-rotate setting)
        }
        if (fullscreen) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (!rotationLocked) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    // Leaving the player screen always releases the orientation
    DisposableEffect(Unit) { onDispose { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED } }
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
fun buildPlayer(context: Context, pageUrl: String? = null, stream: Stream? = null): ExoPlayer {
    // The site's plugin can turn the Referer/Origin off or add player headers. Cookies and the WebView's
    // user agent are applied per request by playerClient (so a CDN host only gets its own cookies).
    val (headers, ua) = playerRequestHeaders(pageUrl, stream)
    val http = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(SourceFetcher.playerClient(pageUrl))
        .setUserAgent(ua)
        .setDefaultRequestProperties(headers)
    val dataFactory = DefaultDataSource.Factory(context, http)
    return ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataFactory))
        .build().also { dataFactories[it] = dataFactory }
}

/** Headers (and User-Agent) the player sends for this page's streams; also used to pull audio for subtitles. */
internal fun playerRequestHeaders(pageUrl: String?, stream: Stream?): Pair<Map<String, String>, String> {
    val plugin = com.sneha.videotracker.core.plugin.Plugins.forUrl(pageUrl)
    val session = com.sneha.videotracker.core.BrowserSession.playbackHeaders(pageUrl)
    // A stream found in a player replays exactly what the browser sent (minus what must be recomputed per request);
    // cookies are added per request, for the playlist host and every segment host.
    val replay = stream?.headers.orEmpty().filterKeys { k -> k.lowercase() !in NOT_REPLAYED && !k.lowercase().startsWith("if-") }
    val headers = if (replay.isNotEmpty()) replay else buildMap {
        putAll(session)
        pageUrl?.let { runCatching { java.net.URI(it) }.getOrNull() }?.let { u ->
            if (plugin?.playerReferer == false) remove("Referer")
            else if ("Referer" !in this) put("Referer", pageUrl)
            if (plugin?.playerOrigin == false) remove("Origin")
            else if ("Origin" !in this) put("Origin", "${u.scheme}://${u.host}")
        }
        remove("Cookie") // host-specific; the interceptor adds the right ones
        plugin?.playerHeaders?.let { putAll(it) }
    }
    val ua = headers["User-Agent"] ?: session["User-Agent"] ?: SourceFetcher.BROWSER_UA
    return headers to ua
}

private val NOT_REPLAYED = setOf("host", "content-length", "range", "accept-encoding", "cookie", "connection", "keep-alive", "transfer-encoding", "upgrade", "te")
private val dataFactories = java.util.Collections.synchronizedMap(java.util.WeakHashMap<ExoPlayer, androidx.media3.datasource.DataSource.Factory>())

/** HLS is always played through an explicit HLS media source (master playlists bring their own audio renditions);
 *  a video-only playlist found next to a separate audio playlist is merged with it. Null for non-HLS streams. */
@OptIn(UnstableApi::class)
internal fun mediaSourceFor(player: ExoPlayer, s: Stream): androidx.media3.exoplayer.source.MediaSource? {
    if (!s.isHls) return null
    val f = dataFactories[player] ?: return null
    fun hls(url: String) = androidx.media3.exoplayer.hls.HlsMediaSource.Factory(f)
        .createMediaSource(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build())
    val video = hls(s.url)
    return s.audioUrl?.let { androidx.media3.exoplayer.source.MergingMediaSource(video, hls(it)) } ?: video
}

@OptIn(UnstableApi::class)
private fun describePlaybackError(e: androidx.media3.common.PlaybackException, s: Stream?): String {
    var cause: Throwable? = e.cause
    var http: String? = null
    var failing: String? = null
    var parse = false
    while (cause != null) {
        if (cause is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
            http = "HTTP ${cause.responseCode}"; failing = cause.dataSpec.uri.toString(); break
        }
        if (cause is java.net.UnknownHostException) { http = "can't look up the video server (blocked by your network?)"; break }
        if (cause is androidx.media3.common.ParserException) parse = true
        cause = cause.cause
    }
    val part = when {
        failing == null -> null
        failing.contains(".m3u8", true) -> "playlist"
        else -> "segment or file"
    }
    val stage = when {
        http != null && part != null -> "$part $http from ${SourceFetcher.hostOf(failing!!)}"
        http != null -> "media $http"
        parse -> "playlist or media not understood"
        else -> "media playback"
    }
    return listOfNotNull(stage, e.errorCodeName, s?.label, s?.url?.let { "url $it" }).joinToString(" · ")
}


/** YTDLnis (https://github.com/deniscerri/ytdlnis). Every build (GitHub, F-Droid, IzzyOnDroid, debug) uses this package. */
private const val YTDLNIS_PACKAGE = "com.deniscerri.ytdl"
/** YTDLnis' share receiver (opens its download card). Targeted directly because YTDLnis also registers a
 *  "Quick download" share alias, which would otherwise make Android ask which of the two to use. */
private const val YTDLNIS_SHARE_ACTIVITY = "com.deniscerri.ytdl.receiver.ShareActivity"

/** Save video: hands the page link straight to YTDLnis, which does the downloading. No checks here.
 *  If YTDLnis isn't installed, says so and falls back to the normal share sheet. */
internal fun sendToYtdlnis(context: Context, url: String) {
    fun send() = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, url)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val targets = listOf(
        send().setClassName(YTDLNIS_PACKAGE, YTDLNIS_SHARE_ACTIVITY),
        send().setPackage(YTDLNIS_PACKAGE), // if a future YTDLnis renames the receiver
    )
    for (intent in targets) {
        try { context.startActivity(intent); return } catch (_: ActivityNotFoundException) { } catch (_: SecurityException) { }
    }
    Toast.makeText(context, "YTDLnis isn't installed. Choose an app to share the link with.", Toast.LENGTH_LONG).show()
    val plain = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, url) }
    runCatching { context.startActivity(Intent.createChooser(plain, "Share link").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
