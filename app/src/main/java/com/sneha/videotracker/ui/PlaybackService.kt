package com.sneha.videotracker.ui

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.flow.MutableStateFlow

/** The player that is on screen, shared with the media notification service and picture-in-picture. */
object PlaybackHub {
    @Volatile var player: ExoPlayer? = null
    val inPip = MutableStateFlow(false)
}

/** Background audio with a media notification (play/pause/seek from the shade and lock screen). */
@UnstableApi
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        val p = PlaybackHub.player ?: return null
        val s = session
        if (s != null && s.player === p) return s
        s?.release()
        return MediaSession.Builder(this, p).setId("vt-${System.identityHashCode(p)}").build().also { session = it }
    }

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.release(); session = null
        super.onDestroy()
    }
}
