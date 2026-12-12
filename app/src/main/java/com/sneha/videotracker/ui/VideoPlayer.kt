package com.sneha.videotracker.ui

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.sneha.videotracker.core.SourceFetcher
import com.sneha.videotracker.core.Stream
import com.sneha.videotracker.core.subs.ChunkPlanner
import com.sneha.videotracker.core.subs.SubtitleCache
import com.sneha.videotracker.subs.*
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.abs

enum class FitMode(val label: String, val resize: Int) {
    FIT("Fit", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    CROP("Crop", AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    STRETCH("Stretch", AspectRatioFrameLayout.RESIZE_MODE_FILL),
}

internal val SPEEDS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)

internal fun formatMs(ms: Long): String {
    val s = (ms.coerceAtLeast(0) / 1000); val h = s / 3600; val m = s / 60 % 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** Horizontal swipe: a full-width swipe moves 90 s. */
internal fun seekTargetFor(startMs: Long, dxFraction: Float, durationMs: Long): Long {
    val t = startMs + (dxFraction * 90_000).toLong()
    return if (durationMs > 0) t.coerceIn(0, durationMs) else t.coerceAtLeast(0)
}

/**
 * The app's video player: Media3 PlayerView plus gestures (left swipe brightness, right swipe volume, horizontal seek,
 * double-tap ±10 s, pinch zoom), fit/crop/stretch, speed, quality and audio pickers, screen lock, rotation lock,
 * picture-in-picture, keep-screen-on, background audio, and live subtitles.
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoPlayer(
    player: ExoPlayer,
    stream: Stream?,
    pageUrl: String?,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    rotationLocked: Boolean = false,
    onToggleRotationLock: () -> Unit = {},
    streams: List<Stream> = emptyList(),
    streamIndex: Int = 0,
    onPickStream: (Int) -> Unit = {},
    inPip: Boolean = false,
) {
    val context = LocalContext.current
    val activity = context.findActivityOrNull()
    val settings by SubsPrefs.state.collectAsStateWithLifecycle()
    var fit by remember { mutableStateOf(FitMode.FIT) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var locked by remember { mutableStateOf(false) }
    var controls by remember { mutableStateOf(true) }
    var indicator by remember { mutableStateOf<String?>(null) }
    var indicatorAt by remember { mutableLongStateOf(0L) }
    var speed by remember(player) { mutableFloatStateOf(player.playbackParameters.speed) }
    var ccOn by remember(settings.enabled) { mutableStateOf(settings.enabled) }
    var viewRef by remember { mutableStateOf<PlayerView?>(null) }
    fun show(t: String) { indicator = t; indicatorAt = System.currentTimeMillis() }
    LaunchedEffect(indicatorAt) { delay(900); if (System.currentTimeMillis() - indicatorAt >= 850) indicator = null }

    // Keep the screen on while playing
    DisposableEffect(player, viewRef) {
        val l = object : Player.Listener { override fun onIsPlayingChanged(isPlaying: Boolean) { viewRef?.keepScreenOn = isPlaying } }
        viewRef?.keepScreenOn = player.isPlaying
        player.addListener(l); PlaybackHub.player = player
        onDispose { player.removeListener(l); viewRef?.keepScreenOn = false }
    }
    // Background audio: a media session (notification + lock screen controls) while this player exists
    DisposableEffect(player, settings.backgroundAudio) {
        var controller: MediaController? = null
        val future = if (settings.backgroundAudio) runCatching {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).buildAsync()
        }.getOrNull() else null
        future?.addListener({ controller = runCatching { future.get() }.getOrNull() }, androidx.core.content.ContextCompat.getMainExecutor(context))
        onDispose { controller?.release(); future?.cancel(true) }
    }
    // Without background audio, pause when the app leaves the screen (except in picture-in-picture)
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, player, settings.backgroundAudio) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP && !settings.backgroundAudio && !PlaybackHub.inPip.value) player.pause()
        }
        lifecycle.addObserver(obs); onDispose { lifecycle.removeObserver(obs) }
    }

    // Live subtitles
    val subsKey = (pageUrl ?: stream?.url).orEmpty()
    val session = remember(player, stream?.url, ccOn, settings.online, settings.translate, settings.model, settings.groqKey.isNotBlank()) {
        val s = stream
        if (!ccOn || s == null || (settings.online && settings.groqKey.isBlank()) || !s.url.startsWith("http")) null else {
            val (headers, ua) = playerRequestHeaders(pageUrl, s)
            val audio = AudioChunkSource(s.audioUrl ?: s.url, SourceFetcher.playerClient(pageUrl), headers + ("User-Agent" to ua), context.cacheDir)
            val engine: SpeechEngine = if (settings.online) GroqEngine(settings.groqKey) else LocalWhisperEngine(context.applicationContext, settings.model)
            val mode = if (settings.online) "groq" else "local-${settings.model.name}"
            SubtitleSession(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default), engine, audio::read,
                SubtitleCache(File(context.filesDir, "subtitles")), SubtitleCache.key(subsKey, mode, settings.translate), settings.translate,
                position = { PlayerPos.position }, duration = { PlayerPos.duration.takeIf { it > 0 } })
        }
    }
    DisposableEffect(session, player) {
        val s = session ?: return@DisposableEffect onDispose { }
        val l = object : Player.Listener {
            override fun onPositionDiscontinuity(o: Player.PositionInfo, n: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) { PlayerPos.position = n.positionMs; s.onSeek() }
            }
        }
        player.addListener(l); s.start()
        onDispose { player.removeListener(l); s.stop(); (s as? AutoCloseable)?.close() }
    }
    var posMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(player) {
        while (true) { PlayerPos.position = player.currentPosition; PlayerPos.duration = player.duration; posMs = PlayerPos.position; delay(150) }
    }
    val subsState = session?.state?.collectAsStateWithLifecycle()?.value
    var langShownFor by remember(session) { mutableStateOf<String?>(null) }
    var langVisible by remember(session) { mutableStateOf(false) }
    LaunchedEffect(subsState?.language) {
        val l = subsState?.language ?: return@LaunchedEffect
        if (l != langShownFor) { langShownFor = l; langVisible = true; delay(4000); langVisible = false }
    }
    val modelProgress by ModelManager.progress.collectAsStateWithLifecycle()
    var askModel by remember(session) { mutableStateOf(false) }
    LaunchedEffect(subsState?.status) { if (subsState?.status == "NO_MODEL") askModel = true }
    if (askModel) ModelPickerDialog({ askModel = false; if (ModelManager.installed(context).isNotEmpty() || ModelManager.downloads.value.isNotEmpty()) session?.start() }) {
        android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show()
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    setShowNextButton(false); setShowPreviousButton(false)
                    setFullscreenButtonClickListener { onToggleFullscreen() }
                    setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v -> controls = v == android.view.View.VISIBLE })
                    viewRef = this
                }
            },
            update = { v ->
                v.player = player; v.resizeMode = fit.resize
                v.useController = !locked && !inPip
            },
            modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom },
        )
        if (!inPip) GestureLayer(player, locked, activity, onTap = { viewRef?.let { if (it.isControllerFullyVisible) it.hideController() else it.showController() } },
            onZoom = { z -> zoom = (zoom * z).coerceIn(1f, 4f); show("Zoom ${(zoom * 100).toInt()}%") }, show = ::show)

        // Subtitles
        val cue = subsState?.cues?.let { ChunkPlanner.cueAt(it, posMs) }
        if (cue != null) Text(cue.text, color = Color.White, fontSize = settings.size.sp.sp, textAlign = TextAlign.Center, fontWeight = FontWeight.Medium,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = if (controls && !inPip) 72.dp else 16.dp, start = 24.dp, end = 24.dp)
                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 2.dp))
        Column(Modifier.align(Alignment.TopStart).padding(top = if (controls && !locked) 52.dp else 8.dp, start = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (langVisible && langShownFor != null) Chip("Spoken: $langShownFor" + if (settings.translate) " → English" else "")
            modelProgress?.let { if (session != null) Chip("Downloading speech model ${(it * 100).toInt()}%") }
            subsState?.status?.takeIf { it != "NO_MODEL" }?.let { Chip(it) }
            if (ccOn && settings.online && settings.groqKey.isBlank()) Chip("Add a Groq API key in Settings > Subtitles, or choose Offline")
        }
        indicator?.let { Text(it, color = Color.White, fontSize = 18.sp, modifier = Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp)).padding(horizontal = 16.dp, vertical = 8.dp)) }

        if (locked && !inPip) {
            TextButton(onClick = { locked = false; viewRef?.showController() }, modifier = Modifier.align(Alignment.CenterStart).padding(8.dp).background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(20.dp))) {
                Text("🔓 Unlock", color = Color.White)
            }
        } else if (controls && !inPip) {
            Row(Modifier.align(Alignment.TopEnd).fillMaxWidth().background(Color.Black.copy(alpha = 0.35f)).padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                Btn("🔒") { locked = true; viewRef?.hideController(); show("Screen locked") }
                Btn(if (rotationLocked) "⟲ Locked" else "⟲ Auto") { onToggleRotationLock() }
                Btn(fit.label) { fit = FitMode.entries[(fit.ordinal + 1) % FitMode.entries.size]; zoom = 1f; show(fit.label) }
                Menu(if (speed == 1f) "1x" else "${speed}x", SPEEDS.map { (if (it == 1f) "Normal" else "${it}x") to (it == speed) }) { i ->
                    speed = SPEEDS[i]; player.setPlaybackSpeed(speed); show("Speed ${speed}x")
                }
                QualityMenu(player, streams, streamIndex, onPickStream)
                AudioMenu(player)
                Menu("CC" + if (ccOn) " ●" else "", listOf((if (ccOn) "Subtitles off" else "Subtitles on") to false) + SubsSize.entries.map { "Size: ${it.label}" to (it == settings.size) } +
                        listOf((if (settings.translate) "Show original language" else "Translate to English") to false)) { i ->
                    when {
                        i == 0 -> ccOn = !ccOn
                        i <= SubsSize.entries.size -> SubsPrefs.update(context) { it.copy(size = SubsSize.entries[i - 1]) }
                        else -> SubsPrefs.update(context) { it.copy(translate = !it.translate) }
                    }
                }
                if (android.os.Build.VERSION.SDK_INT >= 26 && activity != null) Btn("PiP") { enterPip(activity) }
            }
        }
    }
}

/** Last known playhead, read off the main thread by the subtitle session. */
internal object PlayerPos { @Volatile var position = 0L; @Volatile var duration = 0L }

@Composable private fun Chip(t: String) = Text(t, color = Color.White, fontSize = 12.sp,
    modifier = Modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 3.dp))

@Composable private fun Btn(t: String, onClick: () -> Unit) = TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 8.dp)) { Text(t, color = Color.White, fontSize = 13.sp) }

@Composable private fun Menu(label: String, items: List<Pair<String, Boolean>>, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Btn(label) { open = true }
        DropdownMenu(open, { open = false }) {
            items.forEachIndexed { i, (t, sel) -> DropdownMenuItem(text = { Text(if (sel) "✓ $t" else t) }, onClick = { open = false; onPick(i) }) }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable private fun QualityMenu(player: ExoPlayer, streams: List<Stream>, streamIndex: Int, onPickStream: (Int) -> Unit) {
    var tracks by remember { mutableStateOf(player.currentTracks) }
    DisposableEffect(player) {
        val l = object : Player.Listener { override fun onTracksChanged(t: androidx.media3.common.Tracks) { tracks = t } }
        player.addListener(l); onDispose { player.removeListener(l) }
    }
    val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
    val options = mutableListOf<Pair<String, () -> Unit>>()
    val hasOverride = player.trackSelectionParameters.overrides.keys.any { it.type == C.TRACK_TYPE_VIDEO }
    if (groups.any { it.length > 1 }) options += ((if (!hasOverride) "✓ " else "") + "Auto") to { player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).build() }
    groups.forEach { g ->
        if (g.length > 1) (0 until g.length).sortedByDescending { g.getTrackFormat(it).height }.forEach { i ->
            val f = g.getTrackFormat(i)
            options += ((if (hasOverride && g.isTrackSelected(i)) "✓ " else "") + "${f.height}p" + (if (f.bitrate > 0) " · ${f.bitrate / 1000} kbps" else "")) to {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
            }
        }
    }
    if (streams.size > 1) streams.forEachIndexed { i, s -> options += ((if (i == streamIndex) "✓ " else "") + "Stream: ${s.label}") to { onPickStream(i) } }
    if (options.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box {
        Btn("Quality") { open = true }
        DropdownMenu(open, { open = false }) { options.forEach { (t, a) -> DropdownMenuItem(text = { Text(t) }, onClick = { open = false; a() }) } }
    }
}

@OptIn(UnstableApi::class)
@Composable private fun AudioMenu(player: ExoPlayer) {
    var tracks by remember { mutableStateOf(player.currentTracks) }
    DisposableEffect(player) {
        val l = object : Player.Listener { override fun onTracksChanged(t: androidx.media3.common.Tracks) { tracks = t } }
        player.addListener(l); onDispose { player.removeListener(l) }
    }
    val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { g -> (0 until g.length).map { g to it } }
    if (audio.size < 2) return
    Menu("Audio", audio.map { (g, i) -> val f = g.getTrackFormat(i); (listOfNotNull(f.label, f.language).joinToString(" · ").ifBlank { "Track ${i + 1}" }) to g.isTrackSelected(i) }) { k ->
        val (g, i) = audio[k]
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
    }
}

@Composable
private fun GestureLayer(player: ExoPlayer, locked: Boolean, activity: Activity?, onTap: () -> Unit, onZoom: (Float) -> Unit, show: (String) -> Unit) {
    val context = LocalContext.current
    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    Box(Modifier.fillMaxSize()
        .pointerInput(locked) {
            detectTapGestures(onTap = { if (!locked) onTap() }, onDoubleTap = { p ->
                if (locked) return@detectTapGestures
                val fwd = p.x > size.width / 2
                val t = (player.currentPosition + if (fwd) 10_000 else -10_000).coerceAtLeast(0)
                player.seekTo(t); show(if (fwd) "+10 s ⏩" else "⏪ −10 s")
            })
        }
        .pointerInput(locked) {
            if (locked) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var mode = 0 // 1 brightness, 2 volume, 3 seek, 4 zoom
                var total = Offset.Zero
                val startPos = player.currentPosition
                var target = startPos
                val startB = activity?.window?.attributes?.screenBrightness?.takeIf { it >= 0 } ?: 0.5f
                val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val startVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                // ignore swipes starting at the very top/bottom (system bar gestures)
                val edge = down.position.y < size.height * 0.06f || down.position.y > size.height * 0.94f
                while (true) {
                    val ev = awaitPointerEvent()
                    if (ev.changes.none { it.pressed }) break
                    if (ev.changes.size >= 2) { mode = 4; onZoom(ev.calculateZoom()); ev.changes.forEach { it.consume() }; continue }
                    if (edge) continue
                    val c = ev.changes.first()
                    total += c.positionChange()
                    if (mode == 0 && total.getDistance() > viewConfiguration.touchSlop * 1.5f) {
                        mode = if (abs(total.x) > abs(total.y)) 3 else if (down.position.x < size.width / 2) 1 else 2
                    }
                    when (mode) {
                        1 -> activity?.window?.let { w ->
                            val b = (startB - total.y / size.height * 1.3f).coerceIn(0.01f, 1f)
                            w.attributes = w.attributes.also { it.screenBrightness = b }; show("☀ ${(b * 100).toInt()}%")
                        }
                        2 -> {
                            val v = (startVol - total.y / size.height * 1.3f * maxVol).toInt().coerceIn(0, maxVol)
                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0); show("🔊 ${v * 100 / maxOf(1, maxVol)}%")
                        }
                        3 -> {
                            target = seekTargetFor(startPos, total.x / size.width, player.duration)
                            val d = (target - startPos) / 1000
                            show("${if (d >= 0) "+" else "−"}${abs(d)} s · ${formatMs(target)} / ${formatMs(player.duration)}")
                        }
                    }
                    if (mode != 0) c.consume()
                }
                if (mode == 3) player.seekTo(target)
            }
        })
}

internal fun enterPip(activity: Activity): Boolean {
    if (android.os.Build.VERSION.SDK_INT < 26) return false
    return runCatching {
        activity.enterPictureInPictureMode(android.app.PictureInPictureParams.Builder().setAspectRatio(android.util.Rational(16, 9)).build())
    }.getOrDefault(false)
}

internal tailrec fun Context.findActivityOrNull(): Activity? = when (this) {
    is Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivityOrNull()
    else -> null
}
