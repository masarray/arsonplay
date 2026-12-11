package com.arsonplay.mixer

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import java.util.concurrent.Executors
import kotlin.math.pow

internal object NativeAudio {
    init { System.loadLibrary("arsonplay") }
    external fun open(input: Int, output: Int, listenMic: Boolean, returnInput: Boolean): Int
    external fun setMediaPlaying(enabled: Boolean)
    external fun resetMedia()
    external fun pendingMedia(): Int
    external fun startBrowserPcm()
    external fun stopBrowserPcm()
    external fun pendingBrowserPcm(): Int
    external fun pushBrowserPcm(buffer: java.nio.ByteBuffer, frames: Int, rate: Int): Int
    external fun consumedMediaFrames(): Long
    external fun pushMedia(buffer: java.nio.ByteBuffer, offset: Int, frames: Int, rate: Int): Int
    external fun close()
    external fun apply(parameters: FloatArray): Boolean
    external fun applyChanges(changes: FloatArray, count: Int): Boolean
    external fun readAcceptedControls(parameters: FloatArray)
    external fun readPeaks(peaks: FloatArray, preFader: Boolean)
    external fun readMainDynamics(values: FloatArray)
    external fun readGateActivity(channel: Int, peaks: FloatArray)
    external fun setRtaTarget(token: Int)
    external fun readRta(token: Int, values: FloatArray): Boolean
    external fun renderRate(): Int
    external fun channelReduction(channel: Int): Float
    external fun fault(): Int
    external fun outputDeviceId(): Int
    external fun inputDeviceId(): Int
    external fun returnActive(): Boolean
    external fun setSonKuEnabled(enabled: Boolean)
    external fun sonKuStatus(): Int
}

class MainActivity : Activity() {
    private lateinit var state: MixerState
    private lateinit var console: MixerView
    private lateinit var devices: AudioManager
    private lateinit var content: FrameLayout
    private var browser: BrowserPane? = null
    private var webPlaybackSelected = true
    internal var deviceVolume = DeviceVolume(0, 0, 0, false)
        private set
    private val worker = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val parameters = FloatArray(13 * 26 + 20)
    private val controlDispatch = MixerControlDispatch(parameters.size)
    private var foreground = false
    private var wantMonitor = false
    private var inputEnabled = true
    private var requestedRoute: AudioRoute? = null
    private var appliedRoute: AudioRoute? = null
    private var actualOutputId = -1
    private var actualInputId = -1
    private var routeOpening = false
    private var routeFailures = 0
    private val deviceRefresh = Runnable { if (foreground) { routeFailures = 0; reconcile(); console.refresh() } }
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
    private enum class WebAudio { Auto, Silent, UsbReturn }
    private var webAudio = WebAudio.Auto
    internal val browserAudio get() = webAudio == WebAudio.Auto
    internal val webMuteAvailable by lazy {
        runCatching { androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.MUTE_AUDIO) }
            .getOrDefault(false)
    }
    internal fun toggleWebMute() {
        if (!webMuteAvailable || returnSelected) return
        selectWebAudio(if (browserAudio) WebAudio.Silent else WebAudio.Auto)
    }
    internal val mediaChannel get() = state.channels.dropLast(1).firstOrNull { it.input == "LOCAL MEDIA" } ?: state.mediaReserve
    internal val returnSelected get() = webAudio == WebAudio.UsbReturn
    internal val returnChannel get() = state.channels.firstOrNull { it.input == Channel.playerReturn }
    private var returnSignal = false
    private var returnAssigned = false
    internal val returnReady get() = appliedRoute?.returnInput == true && capturing
    internal val webStatus get() = if (browserOwnsMedia) {
        if (player.error != null) "BROWSER AUDIO · ERROR" else if (mediaLoading) "BROWSER AUDIO · LOADING"
        else if (mediaPlaying && !mediaOutput) "BROWSER AUDIO · WAITING OUTPUT"
        else "BROWSER PCM → MAIN"
    } else when (webAudio) {
        WebAudio.Silent -> "WEB MUTED"
        WebAudio.Auto -> if (deviceVolume.percent == 0) "MEDIA VOLUME 0%" else "DIRECT · NO MIXER PCM"
        WebAudio.UsbReturn -> when {
            !hasMicrophone() -> "USB RETURN · ALLOW INPUT"
            returnChannel == null -> "USB RETURN · ASSIGN CHANNEL"
            !returnReady -> "USB RETURN · WAITING FOR INPUT"
            (appliedRoute?.output ?: -1) < 0 -> "USB RETURN · WAITING FOR OUTPUT"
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
    private val wantsMediaOutput get() = mediaPlaying
    private var mediaUri: Uri? = null
    private var browserMediaUri: Uri? = null
    private var browserMediaName = ""
    internal val browserOwnsMedia get() = browserMediaUri != null

    private val deviceChanges = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = devicesChanged()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = devicesChanged()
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
        volumeControlStream = AudioManager.STREAM_MUSIC
        readDeviceVolume()
        console = MixerView(this, state)
        player = LocalPcmPlayer(this) {
            updateBrowserMediaStatus()
            reconcile()
            console.refresh()
        }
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
            if (returnSelected && (returnChannel != null) != returnAssigned) reconcile()
            applyState()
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
        reconcile()
        browser?.resume()
        syncBrowserAudio()
        readDeviceVolume()
        console.startFrames()
    }

    override fun onStop() {
        foreground = false
        handler.removeCallbacks(recovery)
        handler.removeCallbacks(deviceRefresh)
        devices.unregisterAudioDeviceCallback(deviceChanges)
        console.stopFrames()
        browser?.pause()
        player.pause()
        reconcile()
        state.flush()
        super.onStop()
    }

    override fun onDestroy() {
        console.dispose()
        player.close()
        browser?.release()
        browser = null
        worker.shutdown()
        super.onDestroy()
    }

    @Deprecated("Activity callback")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (state.page == Page.PLAYER && browser?.takeIf { it.visibility == View.VISIBLE }?.back() == true) return
        if (state.page == Page.MIX) super.onBackPressed() else console.back()
    }

    internal fun toggleInput() {
        if (!hasMicrophone()) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        setInputEnabled(!inputArmed)
        if (!inputEnabled) wantMonitor = false
        reconcile(retry = true)
    }

    internal fun toggleMonitor() {
        if (!hasMicrophone()) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 3)
            return
        }
        wantMonitor = !wantMonitor
        if (wantMonitor) setInputEnabled(true)
        reconcile(retry = true)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode !in 1..4 || requestCode == 2) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            setInputEnabled(true)
            if (requestCode == 3) wantMonitor = true
        }
        reconcile(retry = true)
    }

    private fun hasMicrophone() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun setInputEnabled(enabled: Boolean) {
        inputEnabled = enabled
        getPreferences(MODE_PRIVATE).edit().putBoolean("input-enabled", enabled).apply()
    }

    private fun devicesChanged() {
        handler.removeCallbacks(deviceRefresh)
        handler.postDelayed(deviceRefresh, 180L)
    }

    internal fun checkFault() {
        if (foreground && !routeOpening && appliedRoute != null && NativeAudio.fault() != 0)
            reconcile(retry = true)
    }

    private fun reconcile(retry: Boolean = false) {
        val allowed = foreground && inputEnabled && hasMicrophone()
        val candidates = if (allowed) audioDevices(true) else emptyList()
        returnAssigned = returnChannel != null
        val usb = if (returnSelected && returnAssigned) {
            val inputs = candidates.filter { isUsb(it) && (it.channelCounts.isEmpty() || it.channelCounts.any { n -> n >= 2 }) }
            inputs.firstOrNull { deviceKey(it) == state.inputDevice } ?: inputs.firstOrNull()
        } else null
        val input = usb ?: resolve(candidates, state.inputDevice, false)
        val fallbackInput = resolve(candidates.filter { it.id != input?.id && (usb == null || !isUsb(it)) }, "", false)
        val useReturn = usb != null
        val wantsOutput = foreground && (wantsMediaOutput || useReturn || ((mediaUri != null || browserOwnsMedia) && (appliedRoute?.output ?: -1) >= 0))
        val outputInventory = audioDevices(false)
        val outputs = rankedOutputs(outputInventory.map { endpoint(it) }, state.outputDevice)
        val output = if (wantsOutput || (input != null && wantMonitor))
            outputs.firstOrNull() else null
        val outputId = output?.id ?: if (wantsOutput) 0 else -1
        val listenMic = input != null && wantMonitor && output?.kind?.monitorSafe == true
        val next = if (input != null || outputId >= 0) AudioRoute(input?.id ?: -1, outputId, listenMic, useReturn) else null
        if (next == null) {
            audioStatus = when {
                foreground -> "READY · ANDROID MEDIA"
                else -> "INPUT OFF"
            }
        }
        if (!retry && requestedRoute == next && (next == null || routeOpening || appliedRoute != null)) {
            mediaOutput = wantsMediaOutput && (appliedRoute?.output ?: -1) >= 0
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
        val retained = next?.let { retainedOutput(previousRequest?.output, oldDesired?.output, it.output,
            outputs.map { ep -> ep.id }.toSet(), NativeAudio.fault()) }
        val preserveOutput = retained != null
        if (!preserveOutput) mediaOutput = false
        if (next == null) { appliedRoute = null; actualInputId = -1; actualOutputId = -1; capturing = false; monitoring = false; returnSignal = false }
        applyState()
        val ticket = ++revision
        if (next != null && !preserveOutput) audioStatus = "RECOVERING AUDIO"
        console.refresh()
        val effective = next?.let { if (retained != null) it.copy(output = retained, listenMic = it.listenMic && outputs.any { ep -> ep.id == retained && ep.kind.monitorSafe }) else it }
        val attempts = effective?.let { routeAttempts(it, outputs, fallbackInput?.id) }.orEmpty()
        worker.execute {
            if (ticket != revision) return@execute
            if (next == null) {
                NativeAudio.close()
                return@execute
            }
            var applied = next
            var result = -1
            for (attempt in attempts) {
                if (ticket != revision) return@execute
                applied = attempt
                result = NativeAudio.open(attempt.input, attempt.output, attempt.listenMic, attempt.returnInput)
                if (result == 0) {
                    // Native open can succeed with output alone. Try alternate
                    // input on the SAME healthy output, never another output.
                    if (attempt.input >= 0 && NativeAudio.inputDeviceId() < 0 && fallbackInput != null) {
                        val alternate = attempt.copy(input = fallbackInput.id, returnInput = false)
                        NativeAudio.open(alternate.input, alternate.output, alternate.listenMic, false)
                        applied = alternate
                    }
                    break
                }
            }
            val actualOutput = if (result == 0 && applied.output >= 0) NativeAudio.outputDeviceId() else -1
            val actualInput = if (result == 0) NativeAudio.inputDeviceId() else -1
            val actualReturn = result == 0 && NativeAudio.returnActive()
            val outputName = outputInventory.firstOrNull { it.id == actualOutput }?.productName
                ?: "ANDROID OUTPUT"
            val inputName = candidates.firstOrNull { it.id == actualInput }?.productName ?: "INPUT"
            handler.post {
                if (ticket == revision) {
                    routeOpening = false
                    actualInputId = actualInput
                    actualOutputId = actualOutput
                    appliedRoute = applied.copy(input = actualInput, returnInput = actualReturn).takeIf { result == 0 }
                    returnSignal = appliedRoute?.returnInput == true
                    capturing = result == 0 && actualInput >= 0
                    monitoring = capturing && applied.listenMic
                    mediaOutput = result == 0 && actualOutput >= 0 && wantsMediaOutput
                    applyState()
                    audioStatus = when {
                        result != 0 -> "RECOVERING · ANDROID MEDIA AVAILABLE"
                        monitoring -> "MONITOR · $outputName"
                        mediaOutput -> "MAIN · $outputName"
                        wantsMediaOutput -> "RECOVERING OUTPUT"
                        capturing -> "LIVE INPUT · $inputName"
                        else -> "READY · ANDROID MEDIA"
                    }
                    // A healthy fallback is not torn down just to retry a missing device.
                    // Retry only when the demanded output (or all native streams) is absent.
                    if (result != 0 || (wantsMediaOutput && actualOutput < 0) || (next.input >= 0 && actualInput < 0)) {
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
            val selected = rankedOutputs(list.map { endpoint(it) }, key).firstOrNull()
            return list.firstOrNull { it.id == selected?.id }
        }
        return list.firstOrNull { key.isNotEmpty() && deviceKey(it) == key }
            ?: list.firstOrNull { isUsb(it) }
            ?: list.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }
            ?: list.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            ?: list.firstOrNull { it.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
    }

    private fun endpoint(device: AudioDeviceInfo) = Endpoint(device.id, deviceKey(device), when {
        isUsb(device) -> EndpointKind.USB
        device.type in intArrayOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL) -> EndpointKind.WIRED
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
        val device = resolve(audioDevices(input), id, !input)
        return when {
            id.isEmpty() -> if (device == null) "AUTO" else "AUTO · ${device.productName}"
            device != null && deviceKey(device) == id -> device.productName.toString()
            device != null -> "AUTO FALLBACK · ${device.productName}"
            else -> "ANDROID DEFAULT"
        }
    }

    internal fun autoSetup() {
        state.inputDevice = ""
        state.outputDevice = ""
        state.changed(false)
        reconcile(retry = true)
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
                    "LOCAL MEDIA", Channel.playerReturn -> state.channels.dropLast(1).filter { it !== channel && it.input == source }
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
        if (requestCode != 2 || resultCode != RESULT_OK) return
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
        if (browserOwnsMedia) {
            webPlaybackSelected = false
            syncBrowserAudio()
            browser?.leaveMedia()
        }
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
        val slot = mediaSlot(state.channels.map { it.input },
            state.channels.map { !it.mute && it.level > -60f }, state.channels.lastIndex)
        val channel = state.channels[slot]
        if (channel !== state.mediaReserve && channel.input == "UNASSIGNED") {
            channel.input = "LOCAL MEDIA"
            state.changed()
        }
        applyState()
        return true
    }

    internal fun switchToWeb() {
        if (mediaPlaying) player.pause()
        webPlaybackSelected = true
        syncBrowserAudio()
    }

    internal fun switchToFile() {
        webPlaybackSelected = false
        syncBrowserAudio()
        browser?.leaveMedia()
    }

    private fun openBrowserMedia(url: String) {
        if (!BrowserAddress.isDirectAudio(url)) return
        // BrowserPane already released the renderer. The existing single
        // media decoder/queue is reused, not a second audio output.
        browserMediaUri = Uri.parse(url)
        browserMediaName = browserMediaUri?.lastPathSegment.orEmpty().take(100)
        webPlaybackSelected = true
        webAudio = WebAudio.Auto
        selectMediaChannel()
        player.play(requireNotNull(browserMediaUri), replace = true, audioOnly = true)
    }

    private fun leaveBrowserMedia() {
        browserMediaUri = null
        browserMediaName = ""
        player.stop()
        syncBrowserAudio()
        reconcile()
    }

    private fun toggleBrowserMedia() {
        val uri = browserMediaUri ?: return
        if (mediaPlaying) player.pause()
        else player.play(uri, audioOnly = true)
    }

    private fun updateBrowserMediaStatus() {
        if (!browserOwnsMedia) return
        browser?.updateMediaStatus(player.error ?: if (mediaLoading) "Downloading $browserMediaName"
            else browserMediaName, mediaPlaying)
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
        if (volume.fixed || target == volume.index) return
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
        AlertDialog.Builder(this).setTitle("YouTube / Web volume")
            .setMessage(if (volume.fixed) "Volume is controlled by the connected device."
                else "Adjusts Android media volume.")
            .setView(seek).setPositiveButton("Done", null).show()
    }

    private fun syncBrowserAudio() {
        browser?.deviceAudio(foreground && webPlaybackSelected && browserAudio && !browserOwnsMedia)
    }

    internal fun chooseWebAudio() {
        if (browserOwnsMedia) return
        AlertDialog.Builder(this).setTitle("Player audio source")
            .setSingleChoiceItems(arrayOf("Auto · play web audio on Android", "Silent web",
                "USB return · stereo from another player"), webAudio.ordinal) { dialog, index ->
                dialog.dismiss()
                val source = WebAudio.entries[index]
                if (source == WebAudio.UsbReturn && returnChannel == null) {
                    val free = state.channels.dropLast(1).firstOrNull { it.input == "UNASSIGNED" }
                    if (free == null) {
                        AlertDialog.Builder(this).setTitle("Assign Player Return")
                            .setItems(state.channels.dropLast(1).map { it.name }.toTypedArray()) { _, selected ->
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
        webAudio = source
        syncBrowserAudio()
        if (returnSelected) {
            setInputEnabled(true)
            if (!hasMicrophone()) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 4)
        }
        reconcile()
        console.refresh()
    }

    internal fun placeBrowser(bounds: android.graphics.Rect?) {
        if (bounds == null) {
            browser?.hideFullscreen()
            browser?.visibility = View.GONE
            return
        }
        if (!foreground) return
        val pane = browser ?: BrowserPane(this, content, webPlaybackSelected && browserAudio,
            ::openBrowserMedia, ::leaveBrowserMedia, ::toggleBrowserMedia).also {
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
        val selectedReturn = if (returnSignal) returnChannel else null
        val selectedMedia = mediaChannel
        fun route(channel: Channel): Int = if (channel.input == "LOCAL MEDIA" && channel !== selectedMedia) 0
            else playerRoute(Channel.inputs.indexOf(channel.input), selectedReturn != null, channel === selectedReturn)
        val soloed = state.channels.any { channel ->
            channel.solo && when (route(channel)) {
                4 -> mediaPlaying
                5 -> returnReady
                in 1..3 -> capturing && (monitoring || !mediaPlaying)
                else -> false
            }
        }
        state.channels.forEachIndexed { index, channel ->
            val i = index * 26
            parameters[i] = route(channel).toFloat()
            parameters[i + 1] = 10f.pow(channel.trim / 20f)
            val gain = if (channel.mute || (soloed && !channel.solo)) 0f else amplitude(channel.level)
            parameters[i + 2] = gain * (1f - channel.pan.coerceAtLeast(0f))
            parameters[i + 3] = gain * (1f + channel.pan.coerceAtMost(0f))
            parameters[i + 4] = if (channel.gateOn) 1f else 0f
            channel.gate.copyInto(parameters, i + 5)
            parameters[i + 10] = if (channel.eqOn) 1f else 0f
            channel.bands.forEachIndexed { bandIndex, band ->
                val b = i + 11 + bandIndex * 3
                parameters[b] = band.hz
                parameters[b + 1] = band.db
                parameters[b + 2] = band.q
            }
            parameters[i + 20] = if (channel.compOn) 1f else 0f
            channel.comp.copyInto(parameters, i + 21)
        }
        val base = 13 * 26
        val main = state.main
        parameters[base] = if (main.mute) 0f else amplitude(main.level)
        parameters[base + 1] = if (main.eqOn) 1f else 0f
        main.bands.forEachIndexed { i, b ->
            parameters[base + 2 + i * 3] = b.hz
            parameters[base + 3 + i * 3] = b.db
            parameters[base + 4 + i * 3] = b.q
        }
        parameters[base + 11] = if (main.compOn) 1f else 0f
        main.comp.copyInto(parameters, base + 12)
        parameters[base + 17] = if (state.limiterOn) 1f else 0f
        parameters[base + 18] = state.limiterCeiling
        parameters[base + 19] = state.limiterRelease
        controlDispatch.publish(parameters)
        NativeAudio.setSonKuEnabled(state.sonKuOn)
    }

    private fun amplitude(db: Float) = if (db <= -60f) 0f else 10f.pow(db / 20f)
}
