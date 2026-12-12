package com.sneha.videotracker.subs

import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import com.sneha.videotracker.core.subs.Hls
import com.sneha.videotracker.core.subs.Pcm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext

/**
 * Pulls the audio of a time range from the playing stream (MP4/progressive or HLS) and decodes it to 16 kHz mono.
 * Uses the player's own OkHttp client and headers, so sites that check Referer/cookies serve it the same way.
 */
class AudioChunkSource(private val url: String, private val client: OkHttpClient, private val headers: Map<String, String>, private val cacheDir: File) {
    private val isHls = url.contains(".m3u8", true)
    private var media: Hls.Media? = null

    /** One range-reader for the whole job, so a full-video pass doesn't refetch the index for every chunk. */
    private val progressive by lazy { HttpMediaSource(url, client, headers) }

    /** Length of the audio in ms, or null when the stream doesn't say (live/unknown). */
    suspend fun durationMs(): Long? = withContext(Dispatchers.IO) {
        if (isHls) {
            val m = media ?: run { readHls(0, 1); media }
            m?.segments?.lastOrNull()?.let { it.startMs + it.durationMs }
        } else {
            val ex = MediaExtractor()
            try {
                ex.setDataSource(progressive)
                (0 until ex.trackCount).map { ex.getTrackFormat(it) }.firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                    ?.takeIf { it.containsKey(MediaFormat.KEY_DURATION) }?.getLong(MediaFormat.KEY_DURATION)?.let { it / 1000 }?.takeIf { it > 0 }
            } finally { ex.release() }
        }
    }

    suspend fun read(startMs: Long, endMs: Long): ShortArray = withContext(Dispatchers.IO) {
        if (isHls) readHls(startMs, endMs) else readProgressive(startMs, endMs)
    }

    private fun get(u: String): okhttp3.Response {
        val b = Request.Builder().url(u); headers.forEach { (k, v) -> b.header(k, v) }
        val r = client.newCall(b.build()).execute()
        if (!r.isSuccessful) { r.close(); throw IOException("HTTP ${r.code} for audio") }
        return r
    }

    private suspend fun readHls(startMs: Long, endMs: Long): ShortArray {
        val m = media ?: run {
            var u = url; var text = get(u).use { it.body!!.string() }
            if (Hls.isMaster(text)) { u = Hls.pickForAudio(text, u) ?: throw IOException("No playable rendition"); text = get(u).use { it.body!!.string() } }
            Hls.parseMedia(text, u).also { media = it }
        }
        if (m.encrypted) throw IOException("This stream is encrypted; subtitles can't read its audio")
        val segs = Hls.covering(m, startMs, endMs)
        if (segs.isEmpty()) return ShortArray(0)
        val tmp = File.createTempFile("subs", if (m.initUri != null) ".mp4" else ".ts", cacheDir)
        try {
            tmp.outputStream().use { out ->
                m.initUri?.let { i -> get(i).use { it.body!!.byteStream().copyTo(out) } }
                for (s in segs) { coroutineContext.ensureActive(); get(s.uri).use { it.body!!.byteStream().copyTo(out) } }
            }
            val ex = MediaExtractor(); ex.setDataSource(tmp.absolutePath)
            // timestamps inside TS segments are absolute; measure from the first decoded sample
            return decode(ex, fromUs = null, startMs - segs.first().startMs, endMs - segs.first().startMs)
        } finally { tmp.delete() }
    }

    private suspend fun readProgressive(startMs: Long, endMs: Long): ShortArray {
        val ex = MediaExtractor()
        ex.setDataSource(progressive)
        return decode(ex, fromUs = startMs * 1000, startMs, endMs)
    }

    /** Decodes the first audio track. With [fromUs] seeks there (progressive); otherwise times are relative to the first sample. */
    private suspend fun decode(ex: MediaExtractor, fromUs: Long?, relStartMs: Long, relEndMs: Long): ShortArray {
        try {
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw IOException("No audio track")
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            if (fromUs != null) ex.seekTo(fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0); codec.start()
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE); var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floatPcm = false
            val out = java.io.ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var base: Long? = if (fromUs != null) 0L else null
            val startUs = relStartMs * 1000; val endUs = relEndMs * 1000
            var inputDone = false; var done = false
            try {
                while (!done) {
                    coroutineContext.ensureActive()
                    if (!inputDone) {
                        val i = codec.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                            if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                            else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { codec.outputFormat.let {
                            rate = it.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = it.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            floatPcm = it.containsKey(MediaFormat.KEY_PCM_ENCODING) && it.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT
                        } }
                        o >= 0 -> {
                            if (base == null) base = info.presentationTimeUs
                            val t = info.presentationTimeUs - base!!
                            if (info.size > 0 && t >= startUs - 100_000 && t < endUs) {
                                val buf = codec.getOutputBuffer(o)!!; val bytes = ByteArray(info.size); buf.position(info.offset); buf.get(bytes); out.write(bytes)
                            }
                            codec.releaseOutputBuffer(o, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || t >= endUs) done = true
                        }
                    }
                }
            } finally { runCatching { codec.stop() }; codec.release() }
            val b = out.toByteArray()
            val pcm = if (floatPcm) Pcm.floatBytesToShorts(b) else Pcm.s16BytesToShorts(b)
            return Pcm.toMono16k(pcm, rate, ch)
        } finally { ex.release() }
    }
}

/** Random-access reads over HTTP range requests (512 KB blocks, small LRU), for MediaExtractor. */
private class HttpMediaSource(private val url: String, private val client: OkHttpClient, private val headers: Map<String, String>) : MediaDataSource() {
    private val block = 1024 * 1024
    private val cache = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, ByteArray>?) = size > 12 }
    private var size = -1L

    override fun getSize(): Long {
        if (size < 0) fetch(0)
        return size
    }
    private fun fetch(idx: Long): ByteArray = cache[idx] ?: run {
        val from = idx * block
        val b = Request.Builder().url(url).header("Range", "bytes=$from-${from + block - 1}"); headers.forEach { (k, v) -> if (!k.equals("Range", true)) b.header(k, v) }
        client.newCall(b.build()).execute().use { r ->
            if (r.code == 416) return ByteArray(0)
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            if (size < 0) size = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: r.body?.contentLength() ?: -1
            // A server that ignores Range would make every read download the file from the start
            if (r.code != 206 && from > 0) throw IOException("The video server doesn't allow seeking, so subtitles can't read ahead")
            val bytes = if (r.code == 206) r.body!!.bytes() else r.body!!.byteStream().use { s -> s.readNBytesCompat(block) }
            cache[idx] = bytes; bytes
        }
    }
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, sz: Int): Int {
        if (size in 0..position) return -1
        var done = 0
        while (done < sz) {
            val p = position + done; val idx = p / block; val data = fetch(idx)
            val inBlock = (p - idx * block).toInt()
            if (inBlock >= data.size) break
            val n = minOf(sz - done, data.size - inBlock)
            System.arraycopy(data, inBlock, buffer, offset + done, n); done += n
        }
        return if (done == 0) -1 else done
    }
    override fun close() { } // the source is reused across extractor instances; the cache is small and bounded
}

private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
    val out = ByteArray(n); var r = 0
    while (r < n) { val k = read(out, r, n - r); if (k < 0) break; r += k }
    return out.copyOf(r)
}
