package com.sneha.videotracker.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sneha.videotracker.CrashLog

/** Crash log with Copy / Share / Clear, for sending to whoever fixes the app. */
@Composable
fun CrashLogView(onMessage: (String) -> Unit) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf(CrashLog.text()) }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Crash log", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        if (text.isBlank()) Text("No crashes recorded.", style = MaterialTheme.typography.bodySmall)
        else Surface(tonalElevation = 2.dp, shape = MaterialTheme.shapes.small) {
            Text(text.take(6000), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp,
                modifier = Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(8.dp))
        }
        Row {
            TextButton(enabled = text.isNotBlank(), onClick = {
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Video Tracker crash log", text)); onMessage("Crash log copied")
            }) { Text("Copy") }
            TextButton(enabled = text.isNotBlank(), onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "Video Tracker crash log").putExtra(Intent.EXTRA_TEXT, text.take(90_000))
                runCatching { ctx.startActivity(Intent.createChooser(send, "Share crash log").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }) { Text("Share") }
            TextButton(enabled = text.isNotBlank(), onClick = { CrashLog.clear(); text = ""; onMessage("Crash log cleared") }) { Text("Clear") }
        }
    }
}
