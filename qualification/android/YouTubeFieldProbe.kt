package com.arsonplay.mixer

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** External network probe. The logged outcome is separate from owned-media regression results. */
@RunWith(AndroidJUnit4::class)
class YouTubeFieldProbe {
    @Test fun measurePublicYouTubePcmWithDryOutputMuted() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val host = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val player = LocalPcmPlayer(host, browser = true) {}
        val packets = AtomicInteger()
        val signal = AtomicInteger()
        val status = AtomicReference("PAGE OPENING")
        val progress = AtomicReference(0.0)
        val bridge = BrowserPcmBridge(host, { bytes, ack ->
            packets.incrementAndGet()
            player.offerWebPacket(bytes, false) { peak, valid ->
                if (valid && peak > .001f) signal.incrementAndGet()
                ack()
            }
        }, {}, status = status::set)
        var web: WebView? = null
        try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
                Log.i("ArSonPlayQualification", "YOUTUBE PUBLIC PROBE: WEBVIEW MUTE UNSUPPORTED")
                return
            }
            inst.runOnMainSync {
                val view = WebView(host)
                web = view
                host.addContentView(view, ViewGroup.LayoutParams(-1, -1))
                view.settings.javaScriptEnabled = true
                view.settings.domStorageEnabled = true
                view.settings.mediaPlaybackRequiresUserGesture = false
                bridge.install(view)
                bridge.enable(view, true)
                WebViewCompat.setAudioMuted(view, true)
                view.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                        bridge.intercept(request.url)

                    override fun onPageStarted(view: WebView, url: String?, icon: android.graphics.Bitmap?) {
                        status.set("NAVIGATION STARTED")
                    }

                    override fun onPageCommitVisible(view: WebView, url: String) {
                        status.set("PAGE COMMITTED")
                        bridge.enable(view, true)
                    }

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) status.set("NETWORK ERROR ${error.errorCode}")
                    }

                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                        if (request.isForMainFrame) status.set("HTTP ${error.statusCode}")
                    }
                }
                view.loadUrl("https://m.youtube.com/watch?v=NWzesjl3NUg")
            }
            val deadline = SystemClock.elapsedRealtime() + 45000
            while (SystemClock.elapsedRealtime() < deadline && signal.get() < 8) {
                inst.runOnMainSync {
                    web?.evaluateJavascript("""
                        (() => {
                            const video = document.querySelector('video');
                            if (!video) return 0;
                            if (video.paused) video.play().catch(() => {});
                            return video.currentTime;
                        })()
                    """.trimIndent()) { time ->
                        time.toDoubleOrNull()?.let { progress.set(maxOf(progress.get(), it)) }
                    }
                }
                SystemClock.sleep(650)
            }
            val outcome = when {
                signal.get() >= 8 -> "PCM FOUND"
                progress.get() > 1.0 -> "PLAYBACK WITHOUT NONZERO PCM"
                else -> "PLAYBACK NOT ESTABLISHED"
            }
            Log.i("ArSonPlayQualification", "YOUTUBE PUBLIC PROBE: $outcome; ${status.get()}; " +
                "videoSeconds=${progress.get()}; packets=${packets.get()}; nonzero=${signal.get()}")
        } finally {
            inst.runOnMainSync {
                web?.let { view ->
                    bridge.detach(view)
                    (view.parent as? ViewGroup)?.removeView(view)
                    view.destroy()
                }
                player.close()
                host.finish()
            }
        }
    }
}
