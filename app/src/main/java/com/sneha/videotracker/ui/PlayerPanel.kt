package com.sneha.videotracker.ui

import androidx.annotation.OptIn
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import com.sneha.videotracker.core.Stream
import com.sneha.videotracker.subs.SubsMode
import com.sneha.videotracker.subs.SubsSettings
import com.sneha.videotracker.subs.SubsSize

/** One choice in a picker. */
data class Opt(val label: String, val selected: Boolean, val action: () -> Unit)

/**
 * The player's settings as a modal bottom sheet. It is its own window, so it always draws above the video surface,
 * in portrait and in immersive fullscreen, inside the system insets, and scrolls when it doesn't fit.
 */
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerPanelSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom) }) { content() }
}

@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayerPanelContent(
    speed: Float, onSpeed: (Float) -> Unit,
    fit: FitMode, onFit: (FitMode) -> Unit, zoom: Float, onResetZoom: () -> Unit,
    rotationLocked: Boolean, onToggleRotationLock: () -> Unit,
    quality: List<Opt>, audio: List<Opt>,
    ccOn: Boolean, onCc: (Boolean) -> Unit,
    settings: SubsSettings, onSettings: ((SubsSettings) -> SubsSettings) -> Unit,
    generatedLabel: String? = null, useGenerated: Boolean = true, onUseGenerated: (Boolean) -> Unit = {},
) {
    Column(Modifier.fillMaxWidth().heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
        Text("Player settings", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 16.dp, bottom = 8.dp))
        HorizontalDivider()
        Section("Playback", "Speed ${fmtSpeed(speed)} · background audio ${if (settings.backgroundAudio) "on" else "off"}") {
            SubLabel("Speed")
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SPEEDS.forEach { s -> FilterChip(selected = s == speed, onClick = { onSpeed(s) }, label = { Text(fmtSpeed(s)) }) }
            }
            SwitchRow("Resume where I left off", "Start each video from where you stopped it", settings.resume) { v -> onSettings { it.copy(resume = v) } }
            SwitchRow("Background audio", "Keep playing with a media notification when you leave the app", settings.backgroundAudio) { v -> onSettings { it.copy(backgroundAudio = v) } }
            SwitchRow("Picture-in-picture", "Small floating window when you go home", settings.pip) { v -> onSettings { it.copy(pip = v) } }
        }
        Section("Picture", "${fit.label}${if (zoom > 1.01f) " · zoom ${(zoom * 100).toInt()}%" else ""}${if (rotationLocked) " · rotation locked" else ""}") {
            SubLabel("Fit")
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FitMode.entries.forEach { m -> FilterChip(selected = m == fit, onClick = { onFit(m) }, label = { Text(when (m) { FitMode.FIT -> "Fit"; FitMode.CROP -> "Crop to fill"; FitMode.STRETCH -> "Stretch" }) }) }
            }
            SubLabel("Zoom")
            Row(Modifier.padding(horizontal = 16.dp)) {
                Text("Pinch the video to zoom. Now ${(zoom * 100).toInt()}%", Modifier.weight(1f).padding(top = 12.dp))
                TextButton(onClick = onResetZoom, enabled = zoom > 1.01f) { Text("Reset") }
            }
            SwitchRow("Lock rotation", "Keep the current orientation when the phone turns", rotationLocked) { onToggleRotationLock() }
        }
        Section("Quality and audio", quality.firstOrNull { it.selected }?.label ?: "Auto") {
            SubLabel("Quality")
            if (quality.isEmpty()) Text("This video has a single quality.", Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            quality.forEach { o -> OptionRow(o.label, o.selected, o.action) }
            SubLabel("Audio track")
            if (audio.size < 2) Text("This video has one audio track.", Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            else audio.forEach { o -> OptionRow(o.label, o.selected, o.action) }
        }
        Section("Subtitles", if (!ccOn) "Off" else if (generatedLabel != null && useGenerated) generatedLabel
                else "${if (settings.translate) "English" else "Original language"} · ${if (settings.online) "online" else "on phone"}") {
            SwitchRow("Subtitles", if (generatedLabel != null) "Generated subtitles are ready for this video" else "Live subtitles for any spoken language", ccOn) { onCc(it) }
            if (generatedLabel != null) {
                SubLabel("Track")
                OptionRow(generatedLabel, useGenerated) { onUseGenerated(true) }
                OptionRow("Live (recognise while playing)", !useGenerated) { onUseGenerated(false) }
            }
            SubLabel("Language")
            OptionRow("English (translate)", settings.translate) { onSettings { it.copy(translate = true) } }
            OptionRow("Original language", !settings.translate) { onSettings { it.copy(translate = false) } }
            SubLabel("Size")
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SubsSize.entries.forEach { z -> FilterChip(selected = settings.size == z, onClick = { onSettings { it.copy(size = z) } }, label = { Text(z.label) }) }
            }
            SubLabel("Engine")
            SubsMode.entries.forEach { m -> OptionRow(m.label, settings.mode == m) { onSettings { it.copy(mode = m) } } }
            Text("Groq key and offline models: Settings > Subtitles.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        Spacer(Modifier.height(16.dp))
    }
}

internal fun fmtSpeed(s: Float) = if (s == 1f) "Normal" else "${if (s % 1f == 0f) s.toInt().toString() else s.toString()}x"

@Composable
fun rememberTracks(player: Player): Tracks {
    var tracks by remember(player) { mutableStateOf(player.currentTracks) }
    DisposableEffect(player) {
        val l = object : Player.Listener { override fun onTracksChanged(t: Tracks) { tracks = t } }
        player.addListener(l); onDispose { player.removeListener(l) }
    }
    return tracks
}

/** Auto + each HLS quality level (highest first) + the page's other streams. */
@OptIn(UnstableApi::class)
fun qualityOptions(player: Player, tracks: Tracks, streams: List<Stream>, streamIndex: Int, onPickStream: (Int) -> Unit): List<Opt> {
    val out = mutableListOf<Opt>()
    val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO && it.length > 1 }
    val overridden = player.trackSelectionParameters.overrides.keys.any { it.type == C.TRACK_TYPE_VIDEO }
    if (groups.isNotEmpty()) out += Opt("Auto", !overridden) { player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO).build() }
    groups.forEach { g ->
        (0 until g.length).sortedByDescending { g.getTrackFormat(it).height }.forEach { i ->
            val f = g.getTrackFormat(i)
            out += Opt("${f.height}p" + if (f.bitrate > 0) " · ${f.bitrate / 1000} kbps" else "", overridden && g.isTrackSelected(i)) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
            }
        }
    }
    if (streams.size > 1) streams.forEachIndexed { i, s -> out += Opt("Stream: ${s.label}", i == streamIndex) { onPickStream(i) } }
    return out
}

@OptIn(UnstableApi::class)
fun audioOptions(player: Player, tracks: Tracks): List<Opt> =
    tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { g -> (0 until g.length).map { g to it } }.mapIndexed { k, (g, i) ->
        val f = g.getTrackFormat(i)
        Opt(listOfNotNull(f.label, f.language).joinToString(" · ").ifBlank { "Track ${k + 1}" }, g.isTrackSelected(i)) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
        }
    }
