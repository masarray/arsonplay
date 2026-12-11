package com.arsonplay.mixer

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors

internal class LocalPcmPlayer(private val context: Context, private val browser: Boolean = false, private val onChange: () -> Unit) {
    private fun setPlaying(on:Boolean) { if(browser) NativeAudio.setBrowserPlaying(on) else NativeAudio.setMediaPlaying(on) }
    private fun reset() { if(browser) NativeAudio.resetBrowser() else NativeAudio.resetMedia() }
    private fun pending() = if(browser) NativeAudio.pendingBrowser() else NativeAudio.pendingMedia()
    private fun push(b:ByteBuffer,offset:Int,count:Int,rate:Int) = if(browser) NativeAudio.pushBrowser(b,offset,count,rate) else NativeAudio.pushMedia(b,offset,count,rate)
    private val worker = Executors.newSingleThreadExecutor()
    private val network = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var generation = 0
    private var closed = false
    private var current: Uri? = null
    private val livePcm by lazy {
        ByteBuffer.allocateDirect(BrowserPcmBridge.frames * 8).order(ByteOrder.nativeOrder())
    }

    // WebView and the file decoder share this producer thread and cannot write
    // the Browser queue concurrently. Skipped work still returns the IPC credit.
    fun offerWebPacket(bytes: ByteArray, feedMixer: Boolean, complete: (Float, Boolean) -> Unit) {
        check(browser)
        if (closed) {
            complete(0f, false)
            return
        }
        val ticket = generation
        worker.execute {
            var peak = 0f
            var accepted = false
            if (generation == ticket) {
                val packet = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val rate = packet.int
                if (rate in 8000..192000) {
                    livePcm.clear()
                    while (packet.hasRemaining()) {
                        val raw = packet.float
                        val sample = if (raw.isFinite()) raw.coerceIn(-1f, 1f) else 0f
                        peak = maxOf(peak, kotlin.math.abs(sample))
                        livePcm.putFloat(sample)
                    }
                    accepted = !feedMixer || NativeAudio.pushBrowserLive(livePcm, BrowserPcmBridge.frames, rate)
                }
            }
            main.post {
                complete(if (generation == ticket) peak else 0f, generation == ticket && accepted)
            }
        }
    }

    fun resetWebPlayback(enabled: Boolean) {
        check(browser)
        if (closed) return
        setPlaying(false)
        val ticket = ++generation
        worker.execute {
            if (generation == ticket) {
                reset()
                if (enabled) main.post { if (generation == ticket) setPlaying(true) }
            }
        }
    }

    private var ready = false
    private var currentAudioOnly = false
    var playing = false
        private set
    var loading = false
        private set
    var error: String? = null
        private set

    fun play(uri: Uri, replace: Boolean = false, audioOnly: Boolean = false) {
        if (closed) return
        error = null
        playing = true
        if (replace || current != uri || currentAudioOnly != audioOnly) {
            current = uri
            currentAudioOnly = audioOnly
            ready = false
            loading = uri.scheme.equals("https", true)
            setPlaying(false)
            val ticket = ++generation
            if (loading) network.execute { stage(uri, ticket, audioOnly) }
            else worker.execute { decode(uri, ticket, audioOnly = audioOnly) }
        } else {
            setPlaying(ready)
        }
        onChange()
    }

    fun pause() {
        if (!playing) return
        if (loading) {
            ++generation
            current = null
            loading = false
        }
        playing = false
        setPlaying(false)
        onChange()
    }

    fun stop() {
        ++generation
        setPlaying(false)
        current = null
        ready = false
        playing = false
        loading = false
        error = null
        onChange()
    }

    fun close() {
        if (closed) return
        closed = true
        ++generation
        setPlaying(false)
        network.shutdownNow()
        worker.shutdown()
    }

    private fun stage(uri: Uri, ticket: Int, audioOnly: Boolean) {
        if (ticket != generation) return
        val file = try {
            val source = requireNotNull(RemoteAudio.address(uri.toString())) { "HTTPS audio link required" }
            RemoteAudio.stage(source, context.cacheDir, audioOnly) { ticket == generation }
        } catch (exception: Exception) {
            finish(ticket, sourceError(exception))
            return
        }
        main.post {
            if (ticket == generation) worker.execute { decode(Uri.fromFile(file), ticket, file, audioOnly) }
            else file.delete()
        }
    }

    private fun decode(uri: Uri, ticket: Int, staged: File? = null, audioOnly: Boolean = false) {
        if (ticket != generation) {
            staged?.delete()
            return
        }
        reset()
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            if (staged == null) extractor.setDataSource(context, uri, null)
            else extractor.setDataSource(staged.absolutePath)
            if (audioOnly) require((0 until extractor.trackCount).none {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }) { "Browser mixer supports audio files only" }
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No audio track")
            val format = extractor.getTrackFormat(track)
            val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
            extractor.selectTrack(track)
            val sink = Sink(ticket)
            if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
                sink.format(format)
                val buffer = ByteBuffer.allocateDirect(rawCapacity(format))
                while (ticket == generation) {
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    buffer.position(0)
                    buffer.limit(size)
                    sink.queue(buffer)
                    extractor.advance()
                }
            } else if (ticket == generation) {
                val decoder = MediaCodec.createDecoderByType(mime)
                codec = decoder
                decoder.configure(format, null, null, 0)
                decoder.start()
                var formatKnown = false
                var inputDone = false
                var outputDone = false
                val info = MediaCodec.BufferInfo()
                var latest = SystemClock.elapsedRealtime()
                while (ticket == generation && !outputDone) {
                    var progressed = false
                    val feed = if (inputDone) -1 else decoder.dequeueInputBuffer(5_000)
                    if (feed >= 0) {
                        val input = requireNotNull(decoder.getInputBuffer(feed))
                        input.clear()
                        val size = extractor.readSampleData(input, 0)
                        inputDone = size < 0
                        decoder.queueInputBuffer(feed, 0, size.coerceAtLeast(0),
                            extractor.sampleTime.coerceAtLeast(0), if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        if (!inputDone) extractor.advance()
                        progressed = true
                    }
                    when (val index = decoder.dequeueOutputBuffer(info, 5_000)) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            sink.format(decoder.outputFormat)
                            formatKnown = true
                            progressed = true
                        }
                        in 0..Int.MAX_VALUE -> {
                            try {
                                if (info.size > 0) {
                                    if (!formatKnown) {
                                        sink.format(decoder.getOutputFormat(index))
                                        formatKnown = true
                                    }
                                    requireNotNull(decoder.getOutputBuffer(index)).apply {
                                        limit(info.offset + info.size)
                                        position(info.offset)
                                        sink.queue(this)
                                    }
                                }
                                outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                                progressed = true
                            } finally {
                                decoder.releaseOutputBuffer(index, false)
                            }
                        }
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (progressed) latest = now
                    else require(now - latest < 5_000) { "Audio decoder did not respond" }
                }
            }
            while (ticket == generation && pending() > 0) Thread.sleep(10)
            finish(ticket, null)
        } catch (exception: Exception) {
            finish(ticket, sourceError(exception))
        } finally {
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            staged?.delete()
        }
    }

    private fun sourceError(exception: Exception): String = when (exception) {
        is RemoteAudio.SourceException -> exception.message.orEmpty()
        is java.net.SocketTimeoutException -> "Audio server timed out"
        is IllegalArgumentException -> exception.message ?: "Unsupported audio file"
        else -> "Audio source unavailable"
    }

    private fun finish(ticket: Int, failure: String?) {
        main.post {
            if (ticket != generation) return@post
            setPlaying(false)
            playing = false
            current = null
            ready = false
            loading = false
            error = failure
            onChange()
        }
    }

    private inner class Sink(private val ticket: Int) {
        private val stereo = ByteBuffer.allocateDirect(1024 * 2 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        private var rate = 48000
        private var channels = 2
        private var encoding = AudioFormat.ENCODING_PCM_16BIT
        private var bytes = 2
        private var started = false

        fun format(format: MediaFormat) {
            rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING)
                else AudioFormat.ENCODING_PCM_16BIT
            require(channels in 1..2 && rate in 8000..384000) { "Choose a mono or stereo audio file" }
            bytes = when (encoding) {
                AudioFormat.ENCODING_PCM_8BIT -> 1
                AudioFormat.ENCODING_PCM_16BIT -> 2
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
                AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
                else -> throw IllegalArgumentException("PCM encoding unavailable")
            }
        }

        fun queue(buffer: ByteBuffer) {
            buffer.order(ByteOrder.nativeOrder())
            while (ticket == generation && buffer.remaining() >= channels * bytes) {
                val count = minOf(1024, buffer.remaining() / (channels * bytes))
                stereo.clear()
                repeat(count) {
                    val left = sample(buffer)
                    stereo.putFloat(left)
                    stereo.putFloat(if (channels == 2) sample(buffer) else left)
                }
                var sent = 0
                while (ticket == generation && sent < count) {
                    val written = push(stereo, sent, count - sent, rate)
                    sent += written
                    if (written == 0) Thread.sleep(4)
                    else if (!started) {
                        started = true
                        main.post {
                            if (ticket == generation) {
                                ready = true
                                loading = false
                                setPlaying(playing)
                                onChange()
                            }
                        }
                    }
                }
            }
        }

        private fun sample(buffer: ByteBuffer): Float = when (encoding) {
            AudioFormat.ENCODING_PCM_8BIT -> ((buffer.get().toInt() and 255) - 128) / 128f
            AudioFormat.ENCODING_PCM_16BIT -> buffer.short / 32768f
            AudioFormat.ENCODING_PCM_FLOAT -> buffer.float
            AudioFormat.ENCODING_PCM_32BIT -> buffer.int / 2147483648f
            else -> ((buffer.get().toInt() and 255) or ((buffer.get().toInt() and 255) shl 8) or
                (buffer.get().toInt() shl 16)) / 8388608f
        }
    }

    private fun rawCapacity(format: MediaFormat): Int = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))
        format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceIn(64 * 1024, 2 * 1024 * 1024)
    else 64 * 1024
}
