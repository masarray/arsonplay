package com.arsonplay.mixer

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

@RunWith(AndroidJUnit4::class)
class WebViewPcmQualificationTest {
    @Test fun offlineMixerCheckUsesTheProductionBrowserAndRealStereoPcm() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val activity = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun descendants(view: android.view.View): Sequence<android.view.View> = sequence {
            yield(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
        }
        fun onMain(action: () -> Unit) = inst.runOnMainSync(action)
        fun await(label: String, predicate: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 15000
            while (SystemClock.elapsedRealtime() < deadline) {
                if (predicate()) return
                SystemClock.sleep(100)
            }
            fail(label)
        }
        var web: WebView? = null
        try {
            val root = activity.findViewById<android.view.View>(android.R.id.content)
            onMain {
                val console = descendants(root).filterIsInstance<MixerView>().first()
                console.stopFrames()
                console.showBrowser()
            }
            await("Production Browser pane did not attach") {
                var ready = false
                onMain { ready = descendants(root).any { it is BrowserPane } }
                ready
            }
            onMain { activity.openBrowserAudioCheck() }
            val ready = java.util.concurrent.atomic.AtomicBoolean()
            await("Offline check did not load") {
                onMain {
                    web = descendants(root).filterIsInstance<WebView>().firstOrNull()
                    web?.takeIf { it.url == BrowserAddress.checkUrl }?.evaluateJavascript(
                        "document.readyState === 'complete' && !!document.getElementById('test')"
                    ) { if (it == "true") ready.set(true) }
                }
                ready.get()
            }
            onMain {
                val player = requireNotNull(web)
                assertTrue(WebViewCompat.isAudioMuted(player))
                // Simulate pressing Play without relying on device-specific coordinates.
                player.settings.mediaPlaybackRequiresUserGesture = false
                player.evaluateJavascript("document.getElementById('test').click()", null)
            }
            val peaks = FloatArray(30)
            await("Offline test did not feed both Browser PCM and MAIN on the real production route") {
                NativeAudio.readPeaks(peaks, false)
                peaks[26] > .012f && peaks[27] > .012f && peaks[28] > .012f && peaks[29] > .012f
            }
            onMain {
                val player = requireNotNull(web)
                assertTrue("Diagnostic audio must never unmute the renderer", WebViewCompat.isAudioMuted(player))
                player.evaluateJavascript("document.getElementById('test').click()", null)
            }
            await("Stopping the test did not silence Browser and MAIN") {
                NativeAudio.readPeaks(peaks, false)
                var quiet = false
                onMain { quiet = activity.webStatus != "BROWSER PCM → MIXER" }
                quiet && (26..29).all { peaks[it] < .001f }
            }
        } finally {
            onMain { activity.finish() }
        }
    }

    @Test fun browserCaptureWithWorkletBlockedContinuesAfterWebViewMute() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val origin = "https://appassets.androidplatform.net"
        val admitted = AtomicInteger()
        val packets = AtomicInteger()
        val nonzero = AtomicInteger()
        val params = FloatArray(MixerControlDispatch.SIZE)
        val dispatch = MixerControlDispatch(params.size)
        val ruby = 13 * MixerControlDispatch.STRIDE
        val master = MixerControlDispatch.MAIN
        for (channel in 0 until MixerControlDispatch.CHANNELS) {
            params[channel * MixerControlDispatch.STRIDE + 26] = when (channel) {
                12 -> 100f
                13 -> 102f
                else -> (channel + 1).toFloat()
            }
        }
        params[12 * MixerControlDispatch.STRIDE] = 4f // required Local Media reserve
        params[ruby] = 6f
        params[master + 25] = 1f
        params.fill(-60f, MixerControlDispatch.SENDS, MixerControlDispatch.BUSES)
        val peaks = FloatArray(30)
        val player = LocalPcmPlayer(inst.targetContext, browser = true) {}
        val host = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        var view: WebView? = null
        var pcm: BrowserPcmBridge? = null

        fun waitFor(label: String, predicate: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 12000
            while (SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(80)
                NativeAudio.readPeaks(peaks, false)
                if (predicate()) return
            }
            fail("$label. WebView packets=${packets.get()}, with PCM=${nonzero.get()}, " +
                "admitted=${admitted.get()}, source=${peaks[26]}, MAIN=${peaks[28]}")
        }

        fun sourcePeak() = max(peaks[26], peaks[27])
        fun mainPeak() = max(peaks[28], peaks[29])
        try {
            NativeAudio.setMediaPlaying(false)
            NativeAudio.setSonKuEnabled(false)
            assertEquals("Output-only native route", 0, NativeAudio.open(-1, 0, false, false))
            assertTrue("Native session must accept both reserved source patches", dispatch.publish(params))
            inst.runOnMainSync {
                player.resetWebPlayback(true)
                val loader = WebViewAssetLoader.Builder().addPathHandler("/assets/",
                    WebViewAssetLoader.AssetsPathHandler(inst.context)).build()
                val bridge = BrowserPcmBridge(host, { bytes, ack ->
                    packets.incrementAndGet()
                    player.offerWebPacket(bytes, true) { peak, accepted ->
                        if (peak > .01f) {
                            nonzero.incrementAndGet()
                            if (accepted) admitted.incrementAndGet()
                        }
                        ack()
                    }
                }, {}, setOf(origin))
                pcm = bridge
                view = WebView(host).also { web ->
                    assertTrue("Production audio guard must seal the renderer before load",
                        BrowserPane.muteRendererOutput(web))
                    host.addContentView(web, ViewGroup.LayoutParams(-1, -1))
                    web.settings.javaScriptEnabled = true
                    web.settings.mediaPlaybackRequiresUserGesture = false
                    web.webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                            Log.i("ArSonPlayQualification", message.message())
                            return true
                        }
                    }
                    bridge.install(web)
                    bridge.enable(web, true)
                    web.webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            if (request.url.toString() == "$origin/qualification.html") {
                                val html = """<!doctype html><video playsinline></video>"""
                                return WebResourceResponse("text/html", "UTF-8", 200, "OK",
                                    mapOf("Content-Security-Policy" to "script-src 'none'; connect-src 'self'; media-src blob:"),
                                    html.byteInputStream())
                            }
                            return bridge.intercept(request.url) ?: loader.shouldInterceptRequest(request.url)
                        }

                        override fun onPageCommitVisible(view: WebView, url: String) {
                            view.evaluateJavascript("""
                                (async () => {
                                    const response = await fetch('/assets/owned-av.mp4');
                                    const video = document.querySelector('video');
                                    video.src = URL.createObjectURL(new Blob([await response.arrayBuffer()], {type: 'video/mp4'}));
                                    await video.play();
                                    console.debug("Fixture playback started. Current time=" + video.currentTime);
                                    setTimeout(() => console.debug("Fixture playback after one second: " +
                                        video.currentTime + " readyState=" + video.readyState), 1000);
                                })().catch(error => console.error(error.message))
                            """.trimIndent(), null)
                        }
                    }
                    web.loadUrl("$origin/qualification.html")
                }
            }
            waitFor("Mixer mode must receive PCM with WebView output muted from startup") {
                admitted.get() >= 5 && sourcePeak() > .02f && mainPeak() > .02f
            }

            val beforeMute = admitted.get()
            waitFor("Native PCM and both meters must continue while dry playback is muted") {
                admitted.get() > beforeMute + 12 && sourcePeak() > .02f && mainPeak() > .02f
            }
            params[master + 24] = 1f
            assertTrue(dispatch.publish(params))
            waitFor("MAIN mute must silence MAIN while browser channel remains live") {
                sourcePeak() > .02f && mainPeak() < .0001f
            }
            inst.runOnMainSync {
                assertTrue("MAIN mute must never unseal the renderer", WebViewCompat.isAudioMuted(requireNotNull(view)))
            }
            params[master + 24] = 0f
            assertTrue(dispatch.publish(params))
            waitFor("MAIN unmute must restore PCM") { mainPeak() > .02f }
            params[ruby + 2] = -60f
            assertTrue(dispatch.publish(params))
            waitFor("Browser fader must control both channel and MAIN") {
                sourcePeak() < .001f && mainPeak() < .001f && admitted.get() > beforeMute + 16
            }
            inst.runOnMainSync {
                assertTrue("Browser fader must never unseal the renderer", WebViewCompat.isAudioMuted(requireNotNull(view)))
            }
            Log.i("ArSonPlayQualification", "PASS WebView stereo PCM, both native meters, WebView output mute, MAIN mute and browser fader")
        } finally {
            inst.runOnMainSync {
                view?.let { web ->
                    pcm?.detach(web)
                    (web.parent as? ViewGroup)?.removeView(web)
                    web.destroy()
                }
                player.close()
                player.offerWebPacket(ByteArray(BrowserPcmBridge.packetBytes), true) { _, accepted ->
                    assertFalse("Late WebView packet must be rejected after shutdown", accepted)
                }
                host.finish()
            }
            NativeAudio.close()
        }
    }
}
