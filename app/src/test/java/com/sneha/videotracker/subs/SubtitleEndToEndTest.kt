package com.sneha.videotracker.subs

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.sneha.videotracker.core.subs.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Offline Tiny + translate, end to end: whisper.cpp output for real Spanish speech (public-domain LibriVox clip),
 * formatted exactly as whisper_jni.cpp returns it ("lang", "t0ms\tt1ms\ttext"), through WhisperJni.parse ->
 * SubtitleSession (chunk offsets, cue store) -> the player's overlay rule (cue at the current position) -> rendered text.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SubtitleEndToEndTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** whisper-cli -oj JSON -> the JNI output array. */
    private fun jniOutput(name: String): Array<String> {
        val d = JSONObject(javaClass.getResourceAsStream("/subs/$name")!!.bufferedReader().readText())
        val t = d.getJSONArray("transcription")
        return arrayOf(d.getJSONObject("result").getString("language")) + (0 until t.length()).map { i ->
            val s = t.getJSONObject(i); val o = s.getJSONObject("offsets")
            "${o.getLong("from")}\t${o.getLong("to")}\t${s.getString("text")}"
        }
    }

    @Test fun tinyTranslateCuesReachTheOverlay() = runBlocking {
        val outputs = mapOf(0L to "tiny_first10.json", 10_000L to "tiny_next25.json")
        val reads = mutableListOf<Pair<Long, Long>>()
        val engine = object : SpeechEngine {
            override val name = "On phone"
            override suspend fun recognize(pcm16k: ShortArray, translate: Boolean) = WhisperJni.parse(jniOutput(outputs.getValue(pcm16k[0].toLong())))
        }
        var pos = 0L
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val session = SubtitleSession(scope, engine, { s, e -> reads += s to e; ShortArray(16_000) { s.toInt().toShort() } }, null, "k", true,
            position = { pos }, duration = { 75_000L }, clock = { delay(5) })
        session.start()
        withTimeout(5000) { while (session.state.value.cues.size < 6) delay(10) }
        session.stop()
        // the first read is the short 10 s chunk, the next starts at 10 s
        assertEquals(0L to 10_000L, reads[0]); assertEquals(10_000L to 35_000L, reads[1])
        val cues = session.state.value.cues
        println("CUES: " + cues.joinToString(" | ") { "${it.startMs}-${it.endMs} ${it.text}" })
        println("PROGRESS: ${session.state.value.progress}")
        assertEquals("Spanish", session.state.value.language)
        assertTrue(session.state.value.progress!!.contains("done ·"))
        // timestamps are milliseconds and offset by the chunk start: the second chunk's first line starts at 10 s
        assertTrue(cues.any { it.startMs in 10_000..10_500 })
        assertTrue(cues.all { it.startMs in 0..35_000 && it.endMs <= 35_000 })

        // overlay: the cue at the playhead is drawn
        val shown = mutableStateOf(0L)
        compose.setContent {
            val cue = ChunkPlanner.cueAt(cues, shown.value)
            Box { if (cue != null) Text(cue.text, Modifier.testTag("subtitle")) }
        }
        shown.value = 1_500; compose.waitForIdle()
        compose.onNodeWithTag("subtitle").assertIsDisplayed().assertTextContains("Hamen", substring = true)
        shown.value = 12_000; compose.waitForIdle()
        compose.onNodeWithTag("subtitle").assertIsDisplayed()
        val second = ChunkPlanner.cueAt(cues, 12_000)!!
        assertTrue(second.startMs >= 10_000)
        scope.cancel()
    }
}
