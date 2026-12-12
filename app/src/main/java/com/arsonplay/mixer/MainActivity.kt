package com.arsonplay.mixer

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRouter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.MessageQueue
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import java.util.concurrent.Executors

internal object NativeAudio {
    init { System.loadLibrary("arsonplay") }
    external fun open(input: Int, output: Int, listenMic: Boolean, returnInput: Boolean, splitOutput: Boolean = false): Int
    external fun setMediaPlaying(enabled: Boolean)
    external fun resetMedia()
    external fun pendingMedia(): Int
    external fun setBrowserPlaying(enabled:Boolean)
    external fun resetBrowser()
    external fun pendingBrowser():Int
    external fun pushBrowser(buffer:java.nio.ByteBuffer,offset:Int,frames:Int,rate:Int):Int
    external fun pushBrowserLive(buffer: java.nio.ByteBuffer, frames: Int, rate: Int): Boolean
    external fun readSendPeaks(values:FloatArray)
    external fun consumedMediaFrames(): Long
    external fun pushMedia(buffer: java.nio.ByteBuffer, offset: Int, frames: Int, rate: Int): Int
    external fun close()
    external fun tuneOutputBuffer()
    external fun disarmMicMonitor()
    external fun monitorActive(): Boolean
    external fun readAudioHealth(): LongArray
    external fun profileAudio(enabled: Boolean)
    external fun apply(parameters: FloatArray): Boolean
    external fun applyChanges(changes: FloatArray, count: Int): Boolean
    external fun readAcceptedControls(parameters: FloatArray)
    external fun submitSession(values: FloatArray): Boolean
    external fun submitSessionChanges(changes: FloatArray, count: Int): Boolean
    external fun readSession(values: FloatArray): Boolean
    external fun readSessionOwners(ids: IntArray)
    external fun readPeaks(peaks: FloatArray, preFader: Boolean)
    external fun readMainDynamics(values: FloatArray)
    external fun readGateActivity(channel: Int, peaks: FloatArray)
    external fun setRtaTarget(token: Int)
    external fun readRta(token: Int, values: FloatArray): Boolean
    external fun renderRate(): Int
    external fun channelReduction(channel: Int): Float
    external fun fault(): Int
    external fun openFaultEvents(): Int
    external fun drainFaultEvents()
    external fun outputDeviceId(): Int
    external fun outputChannelCount(): Int
    external fun inputDeviceId(): Int
    external fun returnActive(): Boolean
    external fun setSonKuEnabled(enabled: Boolean)
    external fun sonKuStatus(): Int
}

class MainActivity : Activity() {
    private lateinit var state: MixerState
    private lateinit var console: MixerView
    private lateinit var devices: AudioManager
    private lateinit var mediaRouter: MediaRouter
    private var faultEvents: ParcelFileDescriptor? = null
    internal val needsFaultPolling get() = faultEvents == null
    private val mediaAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private lateinit var content: FrameLayout
    private var browser: BrowserPane? = null
    private var webPlaybackSelected = true
    internal var deviceVolume = DeviceVolume(0, 0, 0, false)
        private set
    private val worker = Executors.newSingleThreadExecutor()
    private val routes = LatestRouteWork(worker)
    private val fileWorker = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val controlDispatch = MixerControlDispatch(MixerControlDispatch.SIZE)
    private val sourceOwners get() = controlDispatch.owners
    private var foreground = false
    private var wantMonitor = false
    private var inputEnabled = true
    private var requestedRoute: AudioRoute? = null
    private var pendingNativeTuning = false
    private var appliedRoute: AudioRoute? = null
    private var actualOutputId = -1
    internal var outputChannels = 0
        private set
    private var actualInputId = -1
    private var routeOpening = false
    private var routeFailures = 0
    private var pendingOutputChange = false
    private var lastRouteApplyMs = -1L
    private var profileAudio = false
    internal val audioProfileEnabled get() = profileAudio
    private val deviceRefresh = Runnable {
        val reconsiderOutput = pendingOutputChange
        pendingOutputChange = false
        if (foreground) {
            routeFailures = 0
            reconcile(reconsiderOutput = reconsiderOutput)
        }
    }
    private val outputHealth = object : Runnable {
        override fun run() {
            if (!foreground) return
            if (!routeOpening && !pendingNativeTuning && actualOutputId >= 0) {
                val ticket = revision
                pendingNativeTuning = true
                worker.execute {
                    try { if (ticket == revision) NativeAudio.tuneOutputBuffer() }
                    finally { handler.post { pendingNativeTuning = false } }
                }
            }
            handler.postDelayed(this, 2000L)
        }
    }
    private val recovery = Runnable { if (foreground && !routeOpening) reconcile(retry = true) }
    internal val monitorArmed get() = wantMonitor
    internal val inputArmed get() = inputEnabled && hasMicrophone()
    internal var capturing = false
        private set
    internal var monitoring = false
        private set
    internal var audioStatus = "INPUT OFF"
        private set
    @Volatile private var revision = 0
    private lateinit var player: LocalPcmPlayer
    private lateinit var browserPlayer: LocalPcmPlayer
    internal val browserChannel get() = state.channels.firstOrNull { it.nativeId == sourceOwners[3] } ?: state.browserReserve
    private val browserPlaying get() = browserPlayer.playing || webPcmActive
    private var webPcmRequested = false
    internal var webPcmActive = false
        private set
    private var webPcmEpoch = 0
    private var webPcmConfirming = false
    private var webPcmStatus = ""
    private var webPcmRetryAfter = 0L
    private val webPcmTimeout = Runnable {
        webPcmRetryAfter = SystemClock.elapsedRealtime() + 1500
        webPcmStatus = if (webPcmActive) "PCM INTERRUPTED · DIRECT" else "MIXER OUTPUT WAIT · DIRECT"
        resetWebPcm()
        console.refresh()
    }
    private val webPcmEligible get() = foreground && webPlaybackSelected && !browserOwnsMedia &&
        webAudio == WebAudio.Mixer

    private val webMixerAvailable by lazy { BrowserPcmBridge.isSupported() }
    private var requestedWebAudio = WebAudio.Mixer
    private var webAudioBeforeMute = WebAudio.Mixer
    private var mixerPage = true
    private val webAudio get() = WebPlaybackPolicy.effectiveSource(requestedWebAudio, webMixerAvailable && mixerPage)
    internal val mixerWebSelected get() = webAudio == WebAudio.Mixer
    private val nativeWebAudible get() = WebPlaybackPolicy.nativeBrowserActive(webPcmActive, mediaOutput)
    internal val browserAudio get() = WebPlaybackPolicy.directAudible(
        webAudio == WebAudio.Silent, returnReady || nativeWebAudible)
    internal val directWebControls get() = WebPlaybackPolicy.directControls(
        browserOwnsMedia || nativeWebAudible, returnReady)
    internal val webMuteAvailable by lazy {
        runCatching { androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.MUTE_AUDIO) }
            .getOrDefault(false)
    }
    internal fun toggleWebMute() {
        if (!webMuteAvailable || returnReady || nativeWebAudible) return
        if (webAudio == WebAudio.Silent) selectWebAudio(webAudioBeforeMute)
        else selectWebAudio(WebAudio.Silent)
    }
    internal val mediaChannel get() = state.channels.firstOrNull { it.nativeId == sourceOwners[0] } ?: state.mediaReserve
    internal val returnSelected get() = webAudio == WebAudio.UsbReturn
    internal val returnChannel get() = state.channels.firstOrNull { it.nativeId == sourceOwners[1] }
    private var returnSignal = false
    private var returnAssigned = false
    internal val returnReady get() = returnChannel != null && WebPlaybackPolicy.returnReady(returnSignal, capturing, actualOutputId)
    internal val webStatus get() = if (browserOwnsMedia) {
        if (browserPlayer.error != null) "BROWSER AUDIO · ERROR" else if (browserPlayer.loading) "BROWSER AUDIO · LOADING"
        else if (browserPlaying && !mediaOutput) "BROWSER AUDIO · WAITING OUTPUT"
        else "BROWSER PCM → MAIN"
    } else if (nativeWebAudible) {
        if (webPcmConfirming) "VERIFYING BROWSER PCM" else "BROWSER PCM → MIXER"
    } else when (webAudio) {
        WebAudio.Silent -> "WEB MUTED"
        WebAudio.Mixer -> webPcmStatus.ifBlank { "CHECKING PCM · DIRECT" }
        WebAudio.Direct -> when {
            returnReady -> "SWITCHING AUDIO SOURCE"
            deviceVolume.adjustable && deviceVolume.index == 0 -> "RAISE BROWSER FADER"
            else -> "DIRECT · NO MIXER PCM"
        }
        WebAudio.UsbReturn -> when {
            !hasMicrophone() -> "USB INPUT DENIED · DIRECT"
            returnChannel == null -> "USB UNPATCHED · DIRECT"
            !returnReady -> "USB UNAVAILABLE · DIRECT"
            else -> "USB RETURN → MAIN"
        }
    }
    internal val sonKuStatus get() = when {
        !state.sonKuOn -> "BYPASS"
        !mediaPlaying -> "READY · PLAYER ONLY"
        NativeAudio.sonKuStatus() == 2 -> "BYPASS · SOURCE RATE"
        NativeAudio.sonKuStatus() == 1 -> "P9.9 · MEDIA PCM"
        else -> "PREPARING MEDIA"
    }
    internal var mediaOutput = false
        private set
    internal val metersLive get() = capturing || mediaOutput
    internal val mediaStatus get() = when {
        player.error != null -> player.error.orEmpty()
        player.loading -> "Downloading audio"
        mediaPlaying && !mediaOutput -> "Waiting for mixer output"
        else -> ""
    }
    internal val mediaLoading get() = player.loading
    internal var mediaName: String = ""
        private set
    internal val mediaPlaying: Boolean get() = player.playing
    // Keep a render consumer available during source replacement/download so
    // a previously full playback queue can acknowledge its decoder-side reset.
    private val wantsMediaOutput get() = mediaPlaying || browserPlaying || webPcmRequested
    private var mediaUri: Uri? = null
    private var browserMediaUri: Uri? = null
    private var browserMediaName = ""
    internal val browserOwnsMedia get() = browserMediaUri != null

    private val routeChanges = object : MediaRouter.SimpleCallback() {
        override fun onRouteSelected(router: MediaRouter, type: Int, info: MediaRouter.RouteInfo) = devicesChanged(outputChanged = true)
        override fun onRouteUnselected(router: MediaRouter, type: Int, info: MediaRouter.RouteInfo) = devicesChanged(outputChanged = true)
        override fun onRouteChanged(router: MediaRouter, info: MediaRouter.RouteInfo) = devicesChanged(outputChanged = true)
    }

    private val deviceChanges = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) =
            devicesChanged(addedDevices.any { it.isSink })
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (foreground && removedDevices.any { it.isSink && it.id == actualOutputId }) {
                NativeAudio.disarmMicMonitor()
                monitoring = false
                reconcile(reconsiderOutput = true, retry = true)
            } else if (foreground && returnSignal && removedDevices.any { it.isSource && it.id == actualInputId }) {
                returnSignal = false
                reconcile(retry = true)
            } else devicesChanged(removedDevices.any { it.isSink })
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 28) {
            val params = window.attributes
            params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = params
        }
        state = MixerState(this)
        devices = getSystemService(AudioManager::class.java)
        mediaRouter = getSystemService(MediaRouter::class.java)
        volumeControlStream = AudioManager.STREAM_MUSIC
        readDeviceVolume()
        console = MixerView(this, state)
        player = LocalPcmPlayer(this) { reconcile(); console.refresh() }
        browserPlayer = LocalPcmPlayer(this, browser = true) { updateBrowserMediaStatus(); reconcile(); console.refresh() }
        inputEnabled = getPreferences(MODE_PRIVATE).getBoolean("input-enabled", true)
        content = FrameLayout(this)
        content.addView(console)
        setContentView(content)
        content.setOnApplyWindowInsetsListener { _, insets ->
            val cutout = insets.displayCutout
            console.setSafeArea(cutout?.safeInsetLeft ?: 0, cutout?.safeInsetTop ?: 0,
                cutout?.safeInsetRight ?: 0, cutout?.safeInsetBottom ?: 0)
            insets
        }
        state.onChange = {
            applyState()
            val splitChanged = requestedRoute?.let { it.splitOutput != (state.outputPatch >= firstSplitAux) } ?: false
            if (foreground && (splitChanged || returnSelected && (returnChannel != null) != returnAssigned)) reconcile()
        }
        applyState()
        getPreferences(MODE_PRIVATE).getString("media-uri", null)?.let {
            mediaUri = Uri.parse(it)
            mediaName = getPreferences(MODE_PRIVATE).getString("media-name", "") ?: ""
        }
        immerse()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            immerse()
            if (::console.isInitialized && readDeviceVolume()) console.invalidate()
        }
    }

    @Suppress("DEPRECATION")
    private fun immerse() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.apply {
                systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsets.Type.systemBars())
            }
        } else {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }

    override fun onStart() {
        super.onStart()
        foreground = true
        devices.registerAudioDeviceCallback(deviceChanges, handler)
        mediaRouter.addCallback(MediaRouter.ROUTE_TYPE_LIVE_AUDIO, routeChanges)
        observeFaults()
        reconcile()
        browser?.resume()
        syncBrowserAudio()
        readDeviceVolume()
        console.startFrames()
        handler.postDelayed(outputHealth, 2000L)
    }

    override fun onStop() {
        foreground = false
        handler.removeCallbacks(outputHealth)
        profileAudio = false
        NativeAudio.profileAudio(false)
        handler.removeCallbacks(recovery)
        handler.removeCallbacks(deviceRefresh)
        pendingOutputChange = false
        devices.unregisterAudioDeviceCallback(deviceChanges)
        mediaRouter.removeCallback(routeChanges)
        stopObservingFaults()
        console.stopFrames()
        resetWebPcm()
        browser?.captureAudio(false)
        browser?.pause()
        player.pause()
        browserPlayer.pause()
        reconcile()
        state.flush()
        super.onStop()
    }

    override fun onDestroy() {
        console.dispose()
        player.close()
        browser?.release()
        browserPlayer.close()
        browser = null
        fileWorker.shutdown()
        worker.shutdown()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    internal fun sessionFiles(export: Boolean) {
        val intent = Intent(if (export) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
        if (export) intent.putExtra(Intent.EXTRA_TITLE, "ArSonPlay-session.json")
        startActivityForResult(intent, if (export) 5 else 6)
    }

    internal fun toggleAudioProfile() {
        profileAudio = !profileAudio
        NativeAudio.profileAudio(profileAudio)
        console.refresh()
    }

    internal fun copyDiagnostics() {
        val provider = androidx.webkit.WebViewCompat.getCurrentWebViewPackage(this)
        val ticket = revision
        val lines = listOf(
            "ArSonPlay ${packageManager.getPackageInfo(packageName, 0).versionName}",
            "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}",
            "WebView ${provider?.packageName.orEmpty()} ${provider?.versionName.orEmpty()} · mixer capability $webMixerAvailable",
            "Input: ${activeDeviceName(true)} · Output: ${activeDeviceName(false)} · $outputChannels ch · ${NativeAudio.renderRate()} Hz",
            "Player: $webStatus · Output patch: ${state.outputPatch}",
            "Last successful route apply: ${lastRouteApplyMs.takeIf { it >= 0 }?.let { "$it ms" } ?: "n/a"}"
        )
        worker.execute {
            val health = NativeAudio.readAudioHealth()
            handler.post {
                if (!foreground) return@post
                val extra = if (revision != ticket) listOf("Route changed during diagnostics; copy again for matching counters.")
                else {
                    fun show(value: Long) = if (value < 0L) "n/a" else value.toString()
                    val p99 = when (health[8]) { -1L -> "n/a"; 105L -> "≥100%"; else -> "≤${health[8]}%" }
                    listOf(
                        "Output burst: ${show(health[0])} frames · buffer: ${show(health[1])} frames",
                        "Output XRuns: ${show(health[2])} · observed increase on current stream: ${health[3]}",
                        "Capture frames since engine start · ring overflow: ${health[4]} · stale skipped: ${health[5]} · missing in render: ${health[6]}",
                        "Callback profile · ${health[7]} samples · p99 of buffer period: $p99 · over budget: ${health[9]}"
                    )
                }
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("ArSonPlay diagnostics", (lines + extra).joinToString("\n")))
                android.widget.Toast.makeText(this, "Diagnostics copied", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    @Deprecated("Activity callback")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (state.page == Page.PLAYER && browser?.takeIf { it.visibility == View.VISIBLE }?.back() == true) return
        if (state.page == Page.MIX) super.onBackPressed() else console.back()
    }

    private fun requestMicAccess(request: Int) {
        val prefs = getPreferences(MODE_PRIVATE)
        if (prefs.getBoolean("mic-requested", false) &&
            !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)))
        } else {
            prefs.edit().putBoolean("mic-requested", true).apply()
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), request)
        }
    }

    internal fun toggleInput() {
        if (!hasMicrophone()) {
            requestMicAccess(1)
            return
        }
        setInputEnabled(!inputArmed)
        if (!inputEnabled) {
            wantMonitor = false
            NativeAudio.disarmMicMonitor()
            monitoring = false
        }
        reconcile(retry = true)
    }

    internal fun toggleMonitor() {
        if (wantMonitor) {
            wantMonitor = false
            NativeAudio.disarmMicMonitor()
            monitoring = false
            reconcile()
            return
        }
        if (!hasMicrophone()) {
            requestMicAccess(3)
            return
        }
        wantMonitor = true
        setInputEnabled(true)
        reconcile()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode !in 1..4 || requestCode == 2) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            getPreferences(MODE_PRIVATE).edit().remove("mic-requested").apply()
            setInputEnabled(true)
            if (requestCode == 3) wantMonitor = true
        }
        reconcile()
    }

    private fun hasMicrophone() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun setInputEnabled(enabled: Boolean) {
        inputEnabled = enabled
        getPreferences(MODE_PRIVATE).edit().putBoolean("input-enabled", enabled).apply()
    }

    private fun devicesChanged(outputChanged: Boolean) {
        if (!foreground) return
        pendingOutputChange = pendingOutputChange || outputChanged
        handler.removeCallbacks(deviceRefresh)
        handler.postDelayed(deviceRefresh, 180L)
    }

    private fun observeFaults() {
        val fd = NativeAudio.openFaultEvents()
        if (fd < 0) return
        val handle = ParcelFileDescriptor.adoptFd(fd)
        faultEvents = handle
        val input = MessageQueue.OnFileDescriptorEventListener.EVENT_INPUT
        val error = MessageQueue.OnFileDescriptorEventListener.EVENT_ERROR
        Looper.myQueue().addOnFileDescriptorEventListener(handle.fileDescriptor, input) { _, events ->
            if (events and error != 0) {
                faultEvents = null
                handle.close()
                checkFault()
                0
            } else {
                NativeAudio.drainFaultEvents()
                checkFault()
                input
            }
        }
    }

    private fun stopObservingFaults() {
        faultEvents?.let {
            Looper.myQueue().removeOnFileDescriptorEventListener(it.fileDescriptor)
            it.close()
        }
        faultEvents = null
    }

    internal fun checkFault() {
        if (foreground && !routeOpening && appliedRoute != null && NativeAudio.fault() != 0)
            reconcile(retry = true)
    }

    private fun reconcile(retry: Boolean = false, reconsiderOutput: Boolean = false) {
        val allowed = foreground && inputEnabled && hasMicrophone()
        val candidates = if (allowed) audioDevices(true) else emptyList()
        returnAssigned = returnChannel != null
        val usb = if (returnSelected && returnAssigned) {
            val inputs = candidates.filter { isUsb(it) && (it.channelCounts.isEmpty() || it.channelCounts.any { n -> n >= 2 }) }
            inputs.firstOrNull { deviceKey(it) == state.inputDevice } ?: inputs.firstOrNull()
        } else null
        val useReturn = usb != null
        val wantsOutput = foreground && wantsNativeOutput(wantsMediaOutput || useReturn, actualOutputId >= 0)
        val outputInventory = audioDevices(false)
        val systemRoute = androidMediaRoute()
        val outputs = monitoringOutputs(
            rankedOutputs(outputInventory.map { endpoint(it) }, state.outputDevice, systemRoute),
            state.outputDevice, allowed && wantMonitor && candidates.isNotEmpty())
        val preferredSink = outputInventory.firstOrNull { it.id == outputs.firstOrNull()?.id }
        val input = usb ?: resolveInput(candidates, state.inputDevice, preferredSink)
        val fallbackInput = resolveInput(candidates.filter { it.id != input?.id && (usb == null || !isUsb(it)) }, "", preferredSink)
        val canMonitor = input != null && wantMonitor && outputs.firstOrNull()?.kind?.monitorSafe == true
        val output = outputs.firstOrNull().takeIf { wantsOutput || canMonitor }
        val useAndroidDefault = wantsOutput && state.outputDevice.isEmpty() && systemRoute.isEmpty() && !canMonitor
        val outputId = if (useAndroidDefault) 0 else output?.id ?: if (wantsOutput) 0 else -1
        val listenMic = canMonitor && outputId > 0
        val next = if (input != null || outputId >= 0) AudioRoute(input?.id ?: -1, outputId, listenMic, useReturn, state.outputPatch >= firstSplitAux) else null
        if (next == null) {
            audioStatus = when {
                foreground -> "READY · ANDROID MEDIA"
                else -> "INPUT OFF"
            }
        }
        val faultMask = NativeAudio.fault()
        if (!useReturn || faultMask and 1 != 0) returnSignal = false
        if (!allowed || faultMask and 1 != 0) {
            if (monitoring) NativeAudio.disarmMicMonitor()
            monitoring = false
            capturing = false
        }
        val availableOutputIds = outputs.map { it.id }.toSet()
        val verifiedOutput = outputStillUsable(actualOutputId, appliedRoute?.output, availableOutputIds, faultMask)
        val verifyOutput = reconsiderOutput && !routeOpening && outputId >= 0 && (outputId == 0 || outputId != actualOutputId)
        if (!retry && !verifyOutput && requestedRoute == next && (next == null || routeOpening || appliedRoute != null)) {
            mediaOutput = wantsMediaOutput && verifiedOutput
            applyState()
            console.refresh()
            return
        }
        handler.removeCallbacks(recovery)
        val oldDesired = requestedRoute
        if (oldDesired != next) routeFailures = 0
        requestedRoute = next
        routeOpening = next != null
        // Keep last verified stream state until the worker reports the new state.
        val previousRequest = appliedRoute
        val retained = next?.takeUnless { verifyOutput && it.output > 0 }?.let {
            retainedOutput(previousRequest?.output, oldDesired?.output, it.output,
                availableOutputIds, faultMask) }
        val preserveOutput = next != null && verifiedOutput
        mediaOutput = preserveOutput && wantsMediaOutput
        if (!preserveOutput) {
            returnSignal = false
            if (monitoring) { NativeAudio.disarmMicMonitor(); monitoring = false }
        }
        if (next == null) { appliedRoute = null; actualInputId = -1; actualOutputId = -1; outputChannels = 0; capturing = false; monitoring = false; returnSignal = false }
        applyState()
        val ticket = ++revision
        val routeStarted = SystemClock.elapsedRealtime()
        if (next != null && !preserveOutput) audioStatus = "RECOVERING AUDIO"
        console.refresh()
        val effective = next?.let { if (retained != null) it.copy(output = retained, listenMic = it.listenMic && outputs.any { ep -> ep.id == retained && ep.kind.monitorSafe }) else it }
        val healthyFallback = if (NativeAudio.fault() and 2 == 0) {
            outputs.firstOrNull { it.id == previousRequest?.output }
                ?: previousRequest?.output?.takeIf { it == 0 }?.let { Endpoint(0, "", EndpointKind.OTHER) }
        } else null
        val attempts = effective?.let { routeAttempts(it, outputs, fallbackInput?.id,
            preferAndroidFallback = state.outputDevice.isEmpty(), previousOutput = healthyFallback) }.orEmpty()
        routes.submit(onFailure = { failure ->
            android.util.Log.w("ArSonPlay", "Audio route could not be applied", failure)
            handler.post {
                if (foreground && ticket == revision) {
                    routeOpening = false
                    audioStatus = "RECOVERING AUDIO"
                    handler.postDelayed(recovery, recoveryDelay(routeFailures))
                    routeFailures = (routeFailures + 1).coerceAtMost(4)
                    console.refresh()
                }
            }
        }) {
            if (ticket != revision) return@submit
            if (next == null) {
                NativeAudio.close()
                return@submit
            }
            var applied = next
            var result = -1
            for (attempt in attempts) {
                if (ticket != revision) return@submit
                applied = attempt
                val split = attempt.splitOutput && outputInventory.any { device ->
                    device.id == attempt.output && isUsb(device) &&
                        device.channelCounts.any { it >= 4 }
                }
                result = NativeAudio.open(attempt.input, attempt.output, attempt.listenMic, attempt.returnInput, split)
                if (result == 0) {
                    // Native open can succeed with output alone. Try alternate
                    // input on the SAME healthy output, never another output.
                    if (attempt.input >= 0 && NativeAudio.inputDeviceId() < 0 && fallbackInput != null) {
                        val alternate = attempt.copy(input = fallbackInput.id, returnInput = false)
                        if (NativeAudio.open(alternate.input, alternate.output, alternate.listenMic, false, split) == 0)
                            applied = alternate
                    }
                    break
                }
            }
            // Candidate failures do not invalidate a still-admitted native stream.
            val nativeFault = NativeAudio.fault()
            val activeOutput = NativeAudio.outputDeviceId()
            val keptPrevious = result != 0 && previousRequest != null &&
                outputStillUsable(activeOutput, previousRequest.output, availableOutputIds, nativeFault)
            if (keptPrevious) applied = checkNotNull(previousRequest)
            val actualOutput = if ((result == 0 || keptPrevious) && nativeFault and 2 == 0) activeOutput else -1
            val channelCount = if (actualOutput >= 0) NativeAudio.outputChannelCount() else 0
            val actualInput = if (nativeFault and 1 == 0) NativeAudio.inputDeviceId() else -1
            val actualReturn = actualInput >= 0 && NativeAudio.returnActive()
            val actualMonitor = actualOutput >= 0 && actualInput >= 0 && NativeAudio.monitorActive()
            val outputName = outputInventory.firstOrNull { it.id == actualOutput }?.productName
                ?: "ANDROID OUTPUT"
            val inputName = candidates.firstOrNull { it.id == actualInput }?.productName ?: "INPUT"
            handler.post {
                if (ticket == revision) {
                    routeOpening = false
                    if (result == 0) lastRouteApplyMs = SystemClock.elapsedRealtime() - routeStarted
                    actualInputId = actualInput
                    actualOutputId = actualOutput
                    outputChannels = channelCount
                    appliedRoute = applied.copy(input = actualInput, returnInput = actualReturn, listenMic = actualMonitor)
                        .takeIf { actualOutput >= 0 || actualInput >= 0 }
                    returnSignal = actualReturn && actualOutput >= 0
                    capturing = actualInput >= 0
                    monitoring = actualMonitor
                    mediaOutput = actualOutput >= 0 && wantsMediaOutput
                    applyState()
                    audioStatus = when {
                        monitoring -> "MONITOR · $outputName"
                        mediaOutput -> "MAIN · $outputName"
                        result != 0 -> "RECOVERING · ANDROID MEDIA AVAILABLE"
                        wantsMediaOutput -> "RECOVERING OUTPUT"
                        capturing -> "LIVE INPUT · $inputName"
                        else -> "READY · ANDROID MEDIA"
                    }
                    // A healthy fallback is not torn down just to retry a missing device.
                    // Retry only when the demanded output (or all native streams) is absent.
                    if ((result != 0 && !keptPrevious) || NativeAudio.fault() != 0 ||
                        (wantsMediaOutput && actualOutput < 0) || (next.input >= 0 && actualInput < 0)) {
                        handler.postDelayed(recovery, recoveryDelay(routeFailures))
                        routeFailures = (routeFailures + 1).coerceAtMost(4)
                    } else routeFailures = 0
                    console.refresh()
                }
            }
        }
    }

    private fun resolve(list: List<AudioDeviceInfo>, key: String, output: Boolean): AudioDeviceInfo? {
        if (output) {
            val selected = rankedOutputs(list.map { endpoint(it) }, key, androidMediaRoute()).firstOrNull()
            return list.firstOrNull { it.id == selected?.id }
        }
        return resolveInput(list, key, null)
    }

    private fun androidMediaRoute(): List<Int> =
        if (Build.VERSION.SDK_INT >= 33) runCatching {
            devices.getAudioDevicesForAttributes(mediaAttributes).map { it.id }
        }.getOrDefault(emptyList()) else emptyList()

    private fun usbAddressGroup(address: String): String = address.substringBefore(";device=")

    private fun resolveInput(list: List<AudioDeviceInfo>, key: String, sink: AudioDeviceInfo?): AudioDeviceInfo? {
        val usbGroup = sink?.takeIf(::isUsb)?.address?.let(::usbAddressGroup).orEmpty()
        return list.firstOrNull { key.isNotEmpty() && deviceKey(it) == key }
            ?: list.firstOrNull { usbGroup.isNotEmpty() && isUsb(it) && usbAddressGroup(it.address) == usbGroup }
            ?: list.firstOrNull { isUsb(it) }
            ?: list.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }
            ?: list.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            ?: list.firstOrNull { it.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
    }

    private fun endpoint(device: AudioDeviceInfo) = Endpoint(device.id, deviceKey(device), when {
        isUsb(device) -> EndpointKind.USB
        device.type in intArrayOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL) -> EndpointKind.WIRED
        device.type in intArrayOf(AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC,
            AudioDeviceInfo.TYPE_HDMI_EARC, AudioDeviceInfo.TYPE_DOCK) -> EndpointKind.DIGITAL
        device.type in intArrayOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID) -> EndpointKind.BLUETOOTH
        device.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> EndpointKind.SPEAKER
        else -> EndpointKind.OTHER
    })

    private fun deviceKey(device: AudioDeviceInfo) = "${device.type}:${device.address}:${device.productName}"

    private fun isUsb(device: AudioDeviceInfo) = device.type in
        intArrayOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY)

    private fun audioDevices(input: Boolean): List<AudioDeviceInfo> =
        devices.getDevices(if (input) AudioManager.GET_DEVICES_INPUTS else AudioManager.GET_DEVICES_OUTPUTS)
            .filter { input || endpoint(it).kind != EndpointKind.OTHER }

    internal fun activeDeviceName(input: Boolean): String {
        val actual = if (input) actualInputId else actualOutputId
        if (actual < 0) return if (routeOpening) "CONNECTING" else "NOT ACTIVE"
        return audioDevices(input).firstOrNull { it.id == actual }?.productName?.toString() ?: "ANDROID DEVICE"
    }

    internal fun deviceName(input: Boolean): String {
        val id = if (input) state.inputDevice else state.outputDevice
        val inventory = audioDevices(input)
        val device = resolve(inventory, id, !input)
        val activeId = if (input) actualInputId else actualOutputId
        val active = inventory.firstOrNull { it.id == activeId }
        return when {
            id.isEmpty() -> active?.let { "AUTO · ${it.productName}" } ?: "AUTO"
            device != null && deviceKey(device) == id -> device.productName.toString()
            device != null -> "AUTO FALLBACK · ${device.productName}"
            else -> "ANDROID DEFAULT"
        }
    }

    internal fun setOutputPatch(patch: Int) {
        state.outputPatch = patch
        if (patch != splitPfl) state.pflChannel = -1
        state.changed(false)
        reconcile()
    }

    internal val inputAction get() = when {
        !hasMicrophone() -> "ALLOW MIC"
        inputEnabled -> "STOP INPUT"
        else -> "ENABLE INPUT"
    }

    internal val monitorHint get() = when {
        monitoring -> "Live monitoring active"
        wantMonitor && !hasMicrophone() -> "Microphone permission needed"
        wantMonitor && routeOpening -> "Connecting monitor output…"
        wantMonitor -> "Monitor pending · choose wired or USB"
        else -> "Monitor uses wired or USB audio"
    }

    internal fun autoSetup() {
        if (state.inputDevice.isNotEmpty() || state.outputDevice.isNotEmpty()) {
            state.inputDevice = ""
            state.outputDevice = ""
            state.changed(false)
        }
        reconcile()
    }

    internal fun chooseDevice(input: Boolean) {
        val options = audioDevices(input)
        AlertDialog.Builder(this).setTitle(if (input) "Input device" else "Audio output")
            .setItems((listOf("Auto") + options.map { it.productName.toString() }).toTypedArray()) { _, index ->
                val id = if (index == 0) "" else deviceKey(options[index - 1])
                if (input) state.inputDevice = id else state.outputDevice = id
                state.changed(false)
                reconcile(retry = true)
                console.invalidate()
            }.show()
    }

    internal fun chooseInput(channel: Channel) {
        if (channel === state.browserReserve) { console.showBrowser(); return }
        if (channel === state.mediaReserve) {
            AlertDialog.Builder(this).setTitle("MEDIA reserve")
                .setItems(arrayOf("Open audio file", "Open audio link")) { _, i ->
                    if (i == 0) chooseMedia() else chooseAudioLink()
                }.setNegativeButton("Cancel", null).show()
            return
        }
        AlertDialog.Builder(this).setTitle(channel.name)
            .setSingleChoiceItems(Channel.inputs.toTypedArray(), Channel.inputs.indexOf(channel.input)) { dialog, index ->
                dialog.dismiss()
                val source = Channel.inputs[index]
                val previous = when(source) {
                    "LOCAL MEDIA", Channel.playerReturn, "BROWSER PCM" -> state.channels.take(12).filter { it !== channel && it.input == source }
                    else -> emptyList()
                }
                fun assign() {
                    previous.forEach { it.input = "UNASSIGNED" }
                    channel.input = source
                    state.changed()
                    console.refresh()
                }
                if (previous.isEmpty()) assign()
                else AlertDialog.Builder(this).setTitle("Move $source to ${channel.name}?")
                    .setMessage("Current source: ${previous.joinToString { it.name }}. Channel levels and processing stay unchanged.")
                    .setNegativeButton("Cancel", null).setPositiveButton("Move") { _, _ -> assign() }.show()
            }.show()
    }

    internal fun rename(channel: Channel) {
        val input = EditText(this).apply {
            setSingleLine(true)
            setText(channel.name)
            setTextColor(Color.WHITE)
            selectAll()
        }
        AlertDialog.Builder(this).setTitle("Channel name").setView(input)
            .setNegativeButton("Cancel", null).setPositiveButton("Save") { _, _ ->
                channel.name = input.text.toString().trim().take(24).ifBlank { channel.originalName }
                state.changed(false)
                console.invalidate()
            }.show()
    }

    internal fun chooseMedia() {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }, 2)
    }

    @Deprecated("Activity callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        if (requestCode == 5 || requestCode == 6) {
            val payload = if (requestCode == 5) state.exportSession() else null
            fileWorker.execute {
                val result = runCatching {
                    if (payload != null) {
                        checkNotNull(contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(payload) }
                        null
                    } else checkNotNull(contentResolver.openInputStream(uri)).use { stream ->
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(4096)
                        while (true) {
                            val n = stream.read(buffer)
                            if (n < 0) break
                            require(output.size() + n <= 512 * 1024)
                            output.write(buffer, 0, n)
                        }
                        output.toString(Charsets.UTF_8.name())
                    }
                }
                handler.post {
                    if (!isFinishing && !isDestroyed) {
                        val imported = result.getOrNull()?.let(state::importSession) == true
                        if (imported) { reconcile(); console.refresh() }
                        val message = if (payload != null && result.isSuccess) "Session exported"
                            else if (imported) "Session imported" else "Session file could not be used"
                        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
            return
        }
        if (requestCode != 2) return
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        openMedia(uri, uri.lastPathSegment?.substringAfterLast('/') ?: "Local audio", remember = true)
    }

    internal fun chooseAudioLink() {
        val input = EditText(this).apply {
            setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            hint = "https://…/backing-track.mp3"
        }
        val dialog = AlertDialog.Builder(this).setTitle("Direct audio link")
            .setMessage("Open a mono or stereo audio file over HTTPS.")
            .setView(input).setNegativeButton("Cancel", null).setPositiveButton("Open", null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val address = RemoteAudio.address(input.text.toString())
            if (address == null) {
                input.error = "Enter an HTTPS file URL"
            } else {
                val label = address.path.substringAfterLast('/').ifBlank { address.host }
                openMedia(Uri.parse(address.toASCIIString()), label, remember = false)
                dialog.dismiss()
            }
        }
    }

    private fun openMedia(uri: Uri, label: String, remember: Boolean) {
        if (!selectMediaChannel()) return
        mediaUri = uri
        mediaName = label
        if (remember) {
            getPreferences(MODE_PRIVATE).edit().putString("media-uri", uri.toString())
                .putString("media-name", label).apply()
        }
        player.play(uri, replace = true)
    }

    internal fun toggleMedia() {
        val uri = mediaUri ?: return chooseMedia()
        if (mediaPlaying) player.pause() else if (selectMediaChannel()) player.play(uri)
    }

    private fun selectMediaChannel(): Boolean {
        // Use existing explicit assignment, otherwise a free ordinary channel.
        // Reserved MEDIA remains available when all 12 are occupied.
        applyState()
        val channel = state.channels.firstOrNull { it.nativeId == sourceOwners[2] } ?: state.mediaReserve
        if (channel !== state.mediaReserve && channel.input == "UNASSIGNED") {
            channel.input = "LOCAL MEDIA"
            state.changed()
        }
        applyState()
        return true
    }

    internal fun switchToWeb() {
        webPlaybackSelected = true
        syncBrowserAudio()
    }

    internal fun switchToFile() {
        webPlaybackSelected = false
        resetWebPcm()
        syncBrowserAudio()
    }

    private fun openBrowserMedia(url: String) {
        if (!BrowserAddress.isDirectAudio(url)) return
        // Independent browser decoder/queue, same MAIN render owner.
        browserMediaUri = Uri.parse(url)
        browserMediaName = browserMediaUri?.lastPathSegment.orEmpty().take(100)
        webPlaybackSelected = true
        applyState()
        browserPlayer.play(requireNotNull(browserMediaUri), replace = true, audioOnly = true)
    }

    private fun leaveBrowserMedia() {
        browserMediaUri = null
        browserMediaName = ""
        browserPlayer.stop()
        syncBrowserAudio()
        reconcile()
    }

    private fun toggleBrowserMedia() {
        val uri = browserMediaUri ?: return
        if (browserPlaying) browserPlayer.pause()
        else browserPlayer.play(uri, audioOnly = true)
    }

    private fun updateBrowserMediaStatus() {
        if (!browserOwnsMedia) return
        browser?.updateMediaStatus(browserPlayer.error ?: if (browserPlayer.loading) "Downloading $browserMediaName"
            else browserMediaName, browserPlaying)
    }

    internal fun readDeviceVolume(): Boolean {
        val stream = AudioManager.STREAM_MUSIC
        val next = DeviceVolume(devices.getStreamVolume(stream), devices.getStreamMinVolume(stream),
            devices.getStreamMaxVolume(stream), devices.isVolumeFixed)
        if (next == deviceVolume) return false
        deviceVolume = next
        return true
    }

    internal fun setDeviceVolume(fraction: Float) {
        val volume = deviceVolume
        val target = volume.at(fraction)
        if (!volume.adjustable || target == volume.index) return
        runCatching { devices.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }
        if (readDeviceVolume()) console.invalidate()
    }

    internal fun showDeviceVolume() {
        readDeviceVolume()
        val volume = deviceVolume
        val seek = android.widget.SeekBar(this).apply {
            max = volume.maximum - volume.minimum
            progress = volume.index - volume.minimum
            isEnabled = !volume.fixed
            contentDescription = "Android media volume"
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: android.widget.SeekBar) = Unit
                override fun onStopTrackingTouch(seekBar: android.widget.SeekBar) = Unit
                override fun onProgressChanged(seekBar: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser && max > 0) setDeviceVolume(progress.toFloat() / max)
                }
            })
        }
        AlertDialog.Builder(this).setTitle("Browser volume")
            .setMessage(if (volume.fixed) "Volume is controlled by the connected device."
                else "Adjusts Android media volume.")
            .setView(seek).setPositiveButton("Done", null).show()
    }

    private fun syncBrowserAudio() {
        browser?.deviceAudio(foreground && webPlaybackSelected && browserAudio && !browserOwnsMedia)
        browser?.captureAudio(webPcmEligible)
    }

    private fun acceptWebPacket(bytes: ByteArray, acknowledge: () -> Unit) {
        if (!webPcmEligible || SystemClock.elapsedRealtime() < webPcmRetryAfter) {
            acknowledge()
            return
        }
        val epoch = webPcmEpoch
        val feeding = webPcmActive
        browserPlayer.offerWebPacket(bytes, feeding) { peak, accepted ->
            acknowledge()
            if (!accepted || epoch != webPcmEpoch || !webPcmEligible || feeding != webPcmActive) return@offerWebPacket
            val signal = peak > 0.0001f
            if (webPcmActive) {
                if (!signal && webPcmConfirming) return@offerWebPacket
                if (webPcmConfirming) {
                    webPcmConfirming = false
                    console.refresh()
                }
                scheduleWebPcmTimeout()
            } else if (signal) {
                if (!webPcmRequested) {
                    webPcmRequested = true
                    webPcmStatus = "PCM · STARTING MIXER"
                    scheduleWebPcmTimeout()
                    reconcile()
                }
                if (mediaOutput && actualOutputId >= 0 && !routeOpening && !returnReady) {
                    webPcmActive = true
                    webPcmConfirming = true
                    browserPlayer.resetWebPlayback(true)
                    applyState()
                    scheduleWebPcmTimeout()
                    console.refresh()
                }
            }
        }
    }

    private fun updateWebPcmStatus(status: String) {
        val message = "$status · DIRECT"
        if (!mixerWebSelected || webPcmActive || webPcmStatus == message) return
        webPcmStatus = message
        console.refresh()
    }

    private fun scheduleWebPcmTimeout() {
        handler.removeCallbacks(webPcmTimeout)
        handler.postDelayed(webPcmTimeout, 1200)
    }

    private fun resetWebPcm() {
        handler.removeCallbacks(webPcmTimeout)
        webPcmEpoch++
        if (!webPcmRequested && !webPcmActive) return
        val wasActive = webPcmActive
        webPcmRequested = false
        webPcmActive = false
        webPcmConfirming = false
        if (wasActive) browserPlayer.resetWebPlayback(false)
        reconcile()
        console.refresh()
    }


    internal fun chooseWebAudio() {
        if (browserOwnsMedia) return
        val sources = WebPlaybackPolicy.availableSources(webMixerAvailable)
        AlertDialog.Builder(this)
            .setTitle(if (webMixerAvailable) "Player audio source" else "Mixer PCM unavailable on this WebView")
            .setSingleChoiceItems(sources.map(WebAudio::label).toTypedArray(), sources.indexOf(webAudio)) { dialog, index ->
                dialog.dismiss()
                val source = sources[index]
                if (source == WebAudio.UsbReturn && returnChannel == null) {
                    val free = state.channels.take(12).firstOrNull { it.input == "UNASSIGNED" }
                    if (free == null) {
                        AlertDialog.Builder(this).setTitle("Assign Player Return")
                            .setItems(state.channels.take(12).map { it.name }.toTypedArray()) { _, selected ->
                                state.channels[selected].input = Channel.playerReturn
                                state.changed()
                                selectWebAudio(source)
                            }.setNegativeButton("Cancel", null).show()
                        return@setSingleChoiceItems
                    }
                    free.input = Channel.playerReturn
                    state.changed()
                }
                selectWebAudio(source)
            }.show()
    }

    private fun selectWebAudio(source: WebAudio) {
        if (source == WebAudio.Silent && requestedWebAudio != WebAudio.Silent) webAudioBeforeMute = requestedWebAudio
        requestedWebAudio = source
        webPcmStatus = ""
        webPcmRetryAfter = 0
        resetWebPcm()
        if (returnSelected) setInputEnabled(true)
        reconcile()
        if (returnSelected && !hasMicrophone()) requestMicAccess(4)
        console.refresh()
    }

    private fun browserMixerPageChanged(eligible: Boolean) {
        if (mixerPage == eligible) return
        val previous = webAudio
        mixerPage = eligible
        if (previous == webAudio) return
        webPcmStatus = ""
        webPcmRetryAfter = 0
        resetWebPcm()
        syncBrowserAudio()
        console.refresh()
    }

    internal fun showRecentVideos() { browser?.showRecentVideos() }

    internal fun chooseBrowserTextSize() { browser?.chooseTextSize() }

    internal fun placeBrowser(bounds: android.graphics.Rect?) {
        if (bounds == null) {
            browser?.hideFullscreen()
            browser?.visibility = View.GONE
            return
        }
        if (!foreground) return
        val pane = browser ?: BrowserPane(this, content, webPlaybackSelected && browserAudio,
            ::openBrowserMedia, ::leaveBrowserMedia, ::toggleBrowserMedia,
            ::acceptWebPacket, { resetWebPcm() }, ::updateWebPcmStatus, ::browserMixerPageChanged, console::playerMenu).also {
            content.addView(it, FrameLayout.LayoutParams(1, 1))
            browser = it
        }
        val layout = pane.layoutParams as FrameLayout.LayoutParams
        if (layout.width != bounds.width() || layout.height != bounds.height() ||
            layout.leftMargin != bounds.left || layout.topMargin != bounds.top) {
            layout.width = bounds.width()
            layout.height = bounds.height()
            layout.leftMargin = bounds.left
            layout.topMargin = bounds.top
            pane.layoutParams = layout
        }
        pane.visibility = View.VISIBLE
        syncBrowserAudio()
        updateBrowserMediaStatus()
    }

    private fun applyState() {
        // Withdraw the old PCM lane before unmuting the WebView. The new
        // output may recover before the next UI callback or browser packet.
        if (webPcmActive && !mediaOutput) {
            webPcmActive = false
            webPcmConfirming = false
            webPcmEpoch++
            browserPlayer.resetWebPlayback(false)
            webPcmStatus = "PCM INTERRUPTED · DIRECT"
            scheduleWebPcmTimeout()
        }
        // Request WebView mute before admitting the active return graph.
        // Restore direct playback after native route publication on loss.
        if (!browserAudio) syncBrowserAudio()
        val accepted = controlDispatch.publish(state, returnSignal, capturing, monitoring, mediaPlaying, browserPlaying,
            hardwareMonitor = outputChannels == 4 && state.outputPatch in firstSplitAux until splitPfl)
        if (webPcmActive && !accepted) {
            handler.removeCallbacks(webPcmTimeout)
            handler.post(webPcmTimeout)
        }
        NativeAudio.setSonKuEnabled(state.sonKuOn)
        if (browserAudio) syncBrowserAudio()
    }

}
