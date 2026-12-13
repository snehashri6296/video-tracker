package com.sneha.videotracker

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.sneha.videotracker.ui.MainViewModel
import com.sneha.videotracker.ui.VideoTrackerApp

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    private var sharedUrl by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.sneha.videotracker.data.PlayerPrefs.init(applicationContext)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleShare(intent)
        setContent {
            val themePref by vm.theme.collectAsState()
            val dark = when (themePref) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
            val ctx = LocalContext.current
            val scheme = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
                dark -> darkColorScheme()
                else -> lightColorScheme()
            }
            MaterialTheme(colorScheme = scheme) {
                Surface { VideoTrackerApp(vm, sharedUrl, onSharedUrlConsumed = { sharedUrl = null }) }
            }
        }
    }

    /** Leaving the app while a video plays: continue in a picture-in-picture window. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val p = com.sneha.videotracker.ui.PlaybackHub.player
        if (p != null && p.isPlaying && com.sneha.videotracker.data.PlayerPrefs.state.value.pip) com.sneha.videotracker.ui.enterPip(this)
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        com.sneha.videotracker.ui.PlaybackHub.inPip.value = isInPictureInPictureMode
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    private fun handleShare(intent: Intent?) {
        // Tapping a .rse backup in a file manager opens the import (Merge / Replace)
        if (intent?.action == Intent.ACTION_VIEW && intent.data != null) { vm.readBackup(intent.data!!); return }
        if (intent?.action == Intent.ACTION_SEND) {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let { sharedUrl = Regex("""https?://\S+""").find(it)?.value ?: it }
        }
    }
}
