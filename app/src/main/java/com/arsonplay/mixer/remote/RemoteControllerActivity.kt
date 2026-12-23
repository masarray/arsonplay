package com.arsonplay.mixer.remote

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import com.google.zxing.integration.android.IntentIntegrator
import kotlin.math.roundToInt
import java.util.Locale

/** Separate control-only workflow; does not open media, route audio, or dispatch local mixer intents. */
class RemoteControllerActivity : Activity() {
    private val graphite = Color.rgb(27, 33, 39)
    private val panel = Color.rgb(40, 49, 56)
    private val mint = Color.rgb(112, 229, 203)
    private val textColor = Color.rgb(230, 238, 241)
    private val pending = mutableSetOf<Pair<ULong, PhoneOp>>()
    private val strips = LinkedHashMap<ULong, Strip>()
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private lateinit var entry: LinearLayout
    private lateinit var field: EditText
    private lateinit var scan: Button
    private lateinit var join: Button
    private lateinit var stripBank: LinearLayout
    private lateinit var deck: HorizontalScrollView
    private var client: PhoneRemoteClient? = null
    private var state: PhoneSnapshot? = null
    private var generation = 0L
    private var destroyed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setBackgroundColor(graphite)
        }
        val toolbar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        toolbar.addView(button("Kembali") { finish() })
        toolbar.addView(label("ArSonPlay  |  Remote HP", 20, mint, bold = true),
            LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(10) })
        toolbar.addView(button("Putuskan") { disconnect("Terputus. Mixer komputer tetap berjalan.") })
        root.addView(toolbar)
        status = label("Belum terhubung", 15, textColor)
        root.addView(status)
        entry = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        entry.addView(label("Pindai QR Remote HP dari ArSonMix", 19, textColor, bold = true))
        entry.addView(label("HP dan komputer berada di Wi-Fi lokal yang sama. Mixer komputer tidak mengirim audio ke HP.", 14, textColor))
        field = EditText(this).apply {
            hint = "Tempel kode Remote HP"
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setTextColor(textColor)
            setHintTextColor(Color.LTGRAY)
            filters = arrayOf(android.text.InputFilter.LengthFilter(160))
            background = box(panel)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            isSaveEnabled = false
        }
        entry.addView(field, LinearLayout.LayoutParams(-1, dp(52)))
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        scan = button("Pindai QR") { scanQr() }
        join = button("Hubungkan") { connect(field.text.toString()) }
        actions.addView(scan, LinearLayout.LayoutParams(0, dp(52), 1f))
        actions.addView(join, LinearLayout.LayoutParams(0, dp(52), 1f))
        entry.addView(actions)
        root.addView(entry)
        stripBank = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP
        }
        deck = HorizontalScrollView(this).apply {
            isFillViewport = false
            addView(stripBank, android.view.ViewGroup.LayoutParams(-2, -1))
            visibility = View.GONE
        }
        root.addView(deck, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    @Suppress("DEPRECATION")
    private fun scanQr() {
        if (client != null) return
        // CaptureActivity asks CAMERA only when explicitly opened. No network or
        // arbitrary intents for scanner content. QR payload goes to strict parser.
        try {
            IntentIntegrator(this)
                .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
                .setPrompt("Pindai QR Remote HP")
                .setBeepEnabled(false)
                .setBarcodeImageEnabled(false)
                .setOrientationLocked(false)
                .initiateScan()
        } catch (_: Exception) {
            status.text = "Kamera tidak tersedia. Tempel kode Remote HP."
        }
    }

    @Deprecated("Legacy result API used by existing plain Android Activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val scanResult = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (scanResult != null) {
            val payload = scanResult.contents
            if (payload != null) connect(payload)
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    private fun connect(payload: String) {
        if (client != null || destroyed) return
        val credential = PhoneInvite.parse(payload)
        field.text.clear()
        if (credential == null) {
            status.text = "QR/kode bukan Remote HP lokal yang valid."
            return
        }
        val session = ++generation
        entry.visibility = View.GONE
        status.text = "Menghubungkan..."
        client = PhoneRemoteClient(credential) { event ->
            runOnUiThread {
                if (!destroyed && generation == session) receive(event)
            }
        }.also { it.start() }
    }

    private fun receive(event: PhoneUpdate) {
        when(event.phase) {
            PhonePhase.CONNECTING -> status.text = "Menghubungkan..."
            PhonePhase.WAITING -> status.text = "Menunggu izin di komputer"
            PhonePhase.ACTIVE, PhonePhase.VIEW_ONLY -> {
                val receipt = event.receipt
                if (receipt != null) pending.remove(receipt.id to receipt.op)
                state = event.snapshot
                val ready = state?.ready == true
                status.text = when {
                    receipt != null && !receipt.accepted -> "Perubahan tidak diterima. Nilai mixer terbaru ditampilkan."
                    ready -> "Terhubung  |  Kontrol kanal"
                    else -> "Mixer belum siap. Kontrol tertunda."
                }
                showRows(state)
            }
            PhonePhase.ENDED -> disconnect("Sesi ditutup atau ditolak. Pindai QR baru.")
            PhonePhase.FAILED -> disconnect("Koneksi gagal atau terputus. Cek Wi-Fi dan buat QR baru.")
        }
    }

    private fun disconnect(message: String) {
        ++generation
        client?.stop()
        client = null
        pending.clear()
        state = null
        stripBank.removeAllViews()
        strips.clear()
        deck.visibility = View.GONE
        field.text.clear()
        entry.visibility = View.VISIBLE
        status.text = message
    }

    private fun showRows(snapshot: PhoneSnapshot?) {
        val rows = snapshot?.rows.orEmpty()
        val ids = rows.map { it.id }
        if (strips.keys.toList() != ids) {
            stripBank.removeAllViews()
            strips.clear()
            for (row in rows) {
                val strip = Strip(row.id)
                strips[row.id] = strip
                stripBank.addView(strip.container, LinearLayout.LayoutParams(dp(166), -1).apply {
                    rightMargin = dp(8); topMargin = dp(8)
                })
            }
        }
        rows.forEach { row -> strips[row.id]?.render(row, snapshot?.ready == true) }
        deck.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun commit(id: ULong, op: PhoneOp, value: Double, observed: PhoneSnapshot? = state) {
        val key = id to op
        if (key in pending || client?.submit(id, op, value, observed) != true) {
            status.text = "Kontrol belum diterima. Coba setelah mixer siap."
            showRows(state)
            return
        }
        pending.add(key)
        status.text = "Menunggu konfirmasi mixer..."
        showRows(state)
    }

    private inner class Strip(private val id: ULong) {
        val container = LinearLayout(this@RemoteControllerActivity).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(9), dp(7), dp(9), dp(7)); background = box(panel)
        }
        private val name = label("", 17, mint, bold = true)
        private val acceptedFader = label("", 13, textColor)
        private val level = VerticalFader(this@RemoteControllerActivity)
        private val meter = label("Meter —", 12, textColor)
        private val panValue = label("", 12, textColor)
        private val pan = SeekBar(this@RemoteControllerActivity).apply {
            max = 200; progressTintList = ColorStateList.valueOf(mint); thumbTintList = ColorStateList.valueOf(Color.WHITE)
        }
        private val mute = button("MUTE") { if (row?.mute != null) commit(id, PhoneOp.MUTE, if(row!!.mute) 0.0 else 1.0) }
        private var row: PhoneRow? = null
        private var trackingPan = false
        private var panObserved: PhoneSnapshot? = null
        private var faderObserved: PhoneSnapshot? = null
        init {
            container.addView(name)
            container.addView(acceptedFader)
            container.addView(level, LinearLayout.LayoutParams(-1, 0, 1f))
            container.addView(meter)
            container.addView(panValue)
            container.addView(pan, LinearLayout.LayoutParams(-1, dp(38)))
            container.addView(mute, LinearLayout.LayoutParams(-1, dp(42)))
            level.onStart = { faderObserved = state }
            level.onFinal = { commit(id, PhoneOp.FADER, it, faderObserved); faderObserved = null }
            pan.setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar) { trackingPan = true; panObserved = state }
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {}
                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    trackingPan = false
                    commit(id, PhoneOp.PAN, (seekBar.progress - 100) / 100.0, panObserved)
                    panObserved = null
                }
            })
        }
        fun render(value: PhoneRow, ready: Boolean) {
            row = value
            name.text = value.name.ifBlank { "Kanal ${value.id}" }
            name.contentDescription = "Kanal ${name.text}"
            acceptedFader.text = String.format(Locale.ROOT, "%.1f dB", value.fader)
            level.maxDb = if(value.role == "INPUT") 10.0 else 12.0
            if(!level.tracking) level.position = value.fader
            level.isEnabled = ready && value.allows(PhoneOp.FADER) && (id to PhoneOp.FADER) !in pending
            level.invalidate()
            meter.text = if (ready && value.peakL != null) {
                if(value.stereo && value.peakR != null) String.format(Locale.ROOT, "L %.0f   R %.0f dBFS", value.peakL, value.peakR)
                else String.format(Locale.ROOT, "%.0f dBFS", value.peakL)
            } else "Meter —"
            panValue.text = "PAN  " + String.format(Locale.ROOT, "%+.2f", value.pan)
            if(!trackingPan) pan.progress = ((value.pan + 1.0) * 100).roundToInt().coerceIn(0,200)
            pan.isEnabled = ready && value.allows(PhoneOp.PAN) && (id to PhoneOp.PAN) !in pending
            mute.isEnabled = ready && value.allows(PhoneOp.MUTE) && (id to PhoneOp.MUTE) !in pending
            mute.text = if (value.mute) "MUTE ON" else "MUTE OFF"
            mute.backgroundTintList = ColorStateList.valueOf(if (value.mute) Color.rgb(255, 172, 80) else mint)
        }
    }

    private inner class VerticalFader(context: android.content.Context) : View(context) {
        var maxDb = 10.0
        var position = -60.0
        var tracking = false
            private set
        var onStart: () -> Unit = {}
        var onFinal: (Double) -> Unit = {}
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        init { contentDescription = "Fader kanal"; isFocusable = true }
        override fun onDraw(c: android.graphics.Canvas) {
            val top = dp(17).toFloat()
            val bottom = (height - dp(17)).toFloat().coerceAtLeast(top)
            val x = width * .5f
            paint.color = Color.rgb(10, 14, 18)
            c.drawRoundRect(x-dp(7), top, x+dp(7), bottom, dp(6).toFloat(),dp(6).toFloat(),paint)
            val f = ((position + 60.0)/(maxDb + 60.0)).coerceIn(0.0,1.0).toFloat()
            val y = bottom - f * (bottom-top)
            paint.color = if(isEnabled) mint else Color.DKGRAY
            c.drawRoundRect(x-dp(4),y,x+dp(4),bottom,dp(3).toFloat(),dp(3).toFloat(),paint)
            paint.shader = android.graphics.LinearGradient(0f,y-dp(12),0f,y+dp(12),
                intArrayOf(Color.rgb(248,250,251),Color.rgb(140,153,163),Color.rgb(219,225,230)),null,
                android.graphics.Shader.TileMode.CLAMP)
            c.drawRoundRect(x-dp(22),y-dp(12),x+dp(22),y+dp(12),dp(4).toFloat(),dp(4).toFloat(),paint)
            paint.shader = null
        }
        override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
            if(!isEnabled || height <= dp(34)) { tracking = false; return false }
            when(e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { tracking = true; onStart(); parent.requestDisallowInterceptTouchEvent(true) }
                android.view.MotionEvent.ACTION_CANCEL -> { tracking = false; parent.requestDisallowInterceptTouchEvent(false); showRows(state); return true }
                android.view.MotionEvent.ACTION_MOVE, android.view.MotionEvent.ACTION_UP -> if(!tracking) return false
                else -> return false
            }
            val f = ((height - dp(17) - e.y)/(height-dp(34))).coerceIn(0f,1f)
            position = ((f*(maxDb+60.0)-60.0)*10.0).roundToInt()/10.0
            invalidate()
            if(e.actionMasked == android.view.MotionEvent.ACTION_UP) {
                tracking = false; parent.requestDisallowInterceptTouchEvent(false); performClick(); onFinal(position)
            }
            return true
        }
        override fun performClick(): Boolean { super.performClick(); return true }
    }

    override fun onStop() {
        // Scanner launches only while disconnected. Leaving an active controller
        // revokes it; no background, hidden or automatically reconnecting control.
        if(client != null) disconnect("Sesi dihentikan. Pindai QR baru.")
        super.onStop()
    }
    override fun onDestroy() {
        destroyed = true; ++generation; client?.stop(); client = null; super.onDestroy()
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()
    private fun label(s: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size.toFloat(); setTextColor(color); gravity = Gravity.CENTER_VERTICAL
        if(bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(4),0,dp(4))
    }
    private fun box(color: Int) = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(color, graphite)).apply { cornerRadius = dp(8).toFloat() }
    private fun button(s: String, callback: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; setTextColor(Color.rgb(14,22,26)); backgroundTintList = ColorStateList.valueOf(mint)
        setOnClickListener { callback() }
    }
}
