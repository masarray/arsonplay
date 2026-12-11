package com.arsonplay.mixer

import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max

/** Isolated test process: do not launch MainActivity or another PCM producer. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class BrowserSinkQualificationTest {
    @Test fun ownedVideoUsesNativeMixerSinkAndClock() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val file = File(inst.targetContext.cacheDir, "qualification-owned.mp4")
        inst.context.assets.open("owned-av.mp4").use { input -> file.outputStream().use { input.copyTo(it) } }
        val params = FloatArray(MixerControlDispatch.SIZE)
        val dispatch = MixerControlDispatch(params.size)
        val ruby = 12 * MixerControlDispatch.STRIDE
        val master = MixerControlDispatch.MAIN
        for (c in 0..13) params[c * MixerControlDispatch.STRIDE + 26] = when(c){12->100f;13->102f;else->(c+1).toFloat()}
        params[13*MixerControlDispatch.STRIDE]=6f
        for(i in MixerControlDispatch.SENDS until MixerControlDispatch.BUSES)params[i]=-60f
        params[ruby] = 4f
        params[master + 23] = 1f
        val peaks = FloatArray(30)
        val provider = MixerOutputProvider()
        val frames = AtomicInteger()
        val lastVideoUs = AtomicLong(-1)
        var player: ExoPlayer? = null
        var reader: ImageReader? = null
        fun readPeaks() { NativeAudio.readPeaks(peaks, false) }
        fun channelPeak() = max(peaks[24], peaks[25])
        fun mainPeak() = max(peaks[28], peaks[29])
        fun position(): Long {
            var result = 0L
            inst.runOnMainSync {
                val exo = requireNotNull(player)
                exo.playerError?.let { throw AssertionError("Decoder: ${it.message}", it) }
                result = exo.currentPosition
            }
            return result
        }
        fun until(label: String, timeout: Long = 12000, condition: () -> Boolean) {
            val end = SystemClock.elapsedRealtime() + timeout
            while (SystemClock.elapsedRealtime() < end) {
                if (condition()) return
                SystemClock.sleep(50)
            }
            fail(label)
        }
        try {
            NativeAudio.setSonKuEnabled(false)
            NativeAudio.setMediaPlaying(false)
            NativeAudio.resetMedia()
            assertEquals("Open output without input", 0, NativeAudio.open(-1, 0, false, false))
            assertTrue(dispatch.publish(params))
            assertArrayEquals(intArrayOf(100,0,1,102), dispatch.owners)
            val accepted = FloatArray(params.size)
            assertTrue(NativeAudio.readSession(accepted))
            assertArrayEquals(params, accepted, 0f)
            assertFalse(NativeAudio.submitSessionChanges(floatArrayOf(26f, 2f), 1))
            assertTrue(NativeAudio.readSession(accepted))
            assertArrayEquals(params, accepted, 0f)
            inst.runOnMainSync {
                reader = ImageReader.newInstance(320, 180, ImageFormat.PRIVATE, 3).also { images ->
                    images.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(Looper.getMainLooper()))
                }
                player = ExoPlayer.Builder(inst.targetContext).setAudioOutputProvider(provider).build().also { exo ->
                    exo.setVideoSurface(requireNotNull(reader).surface)
                    exo.setVideoFrameMetadataListener { pts, _, _, _ ->
                        lastVideoUs.set(pts)
                        frames.incrementAndGet()
                    }
                    exo.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(file)))
                    exo.prepare()
                    exo.play()
                }
            }
            until("Decoded video and actual mixer PCM did not advance") {
                readPeaks()
                position() > 1000 && frames.get() > 10 && channelPeak() > .02f && mainPeak() > .02f
            }
            assertTrue(provider.creations > 0)
            val avDelta = abs(lastVideoUs.get() / 1000 - position())
            assertTrue("Video scheduling vs media clock (not optical): $avDelta ms", avDelta < 400)

            params[master + 24] = 1f
            assertTrue(dispatch.publish(params))
            SystemClock.sleep(500)
            readPeaks() // clear previous peak accumulation
            until("MAIN mute did not suppress mixer output") {
                readPeaks()
                channelPeak() > .02f && mainPeak() < .0001f
            }
            params[master + 24] = 0f
            assertTrue(dispatch.publish(params))
            until("MAIN unmute failed") { readPeaks(); mainPeak() > .02f }

            inst.runOnMainSync { requireNotNull(player).pause() }
            SystemClock.sleep(400)
            val paused = position()
            SystemClock.sleep(300)
            assertTrue("Clock advanced while paused", abs(position() - paused) < 60)
            inst.runOnMainSync { requireNotNull(player).seekTo(8000); requireNotNull(player).play() }
            until("Seek/restart did not recover mixer PCM and video") {
                readPeaks()
                position() >= 8300 && channelPeak() > .02f && mainPeak() > .02f
            }
            android.util.Log.i("ArSonPlayQualification", "PASS owned A/V PCM sink, video scheduling, MAIN mute/unmute, pause and seek; no mic opened; avDeltaMs=$avDelta")
        } finally {
            inst.runOnMainSync { player?.release(); reader?.close() }
            NativeAudio.setMediaPlaying(false)
            NativeAudio.close()
            file.delete()
        }
    }
}
