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
    private val origins: Set<String> = youtubeOrigins
) {
    companion object {
        const val frames = 1024
        const val headerBytes = 4
        const val packetBytes = headerBytes + frames * 8
        val youtubeOrigins = setOf("https://m.youtube.com", "https://www.youtube.com", "https://youtube.com")
    }

    private val assets = context.assets
    private var inFlight = 0
    @Volatile private var installed = false
    private var enabled = false

    fun install(web: WebView) {
        val features = listOf(WebViewFeature.DOCUMENT_START_SCRIPT, WebViewFeature.WEB_MESSAGE_LISTENER,
            WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER, WebViewFeature.MUTE_AUDIO)
        if (!features.all(WebViewFeature::isFeatureSupported)) return
        val script = assets.open("browser-pcm.js").bufferedReader().use { it.readText() }
        WebViewCompat.addWebMessageListener(web, "ArSonPlayPcm", origins) { view, message, origin, top, reply ->
            if (view !== web || !top || origin.toString() !in origins) return@addWebMessageListener
            if (message.type == WebMessageCompat.TYPE_STRING) {
                if (enabled && message.data == "idle") idle()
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
        installed = true
    }

    fun detachDocument() { enabled = false }

    fun enable(web: WebView, value: Boolean) {
        enabled = installed && value && web.url?.let { address ->
            val uri = Uri.parse(address)
            "${uri.scheme}://${uri.authority}" in origins
        } == true
        if (installed) web.evaluateJavascript("window.ArSonPlaySetPcmEnabled?.($enabled)", null)
    }

    fun intercept(url: Uri): WebResourceResponse? {
        if (!installed || url.encodedPath != "/.arsonplay/browser-pcm-worklet.js" ||
            "${url.scheme}://${url.authority}" !in origins) return null
        return WebResourceResponse("application/javascript", "UTF-8", assets.open("browser-pcm-worklet.js"))
    }
}
