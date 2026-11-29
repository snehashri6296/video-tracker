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
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.sneha.videotracker.core.SourceFetcher
import com.sneha.videotracker.core.Stream
import com.sneha.videotracker.core.VideoDetails

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DetailsScreen(vm: MainViewModel, onBack: () -> Unit) {
    val video by vm.openVideo.collectAsStateWithLifecycle()
    val state by vm.details.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val d = state.details
    val v = video

    var streamIndex by remember(d) { mutableIntStateOf(0) }
    var playing by remember(d) { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(false) }
    val player = remember(d) {
        if (d == null || d.streams.isEmpty()) null else ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(
                DefaultHttpDataSource.Factory().setUserAgent(SourceFetcher.APP_UA).setAllowCrossProtocolRedirects(true)))
            .build()
    }
    DisposableEffect(player) { onDispose { player?.release() } }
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
                state.error?.let { Spacer(Modifier.height(8.dp)); Text("Couldn't load details: $it", color = MaterialTheme.colorScheme.error) }
                if (d != null && !state.loading && d.streams.isEmpty() && d.youTubeId == null) {
                    Spacer(Modifier.height(8.dp))
                    Text("No public video stream found on this page. Use Open page to watch it on the site.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                Spacer(Modifier.height(12.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (d?.youTubeId != null) Button(onClick = { openYouTube(context, d.youTubeId) }) { Text("Play in YouTube") }
                    if (player != null && !playing) Button(onClick = { playing = true }) { Text(if (d!!.streams.first().label.contains("Trailer", true)) "Play trailer" else "Play") }
                    d?.downloadUrl?.let { url ->
                        OutlinedButton(onClick = { download(context, url, d.title) }) { Text(if (d.streams.any { it.label.contains("Trailer", true) }) "Download trailer" else "Download") }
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
private fun PlayerSurface(player: ExoPlayer, isFullscreen: Boolean, onToggleFullscreen: () -> Unit) {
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
private fun FullscreenEffect(fullscreen: Boolean) {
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

private fun download(context: Context, url: String, title: String) {
    val safe = title.replace(Regex("""[^\w\- ]+"""), "").trim().take(80).ifBlank { "video" }
    val ext = Regex("""\.(mp4|m4v|webm|mov)(\?|$)""", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1) ?: "mp4"
    val req = DownloadManager.Request(Uri.parse(url))
        .setTitle(title)
        .setDescription("Video Tracker download")
        .addRequestHeader("User-Agent", SourceFetcher.APP_UA)
        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        req.setDestinationInExternalPublicDir(Environment.DIRECTORY_MOVIES, "VideoTracker/$safe.$ext")
    } else {
        // Android 8-9: app's own Movies folder (no storage permission needed)
        req.setDestinationInExternalFilesDir(context, Environment.DIRECTORY_MOVIES, "$safe.$ext")
    }
    runCatching {
        (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
        Toast.makeText(context, "Downloading to Movies/VideoTracker", Toast.LENGTH_SHORT).show()
    }.onFailure { Toast.makeText(context, "Download failed: ${it.message}", Toast.LENGTH_LONG).show() }
}
