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
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import java.util.concurrent.Executors
import kotlin.math.pow

internal object NativeAudio {
    init { System.loadLibrary("arsonplay") }
    external fun open(input: Int, output: Int): Int
    external fun close()
    external fun apply(parameters: FloatArray)
    external fun readPeaks(peaks: FloatArray)
    external fun readGateActivity(channel: Int, peaks: FloatArray)
    external fun fault(): Int
}

class MainActivity : Activity() {
    private lateinit var state: MixerState
    private lateinit var console: MixerView
    private lateinit var devices: AudioManager
    private val worker = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val parameters = FloatArray(121)
    private var foreground = false
    private var wantMonitor = false
    internal var monitoring = false
        private set
    internal var audioStatus = "MONITOR OFF"
        private set
    @Volatile private var revision = 0
    private var player: MediaPlayer? = null
    private var prepared = false
    internal var mediaName: String = ""
        private set
    internal val mediaPlaying: Boolean get() = prepared && player?.isPlaying == true
    private var mediaUri: Uri? = null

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
        console = MixerView(this, state)
        setContentView(console)
        console.setOnApplyWindowInsetsListener { _, insets ->
            val cutout = insets.displayCutout
            console.setSafeArea(cutout?.safeInsetLeft ?: 0, cutout?.safeInsetTop ?: 0,
                cutout?.safeInsetRight ?: 0, cutout?.safeInsetBottom ?: 0)
            insets
        }
        state.onChange = ::applyState
        applyState()
        getPreferences(MODE_PRIVATE).getString("media-uri", null)?.let {
            mediaUri = Uri.parse(it)
            mediaName = getPreferences(MODE_PRIVATE).getString("media-name", "") ?: ""
        }
        immerse()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immerse()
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
        if (wantMonitor) reconcile()
        console.startFrames()
    }

    override fun onStop() {
        foreground = false
        devices.unregisterAudioDeviceCallback(deviceChanges)
        console.stopFrames()
        reconcile()
        if (mediaPlaying) player?.pause()
        state.flush()
        super.onStop()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        worker.shutdown()
        super.onDestroy()
    }

    @Deprecated("Activity callback")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (state.page == Page.MIX) super.onBackPressed() else console.back()
    }

    internal fun toggleMonitor() {
        if (!wantMonitor && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        wantMonitor = !wantMonitor
        reconcile()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 1) return
        wantMonitor = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        if (wantMonitor) reconcile() else {
            audioStatus = "MIC PERMISSION REQUIRED"
            console.invalidate()
        }
    }

    private fun devicesChanged() {
        if (wantMonitor) reconcile() else console.invalidate()
    }

    internal fun checkFault() {
        if (monitoring && NativeAudio.fault() != 0) reconcile()
    }

    private fun reconcile() {
        val ticket = ++revision
        monitoring = false
        val start = foreground && wantMonitor
        val inputs = audioDevices(true)
        val outputs = audioDevices(false)
        val input = resolve(inputs, state.inputDevice, false)
        val output = resolve(outputs, state.outputDevice, true)
        val available = input != null && output != null
        audioStatus = when {
            !start -> "MONITOR OFF"
            output == null -> "CONNECT HEADPHONES OR USB OUTPUT"
            input == null -> "WAITING FOR SELECTED INPUT"
            else -> "OPENING AUDIO"
        }
        console.invalidate()
        worker.execute {
            if (ticket != revision) return@execute
            NativeAudio.close()
            val result = if (start && available) NativeAudio.open(input!!.id, output!!.id) else null
            handler.post {
                if (ticket == revision && result != null) {
                    monitoring = result == 0
                    audioStatus = if (monitoring) "LIVE INPUT · ${output!!.productName}" else "AUDIO ROUTE UNAVAILABLE ($result)"
                    console.invalidate()
                }
            }
        }
    }

    private fun resolve(list: List<AudioDeviceInfo>, key: String, output: Boolean): AudioDeviceInfo? =
        if (key.isNotEmpty()) list.find { deviceKey(it) == key } else
            list.firstOrNull { isUsb(it) } ?: if (output) list.firstOrNull() else
                list.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC } ?: list.firstOrNull()

    private fun deviceKey(device: AudioDeviceInfo) = "${device.type}:${device.address}:${device.productName}"

    private fun isUsb(device: AudioDeviceInfo) = device.type in
        intArrayOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY)

    private fun audioDevices(input: Boolean): List<AudioDeviceInfo> =
        devices.getDevices(if (input) AudioManager.GET_DEVICES_INPUTS else AudioManager.GET_DEVICES_OUTPUTS)
            .filter { input || isUsb(it) || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }

    internal fun deviceName(input: Boolean): String {
        val id = if (input) state.inputDevice else state.outputDevice
        val device = resolve(audioDevices(input), id, !input)
        return when {
            id.isEmpty() -> if (device == null) "AUTO" else "AUTO · ${device.productName}"
            device != null -> device.productName.toString()
            else -> "SELECTED DEVICE DISCONNECTED"
        }
    }

    internal fun chooseDevice(input: Boolean) {
        val options = audioDevices(input)
        AlertDialog.Builder(this).setTitle(if (input) "Input device" else "Monitor output")
            .setItems((listOf("Auto") + options.map { it.productName.toString() }).toTypedArray()) { _, index ->
                val id = if (index == 0) "" else deviceKey(options[index - 1])
                if (input) state.inputDevice = id else state.outputDevice = id
                state.changed(false)
                if (wantMonitor) reconcile()
                console.invalidate()
            }.show()
    }

    internal fun chooseInput(channel: Channel) {
        AlertDialog.Builder(this).setTitle(channel.name)
            .setSingleChoiceItems(Channel.inputs.toTypedArray(), Channel.inputs.indexOf(channel.input)) { dialog, index ->
                channel.input = Channel.inputs[index]
                state.changed()
                console.invalidate()
                dialog.dismiss()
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
        mediaUri = uri
        mediaName = uri.lastPathSegment ?: "Local audio"
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) mediaName = it.getString(0) ?: mediaName
            }
        }
        getPreferences(MODE_PRIVATE).edit().putString("media-uri", uri.toString()).putString("media-name", mediaName).apply()
        loadMedia(uri)
    }

    internal fun toggleMedia() {
        val uri = mediaUri ?: return chooseMedia()
        if (prepared) {
            player?.let { if (it.isPlaying) it.pause() else it.start() }
            console.invalidate()
        } else if (player == null) {
            loadMedia(uri)
        }
    }

    internal fun openYouTube() {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/"))) }
    }

    private fun loadMedia(uri: Uri) {
        player?.release()
        prepared = false
        val next = MediaPlayer()
        player = next
        next.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
        next.setOnPreparedListener {
            if (player === it) {
                prepared = true
                applyMediaVolume()
                if (foreground) it.start()
                console.invalidate()
            }
        }
        next.setOnCompletionListener { console.invalidate() }
        next.setOnErrorListener { _, _, _ -> mediaError(); true }
        runCatching {
            next.setDataSource(this, uri)
            next.prepareAsync()
        }.onFailure { mediaError() }
        console.invalidate()
    }

    private fun mediaError() {
        player?.release()
        player = null
        prepared = false
        mediaName = "Local audio unavailable"
        console.invalidate()
    }

    private fun applyMediaVolume() {
        val channel = state.channels.firstOrNull { it.input == "LOCAL MEDIA" }
        val main = state.main
        val media = state.media
        val soloed = state.channels.any { it.solo } || media.solo
        val volume = if (channel == null || channel.mute || main.mute || media.mute ||
            (soloed && !channel.solo && !media.solo)) 0f
        else (amplitude(channel.level) * amplitude(main.level) * amplitude(media.level)).coerceIn(0f, 1f)
        if (prepared) player?.setVolume(volume, volume)
    }

    private fun applyState() {
        val soloed = state.channels.any { it.solo } || state.media.solo
        state.channels.forEachIndexed { index, channel ->
            val i = index * 10
            val route = Channel.inputs.indexOf(channel.input)
            parameters[i] = if (route in 1..3) route.toFloat() else 0f
            parameters[i + 1] = 10f.pow(channel.trim / 20f)
            val gain = if (channel.mute || (soloed && !channel.solo)) 0f else amplitude(channel.level)
            parameters[i + 2] = gain * (1f - channel.pan.coerceAtLeast(0f))
            parameters[i + 3] = gain * (1f + channel.pan.coerceAtMost(0f))
            parameters[i + 4] = if (channel.gateOn) 1f else 0f
            channel.gate.copyInto(parameters, i + 5)
        }
        parameters[120] = if (state.main.mute) 0f else amplitude(state.main.level)
        NativeAudio.apply(parameters)
        applyMediaVolume()
    }

    private fun amplitude(db: Float) = if (db <= -60f) 0f else 10f.pow(db / 20f)
}
