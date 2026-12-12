package com.arsonplay.mixer

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlin.math.roundToInt

internal class BrowserPane(
    context: Context, private val root: FrameLayout, audible: Boolean,
    private val onMediaOpen: (String) -> Unit,
    private val onMediaLeave: () -> Unit,
    private val onMediaToggle: () -> Unit,
    onPcmPacket: (ByteArray, () -> Unit) -> Unit,
    private val onPcmIdle: () -> Unit,
    onPcmStatus: (String) -> Unit,
    private val onPlayerMenu: () -> Unit
) : LinearLayout(context) {
    private val history = context.getSharedPreferences("player-browser", Context.MODE_PRIVATE)
    private val recent = RecentYouTube(history.getString("recent-watch", null))
    private val frame = FrameLayout(context)
    private val address = EditText(context)
    private val loadingBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
    private val message = TextView(context)
    private lateinit var previous: TextView
    private lateinit var reload: TextView
    private var web: WebView? = null
    private var fullscreen: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var currentAddress = recent.lastAddress ?: BrowserAddress.home
    private var ownedAddress: String? = null
    private var failed = false
    private var audible = audible
    private var captureWanted = false
    private val pcmBridge = BrowserPcmBridge(context, onPcmPacket, onPcmIdle, status = onPcmStatus)
    private val canMute = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO) }
        .getOrDefault(false)

    init {
        history.getString("last-page", null)?.let { legacy ->
            if (recent.lastAddress == null) recent.visit(legacy)
            history.edit().remove("last-page").putString("recent-watch", recent.encode()).apply()
            currentAddress = recent.lastAddress ?: BrowserAddress.home
        }
        orientation = VERTICAL
        setBackgroundColor(0xff10181c.toInt())
        val toolbar = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xff1a2429.toInt())
        }
        previous = control("❮", "Back") { back() }
        reload = control("↻", "Reload") {
            ownedAddress?.let { onMediaOpen(it); return@control }
            if (failed || web == null) navigate(currentAddress) else web?.reload()
        }
        toolbar.addView(previous, LayoutParams(dp(39), -1))
        toolbar.addView(reload, LayoutParams(dp(39), -1))
        address.apply {
            setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setTextColor(Color.WHITE)
            setHintTextColor(0xffa0acb1.toInt())
            hint = "Address or search"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(7), 0, dp(3), 0)
            setBackgroundColor(0xff10181c.toInt())
            setText(currentAddress)
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_GO) { submit(); true } else false
            }
        }
        toolbar.addView(address, LayoutParams(0, dp(34), 1f))
        toolbar.addView(control("GO", "Open address or search") { submit() }, LayoutParams(dp(41), -1))
        val menu = control("⋮", "Player menu") { onPlayerMenu() }
        toolbar.addView(menu, LayoutParams(dp(36), -1))
        addView(toolbar, LayoutParams(-1, dp(36)))
        loadingBar.max = 100
        loadingBar.visibility = View.INVISIBLE
        addView(frame, LayoutParams(-1, 0, 1f))
        frame.addView(loadingBar, FrameLayout.LayoutParams(-1, dp(2), Gravity.TOP))
        message.apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setTextColor(Color.WHITE)
            setBackgroundColor(0xff10181c.toInt())
            visibility = View.GONE
            setOnClickListener { if (ownedAddress != null) onMediaToggle() else navigate(currentAddress) }
        }
        frame.addView(message, FrameLayout.LayoutParams(-1, -1))
        isFocusableInTouchMode = true
        navigate(currentAddress)
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()

    private fun control(text: String, name: String, action: () -> Unit) = TextView(context).apply {
        this.text = text
        contentDescription = name
        gravity = Gravity.CENTER
        setTextColor(0xffcde4e6.toInt())
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (text == "GO") 12f else 19f)
        isFocusable = true
        setOnClickListener { action() }
    }

    private fun submit() {
        val url = BrowserAddress.resolve(address.text.toString())
        if (url == null) {
            address.error = "Enter an HTTPS address or search terms"
            return
        }
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(address.windowToken, 0)
        address.clearFocus()
        navigate(url)
    }

    private fun navigate(url: String) {
        if (BrowserAddress.isDirectAudio(url)) {
            // Stop and destroy the old renderer BEFORE native playback is
            // requested. No simultaneous WebView AudioTrack is retained.
            release()
            ownedAddress = url
            failed = false
            address.setText(url)
            previous.isEnabled = true
            previous.alpha = 1f
            updateMediaStatus("Preparing mixer audio", false)
            onMediaOpen(url)
            return
        }
        if (ownedAddress != null) {
            // Keep ownership marked until the host updates the desired web mute.
            // This avoids recursively reopening a renderer from deviceAudio().
            onMediaLeave()
            ownedAddress = null
        }
        currentAddress = url
        address.setText(url)
        if (!canMute && !audible) {
            showError("Web playback is paused · choose Direct in the Player menu to resume")
            return
        }
        failed = false
        message.visibility = View.GONE
        val view = web ?: try {
            createWebView()
        } catch (_: RuntimeException) {
            showError("Android System WebView unavailable · tap to retry")
            return
        }
        if (canMute) WebViewCompat.setAudioMuted(view, !audible)
        pcmBridge.enable(view, captureWanted)
        view.loadUrl(url)
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    private fun createWebView(): WebView {
        val view = WebView(context)
        web = view
        frame.addView(view, 0, FrameLayout.LayoutParams(-1, -1))
        view.apply {
            setBackgroundColor(0xff10181c.toInt())
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.allowFileAccessFromFileURLs = false
            settings.allowUniversalAccessFromFileURLs = false
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.mediaPlaybackRequiresUserGesture = true
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webChromeClient = object : WebChromeClient() {
                override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                    if (fullscreen != null || view.parent != null) {
                        callback.onCustomViewHidden()
                        return
                    }
                    fullscreen = view
                    fullscreenCallback = callback
                    view.setBackgroundColor(Color.BLACK)
                    root.addView(view, FrameLayout.LayoutParams(-1, -1))
                }

                override fun onHideCustomView() { hideFullscreen() }


                override fun onReceivedTitle(view: WebView, title: String?) {
                    val url = view.url ?: return
                    if (web === view && !failed && title != null && recent.title(url, title)) saveRecent()
                }

                override fun onProgressChanged(view: WebView, percent: Int) {
                    loadingBar.progress = percent
                    loadingBar.visibility = if (percent < 100 && !failed) View.VISIBLE else View.INVISIBLE
                }
            }
            pcmBridge.install(this)
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    pcmBridge.intercept(request.url)

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame) return false
                    val url = request.url.toString()
                    if (!BrowserAddress.isPage(url)) return true
                    if (request.hasGesture() && request.method == "GET" && BrowserAddress.isDirectAudio(url)) {
                        // Defer destruction until the WebView navigation callback returns.
                        post { if (web === view) navigate(url) }
                        return true
                    }
                    return false
                }

                override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                    if (web !== view) return
                    pcmBridge.detachDocument()
                    onPcmIdle()
                    failed = false
                    message.visibility = View.GONE
                    if (url != null && BrowserAddress.isPage(url)) currentAddress = url
                    if (!address.hasFocus()) address.setText(currentAddress)
                    updateBack(view)
                }

                override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                    if (web !== view || failed || url == null || !BrowserAddress.isPage(url)) return
                    currentAddress = url
                    if (!address.hasFocus()) address.setText(url)
                    if (recent.visit(url)) saveRecent()
                    updateBack(view)
                }

                override fun onPageCommitVisible(view: WebView, url: String?) {
                    if (web === view && !failed) {
                        if (url != null && url == view.url && recent.visit(url)) saveRecent()
                        pcmBridge.enable(view, captureWanted)
                    }
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    if (web !== view) return
                    if (!failed && url != null && url == view.url && BrowserAddress.isPage(url)) {
                        currentAddress = url
                        if (!address.hasFocus()) address.setText(url)
                        val visited = recent.visit(url)
                        val titled = view.title?.let { recent.title(url, it) } == true
                        if (visited || titled) saveRecent()
                        pcmBridge.enable(view, captureWanted)
                    }
                    updateBack(view)
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (web === view && request.isForMainFrame) showError("Page unavailable · tap to retry")
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    if (web === view && request.isForMainFrame) showError("Page returned HTTP ${response.statusCode} · tap to retry")
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (web !== view) return true
                    hideFullscreen()
                    web = null
                    pcmBridge.detach(view)
                    onPcmIdle()
                    frame.removeView(view)
                    view.destroy()
                    previous.isEnabled = false
                    showError("Browser stopped · tap to reopen")
                    return true
                }
            }
        }
        updateBack(view)
        return view
    }

    fun showRecentYouTube() {
        val items = recent.newestFirst()
        val dialog = AlertDialog.Builder(context).setTitle("Recent YouTube videos")
        if (items.isEmpty()) {
            dialog.setMessage("Watched YouTube pages will appear here.").setPositiveButton("OK", null).show()
        } else {
            dialog.setItems(items.map(RecentYouTube.Video::label).toTypedArray()) { _, index ->
                navigate(items[index].address)
            }.setNegativeButton("Cancel", null).show()
        }
    }

    private fun saveRecent() {
        history.edit().putString("recent-watch", recent.encode()).apply()
    }

    private fun updateBack(view: WebView) {
        previous.isEnabled = view.canGoBack()
        previous.alpha = if (previous.isEnabled) 1f else .45f
    }

    private fun showError(text: String) {
        failed = true
        message.text = text
        message.visibility = View.VISIBLE
        loadingBar.visibility = View.INVISIBLE
    }

    fun back(): Boolean {
        if (hideFullscreen()) return true
        if (ownedAddress != null) { navigate(currentAddress); return true }
        val view = web ?: return false
        if (!view.canGoBack()) return false
        view.goBack()
        return true
    }

    fun hideFullscreen(): Boolean {
        val view = fullscreen ?: return false
        root.removeView(view)
        fullscreen = null
        val callback = fullscreenCallback
        fullscreenCallback = null
        callback?.onCustomViewHidden()
        return true
    }

    fun updateMediaStatus(status: String, playing: Boolean) {
        if (ownedAddress == null) return
        val caption = if (playing) "Tap to pause / cancel" else "Tap to play"
        message.text = "BROWSER AUDIO → MIXER\n\n$status\n\n$caption"
        message.visibility = View.VISIBLE
        loadingBar.visibility = View.INVISIBLE
    }

    fun leaveMedia() {
        if (ownedAddress != null) navigate(currentAddress)
    }

    fun captureAudio(enabled: Boolean) {
        if (captureWanted == enabled) return
        captureWanted = enabled
        web?.let { pcmBridge.enable(it, enabled) }
    }

    fun deviceAudio(enabled: Boolean) {
        if (audible == enabled) return
        audible = enabled
        if (ownedAddress != null) return
        val view = web
        if (canMute && view != null) {
            WebViewCompat.setAudioMuted(view, !enabled)
        } else if (enabled) {
            navigate(currentAddress)
        } else {
            release()
            showError("Web playback is paused · choose Direct in the Player menu to resume")
        }
    }

    fun pause() {
        deviceAudio(false)
        hideFullscreen()
        web?.onPause()
    }
    fun resume() { web?.onResume() }

    fun release() {
        hideFullscreen()
        val old = web
        web = null
        old?.let {
            pcmBridge.detach(it)
            onPcmIdle()
            if (canMute) runCatching { WebViewCompat.setAudioMuted(it, true) }
            frame.removeView(it)
            it.stopLoading()
            it.destroy()
        }
    }
}
