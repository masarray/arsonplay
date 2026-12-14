package com.arsonplay.mixer

import android.content.Intent
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewCompat
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrowserAudioCheckQualificationTest {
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
            lateinit var console: MixerView
            onMain {
                console = descendants(root).filterIsInstance<MixerView>().first()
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
            fun pressTestButton() {
                val coordinates = java.util.concurrent.ArrayBlockingQueue<String>(1)
                var w = 0
                var h = 0
                onMain {
                    val player = requireNotNull(web)
                    assertTrue(WebViewCompat.isAudioMuted(player))
                    w = player.width
                    h = player.height
                    player.evaluateJavascript("""
                        (() => {
                            const r = document.getElementById('test').getBoundingClientRect();
                            return [(r.x + r.width / 2) / innerWidth, (r.y + r.height / 2) / innerHeight];
                        })()
                    """.trimIndent()) { coordinates.offer(it) }
                }
                val raw = requireNotNull(coordinates.poll(3, java.util.concurrent.TimeUnit.SECONDS))
                val point = org.json.JSONArray(raw)
                val x = point.getDouble(0).toFloat() * w
                val y = point.getDouble(1).toFloat() * h
                onMain {
                    val player = requireNotNull(web)
                    val down = SystemClock.uptimeMillis()
                    // Deliver local touch coordinates to the actual WebView. The
                    // test process does not need system-wide event injection.
                    for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                        val event = android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                        event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                        player.dispatchTouchEvent(event)
                        event.recycle()
                    }
                }
            }
            pressTestButton()
            val peaks = FloatArray(30)
            try {
                await("Offline test did not feed both Browser PCM and MAIN on the real production route") {
                    NativeAudio.readPeaks(peaks, false)
                    peaks[26] > .012f && peaks[27] > .012f && peaks[28] > .012f && peaks[29] > .012f
                }
            } catch (failure: AssertionError) {
                val diagnostic = java.util.concurrent.ArrayBlockingQueue<String>(1)
                onMain {
                    val status = activity.webStatus
                    web?.evaluateJavascript("""
                        (() => {
                            const audio = document.getElementById('tone');
                            return [audio.paused, audio.currentTime, audio.readyState, document.getElementById('status').textContent];
                        })()
                    """.trimIndent()) { diagnostic.offer("$status · $it") }
                }
                throw AssertionError(diagnostic.poll(3, java.util.concurrent.TimeUnit.SECONDS), failure)
            }
            onMain {
                console.openBrowserSonKu(Page.PLAYER)
                NativeAudio.setBrowserSonKuEnabled(true)
            }
            var firstAngle = -1f
            await("Live WebView PCM did not publish SonKu orbit positions at the mixer") {
                val angle = NativeAudio.browserSonKuAzimuth()
                if (angle >= 0f && firstAngle < 0f) firstAngle = angle
                var editorVisible = false
                onMain { editorVisible = web?.isShown == false }
                editorVisible && angle >= 0f && kotlin.math.abs(angle - firstAngle) > 3f
            }
            onMain { console.back() }
            await("Browser did not return from the SonKu editor") {
                var shown = false
                onMain { shown = web?.isShown == true }
                shown
            }
            pressTestButton()
            await("Stopping the test did not silence Browser and MAIN") {
                NativeAudio.readPeaks(peaks, false)
                var quiet = false
                onMain { quiet = activity.webStatus != "BROWSER PCM → MIXER" }
                quiet && NativeAudio.browserSonKuAzimuth() < 0f && (26..29).all { peaks[it] < .001f }
            }
        } finally {
            onMain {
                NativeAudio.setBrowserSonKuEnabled(false)
                activity.finish()
            }
        }
    }

}
