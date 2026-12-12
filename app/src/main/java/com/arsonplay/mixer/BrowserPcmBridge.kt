package com.arsonplay.mixer

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

internal class BrowserPcmBridge(
    context: Context,
    private val packet: (ByteArray, () -> Unit) -> Unit,
    private val idle: () -> Unit,
    private val origins: Set<String> = BrowserAddress.mixerOrigins,
    private val status: (String) -> Unit = {}
) {
    companion object {
        const val frames = 1024
        const val headerBytes = 4
        const val packetBytes = headerBytes + frames * 8
        fun isSupported(): Boolean = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)
        }.getOrDefault(false)

    }

    private val assets = context.assets
    private var inFlight = 0
    @Volatile private var installed = false
    private var installedView: WebView? = null
    private var enabled = false
    private var requested = false

    fun install(web: WebView) {
        if (!isSupported()) {
            status("WEBVIEW PCM UNSUPPORTED")
            return
        }
        val script = assets.open("browser-pcm.js").bufferedReader().use { it.readText() }
        WebViewCompat.addWebMessageListener(web, "ArSonPlayPcm", origins) { view, message, origin, top, reply ->
            if (view !== installedView || !top || origin.toString() !in origins) return@addWebMessageListener
            if (message.type == WebMessageCompat.TYPE_STRING) {
                if (message.data == "ready") {
                    enabled = requested
                    runCatching { reply.postMessage(if (enabled) "enable" else "disable") }
                    return@addWebMessageListener
                }
                if (enabled) when (message.data) {
                    "idle" -> idle()
                    "probing" -> status("MIXER · CHECKING AUDIO")
                    "no-track" -> status("WEBVIEW · NO AUDIO TRACK")
                    "restricted" -> status("WEBVIEW · PCM RESTRICTED")
                    "no-signal" -> status("WEBVIEW · NO PCM SIGNAL")
                    "unsupported" -> status("WEBVIEW PCM UNSUPPORTED")
                    "awaiting-play" -> status("MIXER · WAITING FOR VIDEO")
                    "resume" -> status("MIXER · TAP VIDEO TO PLAY")
                }
                return@addWebMessageListener
            }
            if (message.type != WebMessageCompat.TYPE_ARRAY_BUFFER) return@addWebMessageListener
            val bytes = message.arrayBuffer
            val acknowledge = { runCatching { reply.postMessage("ack") }; Unit }
            if (!enabled || inFlight >= 4 || bytes.size != packetBytes) {
                acknowledge()
                return@addWebMessageListener
            }
            inFlight++
            packet(bytes) { inFlight--; acknowledge() }
        }
        WebViewCompat.addDocumentStartJavaScript(web, script, origins)
        installedView = web
        installed = true
    }

    fun detach(web: WebView) {
        if (installedView !== web) return
        installedView = null
        installed = false
        requested = false
        enabled = false
    }

    fun detachDocument() { enabled = false }

    fun enable(web: WebView, value: Boolean) {
        requested = value
        enabled = installedView === web && value && web.url?.let { address ->
            val uri = Uri.parse(address)
            val origin = if (uri.port == 443 && uri.scheme == "https") "https://${uri.host}" else "${uri.scheme}://${uri.authority}"
            origin in origins
        } == true
        if (value && !enabled) {
            status(if (installedView !== web) "WEBVIEW PCM UNSUPPORTED" else "MIXER PCM · UNSUPPORTED PAGE")
        }
        if (installedView === web) web.evaluateJavascript("window.ArSonPlaySetPcmEnabled?.($enabled)", null)
    }

    fun intercept(url: Uri): WebResourceResponse? {
        if (!installed || url.encodedPath != "/.arsonplay/browser-pcm-worklet.js" ||
            "${url.scheme}://${url.authority}" !in origins) return null
        return WebResourceResponse("application/javascript", "UTF-8", assets.open("browser-pcm-worklet.js"))
    }
}
