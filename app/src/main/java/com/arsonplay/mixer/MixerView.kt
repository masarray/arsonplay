package com.arsonplay.mixer

import android.app.AlertDialog
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.sign
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import java.util.concurrent.Executors
import kotlin.math.roundToInt

internal class MixerView(private val host: MainActivity, private val state: MixerState) : View(host) {
    private val art = Hardware(host)
    private val graph = DspGraph(art, state)
    private val emptyMeter = StereoMeter()
    private val meters = Array(state.channels.size + 1) { StereoMeter() }
    private val peak = FloatArray(meters.size * 2)
    private val sendMeters = Array(8) { StereoMeter() }
    private val sendPeak = FloatArray(16)
    private val mainDynamics = FloatArray(2)
    private val limiterControls = listOf(Control("CEILING", -24f, 0f, -1f, "amber_gold", "dB", .18f),
        Control("RELEASE", 10f, 1000f, 120f, "teal_cyan", "ms", .54f))
    private var canvasWidth = 873f
    private var scale = 1f
    private var originX = 0f
    private var originY = 0f
    private val safe = IntArray(4)
    private var collecting = true
    private var pointer = -1
    private var held: Hit? = null
    private val secondaryFaders = android.util.SparseArray<Hit>()
    private var downX = 0f
    private var downY = 0f
    private var parentPage = Page.EDIT
    private var sonKuParent = Page.PLAYER
    private var showEqControls = false
    private var browserSelected = true
    private var focusBrowser = false
    private val analysisResult = FloatArray(96)
    private val plotCurve = Path()
    private val plotArea = Path()
    private val auxSpectrum = FloatArray(96)
    private var auxSpectrumReady = false
    private var analysisBusy = false
    private var disposed = false
    private var analysisTarget = -1
    private var analysisToken = 0
    private var analysisTime = 0L
    private var analysisRate = 0
    private var channelGr = 0f

    private fun setAnalysisTarget(target: Int, rate: Int = 0) {
        if (analysisTarget == target && analysisRate == rate) return
        analysisTarget = target
        analysisRate = rate
        // UI-thread only, process-wide generation; never reuse a prior Activity's token.
        analysisSequence = (analysisSequence + 256) and 0x7fffff00
        analysisToken = analysisSequence or (target + 1)
        NativeAudio.setRtaTarget(analysisToken)
        graph.clearSpectrum()
        auxSpectrumReady = false
    }

    private fun pollAnalysis(time: Long) {
        val target = when {
            !host.metersLive -> -1
            state.page == Page.AUX_EQ -> state.channels.size + 1 + state.auxBus
            state.page == Page.EQ && state.channel.rta -> if (state.editingMain) state.channels.size else state.selected
            else -> -1
        }
        setAnalysisTarget(target, if (target >= 0) NativeAudio.renderRate() else 0)
        if (target < 0 || analysisBusy || disposed || time - analysisTime < 100L) return
        analysisTime = time
        val token = analysisToken
        val rate = analysisRate
        analysisBusy = true
        analysisWorker.execute {
            val ready = NativeAudio.readRta(token, analysisResult)
            // Main looper, not a detached View's deferred post queue.
            analysisHandler.post {
                if (!disposed && frames && token == analysisToken &&
                    rate == NativeAudio.renderRate() && ready) {
                    if (state.page == Page.AUX_EQ) {
                        analysisResult.copyInto(auxSpectrum)
                        auxSpectrumReady = true
                    } else graph.setSpectrum(analysisResult)
                    invalidate()
                }
                analysisBusy = false
            }
        }
    }

    fun dispose() {
        stopFrames()
        disposed = true
    }
    private var browserLayoutPending = false
    private val browserLayout = Runnable {
        browserLayoutPending = false
        val bounds = if (state.page == Page.PLAYER && browserSelected && width > 0 && height > 0) {
            val bounds = playerLayout().browserBounds(originX, scale, width, height, safe)
            if (bounds.right > bounds.left && bounds.bottom > bounds.top)
                Rect(bounds.left, bounds.top, bounds.right, bounds.bottom) else null
        } else null
        host.placeBrowser(bounds)
    }
    private var now = 0L
    private var frames = false
    private var faultCheck = 0L
    private var meterMode = -1
    private val hits = mutableListOf<Hit>()
    private val frame = object : Runnable {
        override fun run() {
            if (!frames) return
            val time = SystemClock.uptimeMillis()
            val active = host.metersLive
            pollAnalysis(time)
            val meterPage = state.page in meterPages
            val newMode = currentMeterMode()
            if (meterPage && (active || meterMode != newMode)) {
                updateMeters()
                invalidate()
            } else if (state.page == Page.SONKU) {
                invalidate()
            } else if (state.page in graphPages) {
                val rateChanged = graph.setRate(if (active) NativeAudio.renderRate() else 48000)
                if (state.page != Page.EQ) {
                    now = time
                    if (state.page == Page.GATE) graph.sampleGate(active)
                    if (active) {
                        NativeAudio.readMainDynamics(mainDynamics)
                        channelGr = NativeAudio.channelReduction(state.selected)
                    } else { mainDynamics[0] = 0f; mainDynamics[1] = 1f; channelGr = 0f }
                    if (state.page == Page.COMP) graph.sampleReduction(active, if (state.editingMain) mainDynamics[0] else channelGr)
                    if (active || meterMode != newMode || rateChanged) invalidate()
                } else if (rateChanged || meterMode != newMode) invalidate()
                meterMode = newMode
            }
            if (host.needsFaultPolling && time - faultCheck >= 500L) {
                faultCheck = time
                host.checkFault()
            }
            postDelayed(this, if (active) 50 else 250)
        }
    }

    private data class Hit(val bounds: RectF, val click: (() -> Unit)? = null,
        val drag: ((Float, Float) -> Unit)? = null, val fader: Boolean = false, val begin: (() -> Unit)? = null)

    fun startFrames() {
        if (frames) return
        frames = true
        post(frame)
        scheduleBrowserLayout()
    }

    fun stopFrames() {
        frames = false
        removeCallbacks(frame)
        removeCallbacks(browserLayout)
        browserLayoutPending = false
        setAnalysisTarget(-1)
    }

    fun setSafeArea(left: Int, top: Int, right: Int, bottom: Int) {
        safe[0] = left
        safe[1] = top
        safe[2] = right
        safe[3] = bottom
        geometry(width, height)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = geometry(w, h)

    private fun geometry(width: Int, height: Int) {
        val w = (width - safe[0] - safe[2]).coerceAtLeast(1).toFloat()
        val h = (height - safe[1] - safe[3]).coerceAtLeast(1).toFloat()
        scale = min(h / 393f, w / 358f)
        canvasWidth = min(1600f, w / scale)
        originX = safe[0] + (w - canvasWidth * scale) * .5f
        originY = safe[1] + (h - 393f * scale) * .5f
        refresh()
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(0xff080b0c.toInt())
        c.save()
        c.translate(originX, originY)
        c.scale(scale, scale)
        c.clipRect(0f, 0f, canvasWidth, 393f)
        if (collecting) hits.clear()
        art.background(c, canvasWidth)
        when (state.page) {
            Page.MIX, Page.GAIN, Page.AUX, Page.FX -> drawMixer(c)
            Page.EDIT -> drawEdit(c)
            Page.CHANNEL_AUX, Page.CHANNEL_FX -> drawChannelSends(c)
            Page.FX_EDIT -> drawFxEdit(c)
            Page.EQ, Page.COMP, Page.GATE -> drawDsp(c)
            Page.LIMITER -> drawLimiter(c)
            Page.ENHANCER -> drawEnhancer(c)
            Page.METERS -> drawMeters(c)
            Page.PLAYER -> drawPlayer(c)
            Page.SONKU -> drawBrowserSonKu(c)
            Page.IO -> drawIo(c)
            Page.SESSION -> drawSession(c)
            Page.MONITOR -> drawMonitor(c)
            Page.AUX_EQ -> drawAuxEq(c)
        }
        collecting = false
        c.restore()
    }

    private fun scheduleBrowserLayout() {
        if (browserLayoutPending) return
        browserLayoutPending = true
        postOnAnimation(browserLayout)
    }

    fun refresh() {
        collecting = true
        scheduleBrowserLayout()
        postInvalidateOnAnimation()
    }

    private val delayTempo = DelayTempo()
    private var fxEditorBack = Page.FX

    private fun openFxEditor(bus: Int, from: Page) {
        state.fxBus = bus
        fxEditorBack = from
        show(Page.FX_EDIT)
    }

    private fun show(page: Page) {
        delayTempo.reset()
        if (page in graphPages || page == Page.ENHANCER) parentPage = Page.EDIT
        if (page !in setOf(Page.EDIT, Page.EQ, Page.COMP, Page.LIMITER, Page.ENHANCER)) state.editingMain = false
        showEqControls = false
        if (page == Page.EQ) graph.selectEqHandle(state.band)
        if (page == Page.CHANNEL_AUX || page == Page.CHANNEL_FX) {
            if (state.page != page) sendEditorBack = if (state.page in sendPages) state.page else Page.EDIT
        }
        state.page = page
        setAnalysisTarget(-1)
        graph.resetHistory()
        state.changed(false)
        graph.dirty()
        updateMeters()
        refresh()
    }

    private var sendEditorBack = Page.EDIT

    fun back() = show(when (state.page) {
        Page.CHANNEL_AUX, Page.CHANNEL_FX -> sendEditorBack
        Page.FX_EDIT -> fxEditorBack
        Page.SONKU -> sonKuParent
        Page.AUX_EQ -> Page.AUX
        Page.ENHANCER, in graphPages -> parentPage
        else -> Page.MIX
    })

    private fun showMain() { state.editingMain = true; show(Page.EDIT) }

    private fun click(l: Float, t: Float, w: Float, h: Float, onClick: () -> Unit) {
        if (collecting) hits += Hit(RectF(l, t, l + w, t + h), click = onClick)
    }

    private fun drag(l: Float, t: Float, w: Float, h: Float, fader: Boolean = false, onDrag: (Float, Float) -> Unit) {
        if (collecting) hits += Hit(RectF(l, t, l + w, t + h), drag = onDrag, fader = fader)
    }

    private class EqPinch(val first: Int, val second: Int, val band: Band,
        val startSpan: Float, val startQ: Float, var active: Boolean = true)

    private var eqPinch: EqPinch? = null

    private fun handleEqPinch(event: MotionEvent): Boolean {
        fun span(first: Int, second: Int) = hypot(
            event.getX(first) - event.getX(second), event.getY(first) - event.getY(second)
        ) / scale
        val gesture = eqPinch
        if (gesture != null) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> if (gesture.active && state.page == Page.EQ &&
                    state.channel.bands[state.band] === gesture.band) {
                    val first = event.findPointerIndex(gesture.first)
                    val second = event.findPointerIndex(gesture.second)
                    if (first >= 0 && second >= 0) {
                        val delta = span(first, second) - gesture.startSpan
                        val effective = gesture.startSpan + delta.sign * max(0f, abs(delta) - 3f)
                        val next = (gesture.startQ * (gesture.startSpan / effective.coerceAtLeast(8f))
                            .pow(1.5f)).coerceIn(.2f, 12f)
                        if (abs(next - gesture.band.q) >= .001f) {
                            gesture.band.q = next
                            state.channel.eqOn = true
                            graph.dirty()
                            state.changed()
                            invalidate()
                        }
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val released = event.getPointerId(event.actionIndex)
                    if (released == gesture.first || released == gesture.second) gesture.active = false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> releaseTouch()
            }
            return true
        }
        if (event.actionMasked != MotionEvent.ACTION_POINTER_DOWN || event.pointerCount != 2 ||
            state.page != Page.EQ || graph.eqHandle >= PEQ_BANDS ||
            !graph.touchBounds.contains(downX, downY)) return false
        val first = event.findPointerIndex(pointer)
        val second = event.actionIndex
        if (first < 0 || !graph.touchBounds.contains((event.getX(second) - originX) / scale,
            (event.getY(second) - originY) / scale)) return false
        val start = span(first, second)
        if (start < 12f) return false
        val band = state.channel.bands[state.band]
        eqPinch = EqPinch(pointer, event.getPointerId(second), band, start, band.q)
        graph.endTouch()
        held = null
        invalidate()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (handleEqPinch(event)) return true
        val changeIndex = event.actionIndex
        val changeId = event.getPointerId(changeIndex)
        fun x(i: Int) = (event.getX(i) - originX) / scale
        fun y(i: Int) = (event.getY(i) - originY) / scale
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointer = changeId
                downX = x(changeIndex)
                downY = y(changeIndex)
                held = hits.lastOrNull { it.bounds.contains(downX, downY) }
                val previousHandle = graph.eqHandle
                graph.beginIfHandle(downX, downY, state.page)
                if (graph.eqHandle != previousHandle) refresh()
                held?.begin?.invoke()
                held?.drag?.invoke(downX, downY)
                if (held?.click != null || state.page == Page.EQ) invalidate()
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (held?.fader == true || secondaryFaders.size() > 0) {
                val x = x(changeIndex)
                val y = y(changeIndex)
                val hit = hits.lastOrNull { it.fader && it.bounds.contains(x, y) }
                if (hit != null && hit !== held && secondaryFaders.indexOfValue(hit) < 0) {
                    secondaryFaders.put(changeId, hit)
                    hit.drag?.invoke(x, y)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val primary = event.findPointerIndex(pointer)
                if (primary >= 0) held?.drag?.invoke(x(primary), y(primary))
                for (i in 0 until secondaryFaders.size()) {
                    val index = event.findPointerIndex(secondaryFaders.keyAt(i))
                    if (index >= 0) secondaryFaders.valueAt(i).drag?.invoke(x(index), y(index))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (changeId == pointer) {
                    val hit = held
                    val x = x(changeIndex)
                    val y = y(changeIndex)
                    pointer = -1
                    held = null
                    if (event.actionMasked == MotionEvent.ACTION_UP && graph.finishTap(x, y, state.page)) refresh()
                    graph.endTouch()
                    if (hit?.click != null && hit.bounds.contains(x, y)) {
                        hit.click.invoke()
                        performClick()
                    } else if (hit == null && state.page in deckPages &&
                        kotlin.math.abs(x - downX) > 60f && kotlin.math.abs(y - downY) < 60f) {
                        changeBank(if (x > downX) -1 else 1, bankCapacity(state.page in sendPages))
                    }
                }
                secondaryFaders.remove(changeId)
                if (event.actionMasked == MotionEvent.ACTION_UP) releaseTouch()
            }
            MotionEvent.ACTION_CANCEL -> releaseTouch()
        }
        return true
    }

    private fun releaseTouch() {
        eqPinch = null
        graph.endTouch()
        pointer = -1
        held = null
        secondaryFaders.clear()
        invalidate()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun key(c: Canvas, name: String, x: Float, y: Float, w: Float, h: Float,
        active: Boolean = false, style: String = "standard", action: () -> Unit) {
        val pressed = held?.let { it.click != null && it.bounds.contains(x + w / 2f, y + h / 2f) } == true
        val accent = when (name) {
            "PEQ", "ROUTING", "IO", "AUX", "AUX SENDS" -> Tone.TEAL.color
            "COMP", "GAIN", "GATE" -> Tone.GOLD.color
            "FX", "FX SENDS", "FX EDIT", "8D SONKU" -> Tone.PURPLE.color
            "LIM", "LIMITER", "RESET", "BYPASS" -> Tone.COPPER.color
            "BACK", "MENU", "PLAYER", "PLAY" -> Tone.BLUE.color
            else -> Tone.GREEN.color
        }
        art.key(c, name, x, y, w, h, active || pressed, style, accent)
        click(x, y, w, h, action)
    }

    private fun mixerHeader(c: Canvas, count: Int) {
        val wide = canvasWidth >= 690f
        val brand = if (wide) 124f else 81f
        art.image(c, "hardware-v3/arsonplay-wordmark.png", 8f, 1f, brand - 20f, 26f)
        art.text(c, signalStatus(), 9f, 33f, if (wide) 8f else 6.3f, DIM, Paint.Align.LEFT)
        click(4f, 0f, brand - 8f, 26f) { show(Page.IO) }
        click(4f, 26f, brand - 8f, 16f) {
            if (host.inputArmed) show(Page.IO) else host.toggleInput()
        }
        val step = (canvasWidth - brand - if (wide) 42f else 22f) / 11f
        val w = min(60f, step - if (wide) 4f else 2f)
        var x = brand + 2f
        fun command(label: String, selected: Boolean = false, action: () -> Unit) {
            val pressed = held?.bounds?.contains(x + w / 2f, 20f) == true
            art.commandKey(c, label, x, w, selected, pressed)
            click(x, 2f, w, 37f, action)
            x += step
        }
        fun button(label: String, page: Page) {
            val mode = when {
                state.page != page -> label
                page == Page.AUX -> "AUX ${state.auxBus + 1}"
                page == Page.FX -> "FX ${state.fxBus + 1}"
                else -> label
            }
            command(mode, state.page == page) { show(page) }
        }
        button("MIX", Page.MIX)
        button("GAIN", Page.GAIN)
        button("AUX", Page.AUX)
        button("FX", Page.FX)
        button(if (wide) "METERS" else "MTR", Page.METERS)
        button(if (wide) "BROWSER" else "WEB", Page.PLAYER)
        command("❮") { changeBank(-1, count) }
        command("❯") { changeBank(1, count) }
        val bankTag = if (wide) 40f else 20f
        art.text(c, "${state.bank + 1}–${min(state.bank + count, deck().size)}", x + bankTag * .45f, 23f, if (wide) 10f else 7f, LABEL)
        x += bankTag
        button("I/O", Page.IO)
        button("EDIT", Page.EDIT)
        command("MENU") { liveMenu() }
    }

    private fun editorHeader(c: Canvas, title: String, detail: String) {
        key(c, "MIX", 5f, 2f, 60f, 37f) { show(Page.MIX) }
        art.text(c, title, 86f, 22f, if (canvasWidth < 450) 12f else 15f, INK, Paint.Align.LEFT, 600)
        if (canvasWidth >= 510f) art.text(c, detail.take(32), canvasWidth - 99, 22f, 12f, if (state.editingMain) Tone.COPPER.color else CYAN, Paint.Align.RIGHT, 600)
        val backX = canvasWidth - 65f
        val pressed = held?.bounds?.contains(backX + 30f, 20f) == true
        art.key(c, "", backX, 2f, 60f, 37f, pressed, accent = Tone.BLUE.color)
        c.save()
        c.translate(backX + 30f, 20f)
        c.scale(.72f, .72f)
        art.paint.color = if (pressed) INK else 0xff212729.toInt()
        c.drawPath(backArrow, art.paint)
        c.restore()
        click(backX, 2f, 60f, 37f) { back() }
    }

    private val backArrow = Path().apply {
        moveTo(-12f, 0f); lineTo(-1f, -8f); lineTo(-1f, -3.5f)
        cubicTo(8f, -3f, 12f, .5f, 13f, 7.5f)
        cubicTo(9f, 4.5f, 5f, 2.5f, -1f, 3.5f)
        lineTo(-1f, 8f); close()
    }

    private fun signalStatus(): String = when {
        host.metersLive && state.page == Page.GAIN -> "LIVE · PRE-FADER"
        host.monitoring -> "LIVE MONITOR"
        host.capturing && host.mediaOutput -> "LIVE INPUT + FILE"
        host.mediaOutput -> "LIVE FILE"
        host.capturing -> "LIVE INPUT"
        else -> "READY · ANDROID MEDIA"
    }

    private var visibleMask = -1
    private var visibleDeck: List<Int> = state.channels.indices.toList()

    private fun deck(): List<Int> {
        val mask = state.viewGroups.getOrElse(state.viewGroup) { 0 }
        if (mask != visibleMask) { visibleMask = mask; visibleDeck = state.visibleIndices() }
        return visibleDeck
    }

    private fun bankCapacity(withBus: Boolean) =
        visibleChannels(canvasWidth, if (withBus) sendWidth() else 0f, deck().size)

    private fun sendWidth() = if (canvasWidth < 465f) 91f else 145f

    private fun changeBank(direction: Int, count: Int) {
        if (count <= 0) return
        state.bank = (state.bank + direction * count).coerceIn(0, deck().size - count)
        state.selected = deck()[state.bank]
        state.changed(false)
        refresh()
    }

    private fun drawMixer(c: Canvas) {
        val page = state.page
        val send = page in sendPages
        val aux = page == Page.AUX
        val count = bankCapacity(send)
        val bank = state.bank.coerceIn(0, deck().size - count)
        if (bank != state.bank) {
            state.bank = bank
            state.changed(false)
        }
        mixerHeader(c, count)
        val deckWidth = canvasWidth - if (send) sendWidth() else 0f
        val inner = if (send) 2f else 5f
        val stripWidth = mixerStripWidth(deckWidth - if (send) 1f else 0f, inner, count)
        val step = stripWidth + MIXER_STRIP_GAP
        val masterX = inner + count * step
        val bus = if (aux) state.auxBus else state.fxBus
        for (column in 0 until count) {
            val index = deck()[bank + column]
            val channel = state.channels[index]
            val x = inner + column * step
            val value = when (page) {
                Page.GAIN -> channel.trim
                Page.AUX -> channel.aux[bus]
                Page.FX -> channel.fx[bus]
                else -> channel.level
            }
            val write: (Float) -> Unit = { v ->
                when (page) {
                    Page.GAIN -> channel.trim = v
                    Page.AUX -> channel.aux[bus] = v
                    Page.FX -> channel.fx[bus] = v
                    else -> channel.level = v
                }
                state.changed()
                invalidate()
            }
            val sendIndex = bus + if (aux) 0 else 4
            val sendTap = if (send) (if ((if (aux) state.auxPre else state.fxPre)[bus]) "PRE" else "POST") else null
            strip(c, x, channel, value, meters[index], page == Page.GAIN, width = stripWidth, set = write,
                source = if (send) "${if (aux) "AUX" else "FX"} ${bus + 1} · $sendTap" else sourceLabel(channel),
                tone = if (aux) Tone.TEAL else if (send) Tone.PURPLE else channel.tone,
                showSolo = !send, keys = !send, muteLit = if (send) channel.sendMute[sendIndex]
                    else channel.mute || (state.effectiveMuteMask() and (1 shl index)) != 0,
                muteAction = if (send) ({ toggleSendMute(channel, sendIndex) }) else null) {
                state.selected = index
                state.editingMain = false
                show(if (send) channelSendPage(aux) else Page.EDIT)
            }
        }
        val x = masterX
        if (send) {
            val levels = if (aux) state.auxBuses else state.fxBuses
            val busIndex = bus + if (aux) 0 else 4
            strip(c, x, state.main, levels[bus], sendMeters[busIndex], false,
                if (aux) "AUX ${bus + 1}" else "FX ${bus + 1}", if (aux) "AUX MASTER" else "FX RETURN",
                if (aux) Tone.TEAL else Tone.PURPLE, keys = false, width = stripWidth,
                muteLit = state.busMute[busIndex] || !aux && state.muteFx, muteAction = { toggleBusMute(busIndex) },
                set = { v -> levels[bus] = v; state.changed(); invalidate() }) {
                if (aux) show(Page.AUX_EQ) else openFxEditor(bus, Page.FX)
            }
            val width = min(106f, sendWidth() - 12f)
            val kx = deckWidth + (sendWidth() - width) * .5f
            for (i in 0..3) {
                val select = {
                    if (aux) state.auxBus = i else state.fxBus = i
                    state.changed(false)
                    refresh()
                }
                if (aux) key(c, auxNames[i], kx, 51f + i * 55f, width, 42f, bus == i, "wide", select)
                else fxLink(c, fxNames[i], kx, 51f + i * 55f, width, 42f, bus == i, select)
            }
            val pre = (if (aux) state.auxPre else state.fxPre)[bus]
            val positionLabel = if (pre) "PRE FADER" else "POST FADER"
            if (aux) {
                key(c, positionLabel, kx, 271f, width, 42f, style = "wide") { sendPosition(true, bus) }
                key(c, "SEND EDIT", kx, 326f, width, 42f, style = "wide") { show(Page.CHANNEL_AUX) }
            } else {
                fxLink(c, positionLabel, kx, 271f, width, 42f) { sendPosition(false, bus) }
                fxLink(c, "FX EDIT  ›", kx, 326f, width, 42f, active = true) { openFxEditor(bus, Page.FX) }
            }
        } else {
            strip(c, x, state.main, state.main.level, meters.last(), false, width = stripWidth, set = { v ->
                state.main.level = v
                state.changed()
                invalidate()
            }) { showMain() }
        }
    }

    private fun sendPosition(aux: Boolean, bus: Int) {
        val pre = if (aux) state.auxPre else state.fxPre
        AlertDialog.Builder(host).setTitle(if (aux) auxNames[bus] else fxNames[bus])
            .setSingleChoiceItems(arrayOf("Pre-fader", "Post-fader"), if (pre[bus]) 0 else 1) { dialog, index ->
                pre[bus] = index == 0
                state.changed()
                invalidate()
                dialog.dismiss()
            }.show()
    }

    private fun channelSendPage(aux: Boolean) = if (aux) Page.CHANNEL_AUX else Page.CHANNEL_FX

    private fun toggleSendMute(channel: Channel, index: Int) {
        channel.sendMute[index] = !channel.sendMute[index]
        state.changed()
        invalidate()
    }

    private fun toggleBusMute(index: Int) {
        state.busMute[index] = !state.busMute[index]
        state.changed()
        invalidate()
    }

    private fun drawChannelSends(c: Canvas) {
        val channel = state.channel
        val aux = state.page == Page.CHANNEL_AUX
        val names = if (aux) auxNames else fxNames
        val levels = if (aux) channel.aux else channel.fx
        val pre = if (aux) state.auxPre else state.fxPre
        val offset = if (aux) 0 else 4
        editorHeader(c, "${state.page.title} / ${channel.name.take(16)}", channel.name)
        click(77f, 0f, canvasWidth - 154f, 44f) { chooseEditChannel() }
        strip(c, 0f, channel, channel.level, meters[state.selected], false,
            set = { v -> channel.level = v; state.changed(); invalidate() }) { host.rename(channel) }
        val left = 128f
        val muteX = canvasWidth - 61f
        val sliderX = left + if (canvasWidth < 500f) 54f else 96f
        val sliderWidth = muteX - sliderX - 8f
        for (bus in names.indices) {
            val y = 62f + 70f * bus
            val sendIndex = bus + offset
            if (aux) {
                art.text(c, names[bus], left, y + 17f, if (canvasWidth < 500f) 8f else 11f, INK, Paint.Align.LEFT)
                art.text(c, if (pre[bus]) "PRE" else "POST", left, y + 34f, 8f, LABEL, Paint.Align.LEFT)
            } else {
                val button = sliderX - left - 4f
                fxLink(c, fxShortNames[bus] + if (button >= 70f) "  ›" else "", left, y + 2f, button, 42f, active = true) {
                    openFxEditor(bus, Page.CHANNEL_FX)
                }
                art.text(c, if (pre[bus]) "PRE" else "POST", left + button * .5f, y + 56f, 8f, LABEL)
            }
            horizontal(c, "SEND", sliderX, y, sliderWidth, 1f - FaderLaw.position(levels[bus], false),
                0f, 1f, formatDb(levels[bus], false)) { position ->
                levels[bus] = FaderLaw.value(1f - position, false)
                state.changed()
            }
            art.image(c, "hardware-stereo/mute-${if (channel.sendMute[sendIndex]) "on" else "off"}.png",
                muteX, y + 11f, 42f, 27.75f)
            click(muteX - 4f, y + 4f, 50f, 42f) { toggleSendMute(channel, sendIndex) }
        }
        val openSendMix = {
            val count = bankCapacity(true)
            val selectedInDeck = deck().indexOf(state.selected).coerceAtLeast(0)
            state.bank = (selectedInDeck / count * count).coerceAtMost(deck().size - count)
            show(if (aux) Page.AUX else Page.FX)
        }
        if (aux) key(c, "AUX MIX", canvasWidth - 115f, 351f, 106f, 40f, style = "wide", action = openSendMix)
        else fxLink(c, "FX MIX  ›", canvasWidth - 115f, 351f, 106f, 40f, active = true, action = openSendMix)
    }

    private fun fxLink(c: Canvas, name: String, x: Float, y: Float, width: Float, height: Float,
        active: Boolean = false, action: () -> Unit) {
        if (active) {
            art.rect(c, x + 3f, y + height - 7f, x + width - 3f, y + height - 5f, CYAN)
        }
        art.caption(c, name, x + width * .5f, y + height * .5f, if (width < 58f) 8.5f else 10.5f,
            if (active) CYAN else INK, width - 8f)
        click(x, y, width, height, action)
    }

    private fun drawFxEdit(c: Canvas) {
        val bus = state.fxBus
        val index = bus + 4
        val pong = bus == PONG_BUS
        val layout = FxPhoneLayout.resolve(canvasWidth)
        val left = layout.left
        val width = layout.width
        editorHeader(c, "FX EDIT / ${if (pong) "PING PONG" else fxShortNames[bus]}", "GLOBAL PARAMETERS")
        strip(c, 0f, state.main, state.fxBuses[bus], sendMeters[index], false, "FX ${bus + 1}", "FX RETURN",
            Tone.PURPLE, keys = false, width = layout.returnWidth, showSolo = false, muteLit = state.busMute[index] || state.muteFx,
            muteAction = { toggleBusMute(index) },
            set = { v -> state.fxBuses[bus] = v; state.changed(); invalidate() }) { back() }
        art.fxPanel(c, left, layout.right)
        for (i in fxShortNames.indices) {
            fxLink(c, fxShortNames[i], left + i * layout.tabWidth, 46f, layout.tabWidth, 45f, i == bus) {
                state.fxBus = i
                delayTempo.reset()
                state.changed(false)
                refresh()
            }
        }

        val columns = if (bus == 0) 3 else 2
        val centerY = if (pong) 226f else 217f
        val radius = min(if (columns == 2) 56f else 49f, layout.bankWidth / columns * .37f)
        if (pong) drawPongTempo(c, layout.bankLeft, layout.bankWidth)
        else if (canvasWidth < 510f) art.text(c, "GLOBAL PARAMETERS", left + width / 2f, 108f, 9f, LABEL)

        fxParameter(c, if (bus == 0) "PRE-DELAY" else if (bus == 3) "BASE TIME" else "TIME",
            layout.parameterX(0, columns), centerY, radius, { state.fxTime[bus] },
            fxTimeMin[bus], fxTimeMax[bus], FxValueUnit.TIME) {
            if (pong) delayTempo.reset()
            state.fxTime[bus] = it
        }
        val shapeLabel = when (bus) { 0 -> "DECAY"; 3 -> "DEPTH"; else -> "FEEDBACK" }
        val shapeUnit = when (bus) {
            0 -> FxValueUnit.DECAY
            3 -> FxValueUnit.DEPTH
            else -> FxValueUnit.PERCENT
        }
        fxParameter(c, shapeLabel, layout.parameterX(1, columns), centerY, radius, { state.fxShape[bus] },
            0f, fxShapeMax[bus], shapeUnit) { state.fxShape[bus] = it }
        if (bus == 0) {
            fxParameter(c, "DAMPING", layout.parameterX(2, columns), centerY, radius, { state.reverbDamping },
                0f, 1f, FxValueUnit.PERCENT) { state.reverbDamping = it }
        }

        val utilityWidth = min(116f, width / 2f)
        fxLink(c, "PRESETS  ⌄", left + 4f, 363f, utilityWidth, 30f) { chooseFxPreset(bus) }
        fxLink(c, "RESET", layout.right - utilityWidth - 4f, 363f, utilityWidth, 30f) { applyFxPreset(bus, null) }
    }

    private fun fxParameter(c: Canvas, label: String, x: Float, y: Float, radius: Float,
        read: () -> Float, low: Float, high: Float, unit: FxValueUnit,
        labelY: Float = y - 70f, valueY: Float = 314f, accent: Int = CYAN, illuminated: Boolean = false,
        set: (Float) -> Unit) {
        val value = read()
        art.text(c, label, x, labelY, 10f, LABEL, weight = 600)
        val fraction = ((value - low) / (high - low)).coerceIn(0f, 1f)
        if (illuminated) art.enhancerGoldKnob(c, x, y, radius, fraction, state.enhancerOn)
        else art.fxKnob(c, x, y, radius, fraction, accent)
        val readoutWidth = min(82f, radius * 1.95f)
        art.fxReadout(c, x, valueY, readoutWidth, unit.text(value))
        click(x - readoutWidth / 2f, valueY - if (illuminated) 14f else 22f, readoutWidth, if (illuminated) 36f else 44f) {
            editFxValue(label, unit, read(), low, high) { next ->
                if (next != read()) {
                    set(next)
                    state.changed()
                    refresh()
                }
            }
        }
        if (collecting) {
            val target = max(24f, radius * 1.12f)
            var anchor = value
            hits += Hit(RectF(x - target, y - target, x + target, y + target), begin = { anchor = read() },
                drag = { _, currentY ->
                    val next = (anchor + (downY - currentY) / 144f * (high - low)).coerceIn(low, high)
                    if (next != read()) {
                        set(next)
                        state.changed()
                        invalidate()
                    }
                })
        }
    }

    private data class FxPreset(val name: String, val time: Float, val shape: Float, val damping: Float = .55f,
        val division: DelayDivision = DelayDivision.EIGHTH)

    private fun chooseFxPreset(bus: Int) {
        val presets = fxPresets[bus]
        AlertDialog.Builder(host).setTitle("${fxShortNames[bus]} presets")
            .setItems(presets.map { it.name }.toTypedArray()) { _, i -> applyFxPreset(bus, presets[i]) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun applyFxPreset(bus: Int, preset: FxPreset?) {
        if (bus == PONG_BUS) {
            delayTempo.reset()
            state.pongDivision = preset?.division ?: DelayDivision.EIGHTH
        }
        if (bus == 0) state.reverbDamping = preset?.damping ?: .55f
        state.fxTime[bus] = preset?.time ?: fxTimeDefault[bus]
        state.fxShape[bus] = preset?.shape ?: fxShapeDefault[bus]
        state.changed()
        refresh()
    }

    private fun drawPongTempo(c: Canvas, x: Float, width: Float) {
        val button = min(106f, width / 3f)
        val left = x + (width - 3f * button) * .5f
        val bpm = (60000f / state.pongDivision.beatMs(state.fxTime[PONG_BUS])).roundToInt()
        fxLink(c, "TAP", left, 94f, button, 43f, active = true) {
            delayTempo.tap(SystemClock.uptimeMillis())?.let(::setPongBeat)
        }
        fxLink(c, if (bpm in 40..240) "$bpm BPM" else "SET BPM", left + button, 94f, button, 43f) {
            editPongTempo(bpm)
        }
        fxLink(c, "DIV ${state.pongDivision.label}  ⌄", left + 2f * button, 94f, button, 43f) {
            val choices = DelayDivision.entries
            AlertDialog.Builder(host).setTitle("Delay subdivision")
                .setSingleChoiceItems(choices.map { it.label }.toTypedArray(), state.pongDivision.ordinal) { dialog, index ->
                    val beat = state.pongDivision.beatMs(state.fxTime[PONG_BUS])
                    delayTempo.reset()
                    state.pongDivision = choices[index]
                    setPongBeat(beat)
                    dialog.dismiss()
                }.show()
        }
    }

    private fun setPongBeat(beatMs: Float) {
        state.fxTime[PONG_BUS] = state.pongDivision.delayMs(beatMs)
        state.changed()
        refresh()
    }

    private fun editPongTempo(bpm: Int) {
        editFxValue("Delay tempo", FxValueUnit.BPM, bpm.coerceIn(40, 240).toFloat(), 40f, 240f) { next ->
            delayTempo.reset()
            setPongBeat(60000f / next)
        }
    }

    private fun editFxValue(label: String, unit: FxValueUnit, value: Float, low: Float, high: Float,
        applyValue: (Float) -> Unit) {
        val useDecimalComma = java.text.DecimalFormatSymbols.getInstance().decimalSeparator == ','
        val initial = unit.number(value)
        val input = android.widget.EditText(host).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                (if (unit.decimals == 0) 0 else android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL) or
                (if (low < 0f) android.text.InputType.TYPE_NUMBER_FLAG_SIGNED else 0)
            isSingleLine = true
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            setText(if (useDecimalComma) initial.replace('.', ',') else initial)
        }
        val range = "${unit.number(low)}–${unit.number(high)} ${unit.symbol}"
        val dialog = AlertDialog.Builder(host).setTitle(label).setMessage(range)
            .setView(input).setNegativeButton("Cancel", null).setPositiveButton("Apply", null).create()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
        val apply = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        apply.setOnClickListener {
            val next = unit.parse(input.text.toString(), low, high)
            if (next == null) {
                input.error = "Enter $range"
            } else {
                applyValue(next)
                dialog.dismiss()
            }
        }
        input.setOnEditorActionListener { _, action, _ ->
            if (action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                apply.performClick()
                true
            } else false
        }
        input.requestFocus()
        input.selectAll()
    }

    private fun strip(c: Canvas, x: Float, channel: Channel, value: Float, meter: StereoMeter, trim: Boolean,
        label: String = channel.name, source: String = sourceLabel(channel), tone: Tone = channel.tone,
        keys: Boolean = true, width: Float = 116f, readout: String? = null,
        position: Float? = null, onPosition: ((Float) -> Unit)? = null, faderEnabled: Boolean = true,
        muteLit: Boolean = channel.mute, muteAction: (() -> Unit)? = null, showSolo: Boolean = true,
        set: (Float) -> Unit, edit: () -> Unit) {
        val sx = width / 116f
        c.save()
        c.translate(x, 44f)
        c.scale(sx, 1f)
        art.strip(c)
        art.rounded(c, 2f, 2f, 113f, 5f, 1f, tone.color)
        art.text(c, readout ?: formatDb(value, trim), 57f, 15f, 12f, weight = 700)
        art.image(c, "hardware-stereo/mute-${if ((keys || muteAction != null) && muteLit) "on" else "off"}.png", 13f, 20f, 42f, 27.75f)
        if (showSolo) art.image(c, "hardware-stereo/solo-${if (keys && channel.solo) "on" else "off"}.png", 59f, 20f, 42f, 27.75f)
        if (keys) {
            click(x + 8f * sx, 64f, 48f * sx, 29f) { channel.mute = !channel.mute; state.changed(); invalidate() }
            if (channel !== state.main) {
                click(x + 58f * sx, 64f, 48f * sx, 29f) { channel.solo = !channel.solo; state.changed(); invalidate() }
            }
        }
        if (!keys) {
            if (muteAction != null) click(x + 8f * sx, 64f, 48f * sx, 29f, muteAction)
            else art.rounded(c, 13f, 20f, 55f, 47.75f, 3f, 0x66000000)
            if (showSolo) art.rounded(c, 59f, 20f, 101f, 47.75f, 3f, 0x66000000)
        }
        meter.housing(c, art, 3f, 49f)
        val capY = 75f + 209f * (position ?: FaderLaw.position(value, trim))
        art.faderWell(c, capY)
        val scale = if (trim) FaderLaw.trimScale else FaderLaw.levelScale
        for ((mark, stop) in scale) {
            val y = 75f + 209f * stop
            val unity = mark == "0"
            val color = if (unity) INK else LABEL
            art.line(c, 95f, y, if (unity) 100f else 98f, y, color, if (unity) 1f else .65f)
            art.text(c, mark, 114.5f, y, 7.8f, color, Paint.Align.RIGHT, weight = if (unity) 700 else 600)
        }
        art.rounded(c, 69.5f, capY - 19f, 91.5f, capY + 25f, 3f, 0x88000000.toInt())
        art.image(c, "fader-colors/${tone.asset}.png", 69f, capY - 22f, 22f, 44f)
        if (faderEnabled) drag(x + 61f * sx, 90f, 55f * sx, 267f, fader = true) { _, y ->
            val pos = ((y - 119f) / 209f).coerceIn(0f, 1f)
            if (onPosition != null) onPosition(pos) else set(FaderLaw.value(pos, trim))
        }
        val selected = if (state.editingMain) channel === state.main else channel === state.channels[state.selected]
        art.channelPlate(c, tone.color, selected)
        art.text(c, label.take(18), 57f, 329f, 11f, weight = 700)
        art.text(c, source.take(23), 57f, 341.5f, 8f, LABEL)
        click(x, 359f, width, 34f, edit)
        c.restore()
    }

    private fun sourceLabel(channel: Channel) = when (channel) {
        state.main -> "STEREO BUS"
        else -> when (channel.input) {
            "UNASSIGNED" -> "ST · UNASSIGNED"
            "LOCAL MEDIA" -> if (channel === host.mediaChannel) "MEDIA · PCM" else "MEDIA · STANDBY"
            "BROWSER PCM" -> if (channel === host.browserChannel) "BROWSER · PCM" else "BROWSER · STANDBY"
            else -> channel.input
        }
    }

    private fun formatDb(value: Float, trim: Boolean): String =
        if (value <= -60 && !trim) "−∞ dB" else String.format(java.util.Locale.US, "%.1f dB", value)

    private fun drawEdit(c: Canvas) {
        if (state.editingMain) { drawMainEdit(c); return }
        val channel = state.channel
        val stripWidth = if (canvasWidth >= 590f) 116f else min(116f, canvasWidth * .21f)
        val paired = canvasWidth >= 590f
        val left = if (paired) stripWidth * 2f + 16f else stripWidth + 8f
        val rail = min(109f, canvasWidth * .23f)
        val railX = canvasWidth - rail - min(22f, canvasWidth * .024f)
        val width = railX - left - if (paired) 29f else 7f
        val title = if (canvasWidth >= 535f) "CHANNEL EDIT / ${channel.name.take(18)}" else channel.name.take(20)
        editorHeader(c, title, channel.name)
        click(77f, 0f, canvasWidth - 154f, 44f) { chooseEditChannel() }
        strip(c, 0f, channel, channel.level, meters[state.selected], false, width = stripWidth,
            set = { v -> channel.level = v; state.changed(); invalidate() }) { host.rename(channel) }
        if (paired) {
            strip(c, stripWidth + 6f, state.main, state.main.level, meters.last(), false,
                set = { v -> state.main.level = v; state.changed(); invalidate() }) { showMain() }
        }
        val rate = if (host.metersLive) NativeAudio.renderRate() else 48000
        graph.setRate(rate.takeIf { it > 0 } ?: 48000)
        graph.drawPreview(c, true, left, 49f, width)
        graph.drawPreview(c, false, left, 188f, width)
        click(left, 49f, width, 130f) { show(Page.EQ) }
        click(left, 188f, width, 130f) { show(Page.COMP) }

        val browser = channel.nativeId == host.browserChannel.nativeId
        val spacing = if (browser) 43f else 50f
        val keyHeight = if (browser) 37f else 42f
        key(c, "ROUTING", railX, 48f, rail, keyHeight, style = "wide") { host.chooseInput(channel) }
        key(c, "PEQ", railX, 48f + spacing, rail, keyHeight, channel.eqOn, "wide") { show(Page.EQ) }
        key(c, "COMP", railX, 48f + 2 * spacing, rail, keyHeight, channel.compOn, "wide") { show(Page.COMP) }
        key(c, "GATE", railX, 48f + 3 * spacing, rail, keyHeight, channel.gateOn, "wide") { show(Page.GATE) }
        key(c, "AUX SENDS", railX, 48f + 4 * spacing, rail, keyHeight, style = "wide") { show(Page.CHANNEL_AUX) }
        key(c, "FX SENDS", railX, 48f + 5 * spacing, rail, keyHeight, style = "wide") { show(Page.CHANNEL_FX) }
        if (browser) key(c, "8D SONKU", railX, 48f + 6 * spacing, rail, keyHeight, state.browserSonKuOn, "wide") {
            openBrowserSonKu(Page.EDIT)
        }

        val controlsLeft = if (width >= 330f) {
            art.image(c, "hardware-stereo/mute-${if (channel.mute) "on" else "off"}.png", left, 331f, 42f, 27.75f)
            art.image(c, "hardware-stereo/solo-${if (channel.solo) "on" else "off"}.png", left + 47f, 331f, 42f, 27.75f)
            click(left, 323f, 44f, 41f) { channel.mute = !channel.mute; state.changed(); invalidate() }
            click(left + 46f, 323f, 44f, 41f) { channel.solo = !channel.solo; state.changed(); invalidate() }
            left + 108f
        } else left
        val controlWidth = (left + width - controlsLeft) / 2f
        art.text(c, "TRIM  ${formatDb(channel.trim, true)}", controlsLeft + controlWidth * .5f, 346f,
            if (controlWidth < 85f) 8f else 11f, INK)
        click(controlsLeft, 324f, controlWidth, 40f) { editTrim(channel) }
        val pan = (channel.pan * 100f).roundToInt()
        val balance = when { pan < 0 -> "L${-pan}"; pan > 0 -> "R$pan"; else -> "C" }
        art.text(c, "PAN  $balance", controlsLeft + controlWidth * 1.5f, 337f, 10f, CYAN)
        val panCenter = controlsLeft + controlWidth * 1.5f
        val panRadius = min(52f, controlWidth * .42f)
        val panMark = panCenter + channel.pan * panRadius
        art.rounded(c, panCenter - panRadius, 352f, panCenter + panRadius, 355f, 1.5f, 0xff34444b.toInt())
        art.line(c, panCenter, 349f, panCenter, 357f, 0xff65747a.toInt())
        art.rounded(c, panMark - 2f, 349f, panMark + 2f, 358f, 1.5f, CYAN)
        drag(controlsLeft + controlWidth, 324f, controlWidth, 40f) { x, _ ->
            val panValue = ((x - panCenter) / panRadius).coerceIn(-1f, 1f)
            channel.pan = if (kotlin.math.abs(panValue) < .04f) 0f else panValue
            state.changed(); invalidate()
        }
        if (state.outputPatch == splitPfl && host.outputChannels == 4) {
            key(c, "PFL", railX, 334f, rail, 29f, state.pflChannel == state.selected) {
                state.pflChannel = if (state.pflChannel == state.selected) -1 else state.selected
                state.changed(); invalidate()
            }
        } else if (!paired) key(c, "MAIN", railX, 330f, rail, 34f) { showMain() }
        drawChannelSelector(c, left)
    }

    private fun drawChannelSelector(c: Canvas, left: Float) {
        val width = canvasWidth - left
        val count = ((width - 52f) / 65f).toInt().coerceIn(2, state.channels.size)
        val first = state.selected / count * count
        val last = min(first + count, state.channels.size)
        val previous = first > 0
        val next = last < state.channels.size
        val widthPerTab = (width - if (previous && next) 52f else if (previous || next) 26f else 0f) / count
        var x = left
        art.rect(c, left, 365f, canvasWidth, 393f, 0xff0b1013.toInt())
        fun tab(label: String, size: Float, tone: Tone, active: Boolean, index: Int) {
            art.rounded(c, x + 1f, 367f, x + size - 1f, 391f, 2f, 0xff172025.toInt())
            if (active) art.rounded(c, x + 1f, 367f, x + size - 1f, 391f, 2f, art.tint(tone.color, 45))
            art.line(c, x + 2f, 368f, x + size - 2f, 368f, art.tint(tone.color, if (active) 255 else 115), 1.4f)
            art.caption(c, label, x + size * .5f, 379.5f, if (size < 60f) 8f else 9f, if (active) INK else LABEL, size - 8f)
            click(x, 365f, size, 28f) { selectEditChannel(index) }
            x += size
        }
        if (previous) tab("‹", 26f, Tone.GRAPHITE, false, first - 1)
        for (index in first until last) {
            val channel = state.channels[index]
            tab(channel.name.take(if (widthPerTab < 60f) 7 else 10), widthPerTab, channel.tone, index == state.selected, index)
        }
        if (next) tab("›", 26f, Tone.GRAPHITE, false, last)
    }

    private fun selectEditChannel(index: Int) {
        state.selected = index
        graph.dirty()
        state.changed(false)
        refresh()
    }

    private fun chooseEditChannel() {
        AlertDialog.Builder(host).setTitle("Channel Edit")
            .setSingleChoiceItems(state.channels.map { it.name }.toTypedArray(), state.selected) { dialog, index ->
                selectEditChannel(index)
                dialog.dismiss()
            }.show()
    }

    private fun editTrim(channel: Channel) {
        AlertDialog.Builder(host).setTitle("${channel.name} · TRIM")
            .setView(android.widget.SeekBar(host).apply {
                max = 480
                progress = ((channel.trim + 24f) * 10f).roundToInt()
                contentDescription = "Input trim"
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(bar: android.widget.SeekBar) = Unit
                    override fun onStopTrackingTouch(bar: android.widget.SeekBar) = Unit
                    override fun onProgressChanged(bar: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                        if (fromUser) {
                            channel.trim = progress / 10f - 24f
                            state.changed()
                            invalidate()
                        }
                    }
                })
            }).setPositiveButton("Done", null).show()
    }

    private fun horizontal(c: Canvas, label: String, x: Float, y: Float, width: Float, value: Float,
        min: Float, max: Float, display: String, hardwareSlider: Boolean = false, set: (Float) -> Unit) {
        val labelSize = if (width < 90f) 7f else 10f
        art.text(c, "$label  $display", x + width * .5f, y + 7f, labelSize, LABEL)
        val start = x + 9f
        val end = x + width - 9f
        val center = start + (end - start) * ((value - min) / (max - min)).coerceIn(0f, 1f)
        art.rounded(c, start, y + 23f, end, y + 29f, 3f, 0xff070b0d.toInt())
        if (hardwareSlider) {
            art.line(c, start, y + 26f, center, y + 26f, 0xff80e5ef.toInt(), 2f)
            art.image(c, "mixer/pan-slider.png", center - 5.4f, y + 14f, 10.8f, 24f)
        } else art.image(c, "dsp-thumbs/teal_cyan.png", center - 10, y + 17, 20f, 17f)
        val adjust: (Float) -> Unit = { px ->
            set(min + ((px - start) / (end - start)).coerceIn(0f, 1f) * (max - min))
            graph.dirty()
            invalidate()
        }
        if (!hardwareSlider) drag(x, y + 13f, width, 31f) { px, _ -> adjust(px) }
        else if (collecting) {
            var grabOffset = 0f
            var grabbed = false
            hits += Hit(RectF(x, y + 13f, x + width, y + 44f), begin = {
                grabbed = abs(downX - center) <= 10f
                grabOffset = if (grabbed) center - downX else 0f
            }, drag = { px, _ ->
                if (!grabbed || px != downX) {
                    adjust(px + grabOffset)
                    grabbed = false
                }
            })
        }
    }

    private fun drawDsp(c: Canvas) {
        val page = state.page
        editorHeader(c, page.title, state.channel.name)
        if (page == Page.EQ) art.eqFaceplate(c, canvasWidth)
        graph.draw(c, canvasWidth, page, host.metersLive, if (state.editingMain) mainDynamics[0] else channelGr)
        val area = graph.touchBounds
        drag(area.left, area.top, area.width(), area.height()) { x, y ->
            if (graph.move(x, y, page)) {
                state.changed()
                invalidate()
            }
        }
        if (page == Page.EQ) {
            val pane = graph.panel
            val channel = state.channel
            val band = channel.bands[state.band]
            val x = pane.left
            val w = pane.width()
            fun eqKey(label: String, row: Int, active: Boolean = false, action: () -> Unit) =
                key(c, label, x, 49f + 42f * row, w, 38f, active, "wide", action)
            fun updateEq() { state.changed(); graph.dirty(); invalidate() }
            eqKey("RESET", 0) {
                defaultBands().forEachIndexed { i, new ->
                    channel.bands[i].hz = new.hz
                    channel.bands[i].db = 0f
                    channel.bands[i].q = new.q
                }
                channel.highPass = 0f
                channel.lowPass = 0f
                channel.deEsser = false
                channel.deEsserFrequency = DS_DEFAULT_HZ
                channel.deEsserThreshold = -26f
                channel.deEsserDepth = 8f
                graph.selectEqHandle(0)
                state.band = 0
                updateEq()
            }
            eqKey("EQ BYPASS", 1, !channel.eqOn) { channel.eqOn = !channel.eqOn; updateEq() }
            eqKey("PRESETS", 2) { eqPresets(channel) }
            eqKey("RTA", 3, channel.rta) {
                channel.rta = !channel.rta; setAnalysisTarget(-1); state.changed(false); refresh()
            }
            eqKey("HPF", 4, channel.highPass > 0f && channel.eqOn) {
                channel.highPass = if (channel.highPass > 0f) 0f else 65f
                if (channel.highPass > 0f) channel.eqOn = true
                graph.selectEqHandle(DspGraph.HPF_HANDLE)
                updateEq()
            }
            eqKey("LPF", 5, channel.lowPass > 0f && channel.eqOn) {
                channel.lowPass = if (channel.lowPass > 0f) 0f else 13000f
                if (channel.lowPass > 0f) channel.eqOn = true
                graph.selectEqHandle(DspGraph.LPF_HANDLE)
                updateEq()
            }
            if (state.editingMain) {
                eqKey("LIMITER", 6) { show(Page.LIMITER) }
            } else {
                eqKey("DE-ESSER", 6, channel.deEsser) {
                    channel.deEsser = !channel.deEsser
                    graph.selectEqHandle(DspGraph.DS_HANDLE)
                    updateEq()
                    refresh()
                }
                eqKey("DS SETUP", 7, showEqControls && graph.eqHandle == DspGraph.DS_HANDLE) {
                    graph.selectEqHandle(DspGraph.DS_HANDLE)
                    showEqControls = true
                    refresh()
                }
            }
            click(5f, 352f, min(204f, area.right - 12f), 41f) {
                showEqControls = !showEqControls
                refresh()
            }
            if (!showEqControls) {
                val left = if (canvasWidth < 510f) 120f else 207f
                val step = (area.right - left) / PEQ_BANDS
                channel.bands.forEachIndexed { i, point ->
                    val x = left + i * step
                    val selected = graph.eqHandle == i
                    val color = point.tone.color
                    art.rounded(c, x, 358f, x + step - 2f, 383f, 3f,
                        if (selected) art.tint(color, 72) else 0xff111c21.toInt())
                    art.line(c, x + 2f, 359f, x + step - 4f, 359f, art.tint(color, 205), 1f)
                    art.text(c, (i + 1).toString(), x + step / 2f - 1f, 371f,
                        if (step < 19f) 7f else 10f, if (selected) INK else color, weight = 700)
                    click(x, 352f, step - 2f, 41f) {
                        state.band = i
                        graph.selectEqHandle(i)
                        showEqControls = true
                        refresh()
                    }
                }
            }
            if (showEqControls && graph.eqHandle == DspGraph.DS_HANDLE) {
                val left = if (canvasWidth < 510f) 112f else 205f
                val step = (pane.left - left - 6f) / 2f
                horizontal(c, "THRESHOLD", left, 349f, step - 5f, channel.deEsserThreshold,
                    -54f, -6f, formatDb(channel.deEsserThreshold, false), hardwareSlider = true) {
                    channel.deEsserThreshold = it; updateEq()
                }
                horizontal(c, "MAX REDUCTION", left + step, 349f, step - 5f, channel.deEsserDepth,
                    0f, 15f, formatDb(channel.deEsserDepth, false), hardwareSlider = true) {
                    channel.deEsserDepth = it; updateEq()
                }
            } else if (showEqControls && graph.eqHandle < PEQ_BANDS) {
                val left = if (canvasWidth < 510f) 112f else 205f
                val step = (pane.left - left - 6f) / 3f
                val sliderWidth = step - 5f
                horizontal(c, "FREQ", left, 349f, sliderWidth, log10(band.hz), log10(20f), log10(20000f), "${band.hz.toInt()} Hz", hardwareSlider = true) {
                    channel.bands[state.band].hz = 10f.pow(it)
                    graph.dirty(); state.changed()
                }
                horizontal(c, "GAIN", left + step, 349f, sliderWidth, band.db, -18f, 18f, formatDb(band.db, false), hardwareSlider = true) {
                    channel.bands[state.band].db = it
                    graph.dirty(); state.changed()
                }
                val qDisplay = String.format(java.util.Locale.US, "%.1f", band.q)
                horizontal(c, "Q", left + 2 * step, 349f, sliderWidth, band.q, .2f, 12f, qDisplay, hardwareSlider = true) {
                    channel.bands[state.band].q = it
                    graph.dirty(); state.changed()
                }
            }
        } else {
            val controls = if (page == Page.COMP) compressorControls else gateControls
            val values = if (page == Page.COMP) state.channel.comp else state.channel.gate
            val panel = graph.panel
            val step = panel.width() / controls.size
            val travel = 211f
            controls.forEachIndexed { i, control ->
                val x = panel.left + (i + .5f) * step
                val y = 108f + travel * control.position(values[i])
                art.text(c, control.label, x, 69f, if (step < 44f) 7f else 10f, LABEL)
                art.text(c, control.text(values[i]), x, 88f, if (step < 44f) 9f else 12f, weight = 700)
                art.rounded(c, x - 3f, 108f, x + 3f, 108f + travel, 2f, 0xff39494f.toInt())
                art.rounded(c, x - 2f, 109f, x + 2f, 107f + travel, 1f, 0xff090d0f.toInt())
                for (j in 0..4) art.line(c, x - 14f, 108f + j * travel / 4f, x - 6f, 108f + j * travel / 4f, 0xff506169.toInt())
                art.image(c, "dsp-thumbs/${control.thumb}.png", x - 15f, y - 12.35f, 30f, 24.7f)
                drag(x - step * .48f, 98f, step * .96f, travel + 21f) { _, py ->
                    values[i] = control.valueAt((py - 108f) / travel)
                    state.changed()
                    graph.dirty()
                    invalidate()
                }
            }
            if (state.editingMain) dynamicsButtons(c, panel.left, panel.width(), false)
            else {
                val channel = state.channel
                val on = if (page == Page.COMP) channel.compOn else channel.gateOn
                key(c, "BYPASS", panel.left, 351f, panel.width(), 36f, !on, "wide") {
                    if (page == Page.COMP) channel.compOn = !on else channel.gateOn = !on
                    state.changed(); graph.dirty(); invalidate()
                }
            }
        }
    }

    private fun drawMainEdit(c: Canvas) {
        editorHeader(c, "MAIN / BUS PROCESSING", "MAIN")
        strip(c, 4f, state.main, state.main.level, meters.last(), false, set = {
            state.main.level = it; state.changed(); invalidate()
        }) { show(Page.EQ) }
        val left = 128f
        val width = (canvasWidth - left - 12f - 10f) * .5f
        val rate = if (host.metersLive) NativeAudio.renderRate() else 48000
        graph.setRate(rate.takeIf { it > 0 } ?: 48000)
        for (i in mainGraphPages.indices) {
            val page = mainGraphPages[i]
            val x = left + i % 2 * (width + 10f)
            val y = 50f + i / 2 * 168f
            val right = x + width
            val accent = mainGraphColors[i].color
            val active = when (page) {
                Page.EQ -> state.main.eqOn
                Page.COMP -> state.main.compOn
                Page.ENHANCER -> state.enhancerOn
                else -> state.limiterOn
            }
            art.moduleFace(c, x, y, right, y + 157f, accent, active)
            art.text(c, mainGraphNames[i], x + 11f, y + 15f, if (width < 138f) 9.5f else 12f,
                if (active) accent else INK, Paint.Align.LEFT, 700)
            art.text(c, if (active) "ON" else "BYPASS", right - 11f, y + 15f, 8f,
                if (active) accent else DIM, Paint.Align.RIGHT, 600)
            click(x, y, width, 157f) { show(page) }
            when (page) {
                Page.ENHANCER -> {
                    click(right - 59f, y, 59f, 29f) {
                        state.enhancerOn = !state.enhancerOn
                        state.changed()
                        refresh()
                    }
                    val amount = if (active) state.enhancer[0] else 0f
                    val wide = width >= 145f
                    val leftPart = width * if (wide) .52f else .40f
                    val tubeWidth = min(if (wide) 60f else 38f, leftPart * if (wide) .42f else .88f)
                    val center = x + leftPart * .52f
                    if (wide) {
                        art.enhancerTube(c, center - tubeWidth - 2f, y + 36f, tubeWidth, 111f, amount)
                        art.enhancerTube(c, center + 2f, y + 36f, tubeWidth, 111f, amount)
                    } else art.enhancerTube(c, center - tubeWidth / 2f, y + 38f, tubeWidth, 107f, amount)
                    val keyX = x + (leftPart + width) * .5f
                    val radius = min(32f, (width - leftPart) * .35f)
                    fxParameter(c, "AMOUNT", keyX, y + 85f, radius, { state.enhancer[0] },
                        0f, 1f, FxValueUnit.PERCENT, labelY = y + 43f, valueY = y + 134f,
                        accent = Tone.GOLD.color, illuminated = true) { state.enhancer[0] = it }
                }
                Page.LIMITER -> limiterOverview(c, x + 9f, y + 37f, right - 9f, y + 135f, accent)
                else -> graph.drawPreview(c, page == Page.EQ, x + 8f, y + 35f, width - 16f, 111f)
            }
        }
    }

    private fun limiterOverview(c: Canvas, left: Float, top: Float, right: Float, bottom: Float, color: Int) {
        art.rounded(c, left, top, right, bottom + 11f, 3f, 0xff0b1419.toInt())
        val start = left + 13f
        val end = right - 10f
        val y = top + 7f
        for (i in 0..4) {
            val x = start + (end - start) * i / 4f
            val yy = y + (bottom - y) * i / 4f
            art.line(c, x, y, x, bottom, 0xff27383e.toInt(), .7f)
            art.line(c, start, yy, end, yy, 0xff27383e.toInt(), .7f)
        }
        val ratio = if (state.limiterOn) (state.limiterCeiling + 24f) / 24f else 1f
        val kneeX = start + (end - start) * ratio
        val kneeY = bottom - (bottom - y) * ratio
        drawTransfer(c, start, bottom, kneeX, kneeY, end, y, color, 1.45f)
        art.text(c, "−24", start, bottom + 6f, 7f, LABEL)
        art.text(c, "0 dBFS", right - 4f, bottom + 6f, 7f, LABEL, Paint.Align.RIGHT)
    }

    private fun drawTransfer(c: Canvas, left: Float, bottom: Float, kneeX: Float, kneeY: Float,
        right: Float, top: Float, color: Int, stroke: Float) {
        plotCurve.rewind()
        plotCurve.moveTo(left, bottom)
        plotCurve.lineTo(kneeX, kneeY)
        plotCurve.lineTo(right, kneeY)
        drawFilledCurve(c, left, right, top, bottom, color, stroke)
    }

    private fun drawFilledCurve(c: Canvas, left: Float, right: Float, top: Float, bottom: Float,
        color: Int, stroke: Float) {
        plotArea.set(plotCurve)
        plotArea.lineTo(right, bottom)
        plotArea.lineTo(left, bottom)
        plotArea.close()
        art.graphFill(c, plotArea, top, bottom, color)
        art.graphStroke(c, plotCurve, color, stroke)
    }

    private val nativeEnhancerPresets by lazy { enhancerPresets.indices.map(NativeAudio::enhancerPreset) }
    private var enhancerPresetIndex = 1

    private fun selectEnhancerPreset(index: Int) {
        enhancerPresetIndex = index.mod(enhancerPresets.size)
        nativeEnhancerPresets[enhancerPresetIndex]?.copyInto(state.enhancer)
        state.changed()
        refresh()
    }

    private fun drawEnhancer(c: Canvas) {
        val on = state.enhancerOn
        val rate = if (host.metersLive) NativeAudio.renderRate() else 0
        val status = when {
            !on -> "BYPASS"
            rate == 0 -> "READY"
            rate !in 44100..192000 -> "BYPASS · OUTPUT RATE"
            else -> "MAIN · ACTIVE"
        }
        editorHeader(c, "MAIN / ENHANCER", status)
        val left = 10f
        val right = canvasWidth - 10f
        val width = right - left
        val wide = width >= 670f
        val midpoint = (left + right) * .5f
        val presetWidth = if (wide) 237f else min(180f, width * .44f)
        val selector = midpoint - presetWidth * .5f
        art.enhancerChassis(c, left, 58f, right, 377f)
        art.image(c, "enhancer/wordmark.webp", left + 15f, 62f, if (wide) 149f else width * .21f, 36f)
        art.rounded(c, selector, 68f, selector + presetWidth, 92f, 3f, 0xff937546.toInt())
        art.rounded(c, selector + 1f, 69f, selector + presetWidth - 1f, 91f, 2f, 0xff101211.toInt())
        val actual = nativeEnhancerPresets.indexOfFirst { it?.contentEquals(state.enhancer) == true }
        if (actual >= 0) enhancerPresetIndex = actual
        art.caption(c, if (actual == -1) "Custom" else enhancerPresets[actual], midpoint, 80f, 10f, 0xffefdfbd.toInt(), presetWidth - 56f)
        art.caption(c, "‹", selector + 12f, 80f, 16f, Tone.CHAMPAGNE.color)
        art.caption(c, "›", selector + presetWidth - 12f, 80f, 16f, Tone.CHAMPAGNE.color)
        click(selector, 59f, 28f, 42f) { selectEnhancerPreset(enhancerPresetIndex - 1) }
        click(selector + presetWidth - 28f, 59f, 28f, 42f) { selectEnhancerPreset(enhancerPresetIndex + 1) }
        click(selector + 28f, 59f, presetWidth - 56f, 42f) {
            AlertDialog.Builder(host).setTitle("ArSonMix Enhancer").setItems(enhancerPresets) { _, i ->
                selectEnhancerPreset(i)
            }.show()
        }
        val powerX = right - 72f
        enhancerCaption(c, powerX, 80f, power = true, active = on) {
            state.enhancerOn = !on
            state.changed()
            refresh()
        }
        enhancerCaption(c, right - 30f, 80f, power = false, active = false) { back() }
        val inner = width - 28f
        val tubeX: Float
        val heroX: Float
        val outputX: Float
        val tonesStart: Float
        val tonesWidth: Float
        if (wide) {
            tubeX = left + 14f + inner * .094f
            tonesStart = left + 14f + inner * .185f
            tonesWidth = inner * .445f
            heroX = left + 14f + inner * .725f
            outputX = left + 14f + inner * .91f
        } else {
            tubeX = left + width * .17f
            heroX = midpoint
            outputX = right - width * .15f
            tonesStart = left + 19f
            tonesWidth = width - 38f
        }
        val heaterY = if (wide) 184f else 266f
        val glass = if (wide) 56f else 34f
        val tubeHeight = if (wide) 110f else 70f
        val amount = if (on) state.enhancer[0] else 0f
        art.text(c, "HARMONIC", tubeX, heaterY - tubeHeight * .61f, 8.5f, LABEL, weight = 600)
        for (direction in -1..1 step 2) {
            val x = tubeX + direction * (glass + 5f) * .5f - glass / 2f
            art.rounded(c, x - 2f, heaterY - tubeHeight / 2f - 5f, x + glass + 2f,
                heaterY + tubeHeight / 2f + 4f, 10f, 0xff080b0c.toInt())
            art.enhancerTube(c, x, heaterY - tubeHeight / 2f, glass, tubeHeight, amount)
        }
        art.text(c, if (on) "HEATER ACTIVE" else "HEATER IDLE", tubeX, heaterY + tubeHeight / 2f + 17f, 7.5f,
            if (on) Tone.CHAMPAGNE.color else DIM)
        val step = tonesWidth / 4f
        val dialY = if (wide) 188f else 158f
        art.text(c, "SIGNATURE VOICING", tonesStart + tonesWidth / 2f, if (wide) 116f else 113f, 9f, LABEL, weight = 700)
        if (wide) art.text(c, "MUSICAL FINISHER", heroX, 116f, 9f, LABEL, weight = 700)
        for (i in 1..4) {
            enhancerDial(c, i, tonesStart + step * (i - .5f), dialY,
                min(if (wide) 33f else 24f, step * .33f), if (wide) 253f else 191f, if (wide) 278f else 208f)
        }
        enhancerDial(c, 0, heroX, if (wide) 185f else 258f, if (wide) 50f else 29f,
            if (wide) 253f else 301f, if (wide) 278f else 321f)
        drawEnhancerOutput(c, outputX, if (wide) 129f else 233f, if (wide) 120f else 58f)
        val smart = state.enhancer[6] > .5f
        val smartX = left + 13f
        art.rounded(c, smartX, 342f, smartX + 68f, 367f, 3f, 0xff34352b.toInt())
        art.rounded(c, smartX + 1f, 343f, smartX + 67f, 366f, 2f, 0xff121613.toInt())
        art.rounded(c, smartX + 8f, 351f, smartX + 15f, 358f, 3f,
            if (smart) Tone.GREEN.color else 0xff35443c.toInt())
        art.text(c, "SMART", smartX + 41f, 355f, 8f, INK, weight = 600)
        click(smartX, 332f, 69f, 45f) {
            state.enhancer[6] = if (smart) 0f else 1f
            state.changed()
            refresh()
        }
        art.text(c, "ARSONMIX", midpoint, 355f, if (wide) 11f else 8f, 0xffbcad8f.toInt(), weight = 700)
        val trimX = right - 90f
        enhancerDial(c, 5, trimX, 354f, 14f, 354f, 355f, footer = true)
    }

    private fun enhancerCaption(c: Canvas, x: Float, y: Float, power: Boolean, active: Boolean, action: () -> Unit) {
        val pressed = held?.let { it.click != null && it.bounds.contains(x, y) } == true
        val color = if (active || pressed) Tone.GREEN.color else LABEL
        art.rounded(c, x - 14f, y - 12f, x + 14f, y + 12f, 4f,
            if (active || pressed) 0xff3a7d62.toInt() else 0xff50524b.toInt())
        art.rounded(c, x - 13f, y - 11f, x + 13f, y + 11f, 3f, 0xff111514.toInt())
        if (power) {
            val paint = art.paint
            paint.color = color
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.45f
            paint.strokeCap = Paint.Cap.ROUND
            c.drawArc(x - 5.4f, y - 4.5f, x + 5.4f, y + 6.3f, -57f, 295f, false, paint)
            art.line(c, x, y - 7f, x, y - .75f, color, 1.45f)
            paint.style = Paint.Style.FILL
            paint.strokeCap = Paint.Cap.BUTT
        } else {
            art.line(c, x - 3.6f, y - 3.6f, x + 3.6f, y + 3.6f, color, 1.4f)
            art.line(c, x - 3.6f, y + 3.6f, x + 3.6f, y - 3.6f, color, 1.4f)
        }
        click(x - 19f, y - 21f, 38f, 42f, action)
    }

    private fun drawEnhancerOutput(c: Canvas, x: Float, y: Float, height: Float) {
        val stereo = meters.last()
        art.text(c, "MAIN OUT", x, y - 12f, 8f, LABEL, weight = 700)
        art.rounded(c, x - 31f, y, x + 31f, y + height + 37f, 4f, 0xff080e12.toInt())
        val laneY = y + 14f
        stereo.lane(c, art, x - 14f, laneY, height, 0)
        stereo.lane(c, art, x - 1f, laneY, height, 1)
        for (i in 0..4) art.text(c, enhancerMeterMarks[i], x + 16f, laneY + height * i / 4f, 7f, DIM)
        val level = stereo.maxDb()
        art.enhancerLcd(c, x, laneY + height + 13f, 61f, 16f,
            if (level <= -60f) "−∞ dBFS" else formatDb(level, true).replace(" dB", " dBFS"))
    }

    private fun enhancerDial(c: Canvas, index: Int, x: Float, y: Float, radius: Float,
        valueY: Float, labelY: Float, footer: Boolean = false) {
        val unit = if (footer) FxValueUnit.DB else FxValueUnit.PERCENT
        val low = if (footer) -12f else 0f
        val high = if (footer) 6f else 1f
        val value = state.enhancer[index]
        val fraction = ((value - low) / (high - low)).coerceIn(0f, 1f)
        art.enhancerGoldKnob(c, x, y, radius, fraction, state.enhancerOn)
        val readoutX = if (footer) x + 47f else x
        val readoutWidth = if (index == 0) 72f else 58f
        art.enhancerLcd(c, readoutX, valueY, readoutWidth, if (index == 0) 25f else 19f, unit.text(value))
        art.text(c, enhancerLabels[index], if (footer) x - 32f else x, labelY, 9f, INK, weight = 600)
        click(readoutX - readoutWidth / 2f, valueY - 13f, readoutWidth, 27f) {
            editFxValue(enhancerLabels[index], unit, state.enhancer[index], low, high) {
                state.enhancer[index] = it
                state.changed()
                refresh()
            }
        }
        if (!collecting) return
        val hit = max(20f, radius)
        var anchor = value
        hits += Hit(RectF(x - hit, y - hit, x + hit, y + hit), begin = { anchor = state.enhancer[index] },
            drag = { _, currentY ->
                val next = (anchor + (downY - currentY) * (high - low) / 144f).coerceIn(low, high)
                if (next != state.enhancer[index]) {
                    state.enhancer[index] = next
                    state.changed()
                    invalidate()
                }
            })
    }

    private fun dynamicsButtons(c: Canvas, x: Float, width: Float, limiter: Boolean) {
        val step = width / 3f
        val on = if (limiter) state.limiterOn else state.main.compOn
        key(c, "RESET", x, 355f, step - 3f, 32f, style = "wide") { applyDynamicsPreset(limiter, 0, false) }
        key(c, "BYPASS", x + step, 355f, step - 3f, 32f, !on, "wide") {
            if (limiter) state.limiterOn = !on else state.main.compOn = !on
            state.changed(); graph.dirty(); refresh()
        }
        key(c, "PRESETS", x + 2 * step, 355f, step - 3f, 32f, style = "wide") {
            val choices = if (limiter) arrayOf("Clean −1 dB", "Headroom −3 dB", "Live −2 dB")
                else arrayOf("Gentle glue", "Live PA", "Music playback")
            AlertDialog.Builder(host).setTitle(if (limiter) "MAIN limiter presets" else "MAIN compressor presets")
                .setItems(choices) { _, index -> applyDynamicsPreset(limiter, index, true) }.show()
        }
    }

    private fun applyDynamicsPreset(limiter: Boolean, choice: Int, enable: Boolean) {
        if (limiter) {
            state.limiterCeiling = when(choice) { 1 -> -3f; 2 -> -2f; else -> -1f }
            state.limiterRelease = when(choice) { 1 -> 180f; 2 -> 80f; else -> 120f }
            if (enable) state.limiterOn = true
        } else {
            val values = when(choice) {
                1 -> floatArrayOf(-15f, 3f, 10f, 120f, 0f)
                2 -> floatArrayOf(-20f, 2f, 20f, 180f, 0f)
                else -> floatArrayOf(-18f, 1.5f, 25f, 150f, 0f)
            }
            values.copyInto(state.main.comp)
            if (enable) state.main.compOn = true
        }
        state.changed(); graph.dirty(); refresh()
    }

    private fun drawLimiter(c: Canvas) {
        editorHeader(c, "LIMITER", if (state.limiterTruePeak) "MAIN · TRUE PEAK" else "MAIN · SAMPLE PEAK")
        val panelW = min(330f, canvasWidth * .42f)
        val right = canvasWidth - panelW - 8f
        val x0 = 39f; val y0 = 79f; val x1 = right - 33f; val y1 = 353f
        art.rounded(c, 5f, 49f, right, 387f, 2f, 0xff36474f.toInt())
        art.rounded(c, 6f, 50f, right - 1f, 386f, 2f, 0xff111a1e.toInt())
        for (i in 0..6) {
            val x = x0 + (x1 - x0) * i / 6f
            val y = y0 + (y1 - y0) * i / 6f
            art.line(c, x, y0, x, y1, 0xff293a41.toInt())
            art.line(c, x0, y, x1, y, 0xff293a41.toInt())
            art.text(c, (i * 15 - 90).toString(), x, 362f, 8f, LABEL)
            art.text(c, (-i * 15).toString(), 32f, y, 8f, LABEL, Paint.Align.RIGHT)
        }
        art.text(c, "OUT dBFS", 10f, 61f, 8f, LABEL, Paint.Align.LEFT)
        val gr = -20f * log10(mainDynamics[1].coerceIn(.000001f, 1f))
        art.text(c, "GR ${"%.1f".format(java.util.Locale.US, gr)} dB", right - 10f, 61f, 10f, Tone.COPPER.color, Paint.Align.RIGHT)
        art.text(c, "INPUT dBFS", (x0 + x1) * .5f, 376f, 8f, LABEL)
        val f = ((state.limiterCeiling + 90f) / 90f).coerceIn(0f, 1f)
        val cx = x0 + (x1 - x0) * f
        val cy = y1 - (y1 - y0) * f
        art.line(c, x0, y1, x1, y0, 0xff63777f.toInt(), .7f)
        drawTransfer(c, x0, y1, if (state.limiterOn) cx else x1,
            if (state.limiterOn) cy else y0, x1, y0, Tone.COPPER.color, 1.8f)
        art.handle(c, cx, cy, Tone.COPPER.color, "C", true, false)
        drag(x0, y0, x1 - x0, y1 - y0) { x, _ ->
            state.limiterCeiling = (((x - x0) / (x1 - x0)) * 90f - 90f).coerceIn(-24f, 0f)
            state.changed(); invalidate()
        }
        val left = right + 4f; val width = canvasWidth - left - 14f
        for (i in limiterControls.indices) {
            val control = limiterControls[i]
            val value = if (i == 0) state.limiterCeiling else state.limiterRelease
            val x = left + (i + .5f) * width / 2f
            val y = 108f + 211f * control.position(value)
            art.text(c, control.label, x, 69f, 10f, LABEL)
            art.text(c, control.text(value), x, 88f, 12f, weight = 700)
            art.rounded(c, x - 3f, 108f, x + 3f, 319f, 2f, 0xff39494f.toInt())
            art.rounded(c, x - 2f, 109f, x + 2f, 318f, 1f, 0xff090d0f.toInt())
            for (j in 0..4) art.line(c, x - 14f, 108f + j * 52.75f, x - 6f, 108f + j * 52.75f, 0xff506169.toInt())
            art.image(c, "dsp-thumbs/${control.thumb}.png", x - 15f, y - 12.35f, 30f, 24.7f)
            drag(x - width / 4f, 98f, width / 2f, 232f) { _, py ->
                val next = control.valueAt((py - 108f) / 211f)
                if (i == 0) state.limiterCeiling = next else state.limiterRelease = next
                state.changed(); invalidate()
            }
        }
        key(c, "TRUE PEAK", left, 323f, width, 30f, state.limiterTruePeak, "wide") {
            state.limiterTruePeak = !state.limiterTruePeak
            state.changed(); invalidate()
        }
        dynamicsButtons(c, left, width, true)
    }

    private fun eqPresets(channel: Channel) {
        val master = channel === state.main
        val choices = if (master) arrayOf("Flat", "Warm", "Clarity", "Live PA") else arrayOf("Flat", "Vocal", "Owner reference")
        AlertDialog.Builder(host).setTitle("PEQ presets").setItems(choices) { _, choice ->
            defaultBands().forEachIndexed { index, default ->
                val band = channel.bands[index]
                band.q = default.q
                band.hz = default.hz
                band.db = if (index >= 3) 0f else if (master) when(choice) { 1 -> floatArrayOf(2f,-1f,0f)[index]; 2 -> floatArrayOf(-1f,1f,2f)[index]; 3 -> floatArrayOf(-3f,-1f,1f)[index]; else -> 0f } else when (choice) { 0 -> 0f; 1 -> vocalPreset[index]; else -> default.db }
            }
            if (master) channel.eqOn = true
            state.changed()
            graph.dirty()
            invalidate()
        }.show()
    }

    private fun drawMeters(c: Canvas) {
        editorHeader(c, Page.METERS.title, "")
        key(c, "MENU", canvasWidth - 140f, 2f, 66f, 37f) { liveMenu() }
        art.rect(c, 6f, 49f, canvasWidth - 6f, 387f, 0xff151e22.toInt())
        val step = (canvasWidth - 38f) / meterLabels.size
        val laneScale = min(1f, step / 31f)
        for (i in meterLabels.indices) {
            val label = meterLabels[i]
            val x = 12f + (i + .5f) * step
            art.text(c, label, x, 62f, if (step >= 28f) 10f else 7f, weight = 700)
            art.text(c, if (i >= 22) label else "L R", x, 75f, 7f, LABEL)
            val meter = if (i < state.channels.size) meters[i] else if (i in 16..19) sendMeters[i-12] else if (i in 20..21) sendMeters[i-20] else if (i >= 22) meters.last() else emptyMeter
            c.save()
            c.translate(x, 93f)
            c.scale(laneScale, 1f)
            art.rounded(c, -11f, -15f, 11f, 269f, 3f, android.graphics.Color.BLACK)
            art.rounded(c, -10.2f, -14.2f, 10.2f, 268.2f, 2.7f, 0xff0b1217.toInt())
            if (i < 22) {
                meter.lane(c, art, -8f, 0f, 262f, 0)
                meter.lane(c, art, 2.6f, 0f, 262f, 1)
            } else {
                meter.lane(c, art, -2.55f, 0f, 262f, i - 22)
            }
            c.restore()
            art.text(c, label, x, 374f, 8f, LABEL)
            if (i < state.channels.size) click(x - step / 2, 49f, step, 338f) { state.selected = i; show(Page.EDIT) }
        }
    }

    private fun playerLayout() = if (browserSelected) PlayerLayout.resolve(canvasWidth, focusBrowser)
        else PlayerLayout.file(canvasWidth)

    private fun drawPlayer(c: Canvas) {
        val layout = playerLayout()
        if (!browserSelected) {
            editorHeader(c, "PLAYER / FILE ▾", "PCM → MAIN")
            click(76f, 2f, min(250f, canvasWidth - 152f), 39f) { playerMenu() }
        } else if (layout.strips) {
            key(c, "MIX", 5f, 2f, 60f, 37f) { show(Page.MIX) }
            key(c, "BACK", 70f, 2f, 60f, 37f) { back() }
        }
        val channel = if (browserSelected) host.playerBrowserChannel else host.mediaChannel
        if (layout.strips) {
            if (browserSelected) {
                drawPlayerMic(c, layout.stripWidth)
            } else if (layout.selected) {
                val selected = state.channels[state.selected].takeUnless { it === channel }
                    ?: state.channels.first { it !== channel }
                strip(c, 0f, selected, selected.level, meters[state.channels.indexOf(selected)], false,
                    set = { selected.level = it; state.changed(); invalidate() }) {
                    state.selected = state.channels.indexOf(selected); state.editingMain = false; show(Page.EDIT)
                }
            }
            strip(c, layout.sourceX, channel, channel.level, meters[state.channels.indexOf(channel)], false,
                label = if (browserSelected) "BROWSER" else channel.name,
                width = layout.stripWidth,
                tone = if (browserSelected) Tone.RUBY else channel.tone,
                source = if (browserSelected) host.browserStripSource else sourceLabel(channel),
                set = { channel.level = it; state.changed(); invalidate() }) {
                state.selected = state.channels.indexOf(channel)
                state.editingMain = false
                show(Page.EDIT)
            }
            if (!browserSelected) {
                strip(c, canvasWidth - 116f, state.main, state.main.level, meters.last(), false,
                    set = { state.main.level = it; state.changed(); invalidate() }) { showMain() }
            }
        }
        val left = layout.left
        val right = layout.right
        val width = right - left
        if (!browserSelected) {
            art.rounded(c, left, PlayerLayout.top, right, PlayerLayout.bottom, 4f, 0xff0a1013.toInt())
            art.text(c, host.mediaName.ifBlank { "Choose a file or audio link" }.take(44),
                (left + right) * .5f, 111f, 14f, CYAN)
            art.text(c, host.mediaStatus.ifBlank { "${channel.name} · PCM TO MAIN" },
                (left + right) * .5f, 140f, 10f, LABEL)
            val buttonWidth = min(120f, (width - 24f) / 3f)
            val first = (left + right - 3f * buttonWidth - 12f) * .5f
            key(c, "OPEN FILE", first, 162f, buttonWidth, 42f, style = "wide") { host.chooseMedia() }
            key(c, "OPEN LINK", first + buttonWidth + 6f, 162f, buttonWidth, 42f, style = "wide") { host.chooseAudioLink() }
            val transport = if (host.mediaLoading) "CANCEL" else if (host.mediaPlaying) "PAUSE" else "PLAY"
            key(c, transport, first + 2f * (buttonWidth + 6f), 162f, buttonWidth, 42f,
                host.mediaPlaying, "wide") { host.toggleMedia() }
            key(c, "8D SONKU", (left + right - min(160f, width - 20f)) * .5f, 228f,
                min(160f, width - 20f), 42f, state.sonKuOn, "wide") {
                state.sonKuOn = !state.sonKuOn; state.changed(); invalidate()
            }
            art.text(c, host.sonKuStatus, (left + right) * .5f, 292f, 10f, LABEL)
        }
    }

    private var lastSonKuAngle = -1f

    fun openBrowserSonKu(from: Page) {
        lastSonKuAngle = -1f
        sonKuParent = from
        show(Page.SONKU)
    }

    private fun drawBrowserSonKu(c: Canvas) {
        val controls = state.browserSonKu
        val enabled = state.browserSonKuOn
        val angle = host.browserSonKuAngle
        val status = if (angle >= 0) "AZ ${angle.toInt()}° · ${if (controls.orbit) "ORBIT ACTIVE" else "FIXED"}"
            else host.browserSonKuStatus(enabled)
        editorHeader(c, "8D·SONKU / BROWSER", "")
        val showStrip = canvasWidth >= 680f
        if (showStrip) {
            val sourceId = host.browserChannel.nativeId
            val channel = state.channels.firstOrNull { it.nativeId == sourceId } ?: state.browserReserve
            strip(c, 0f, channel, channel.level, meters[state.channels.indexOf(channel)], false,
                width = 116f, source = host.browserStripSource,
                set = { channel.level = it; state.changed(); invalidate() }) { back() }
        }
        val inset = if (showStrip) 124f else 7f
        val left = inset + max(0f, (canvasWidth - inset - 7f - 930f) / 2f)
        val right = canvasWidth - 7f - (left - inset)
        val width = right - left
        val compact = width < 560f
        val controlX = left + width * if (compact) .56f else .635f
        val roomX = left + 9f
        val roomRight = controlX - 8f
        val railX = controlX + 5f
        val railRight = right - 10f
        val teal = 0xff8ce3eb.toInt()
        val gold = 0xffeac58f.toInt()
        val light = 0xffdeddda.toInt()
        art.rounded(c, left, 47f, right, 389f, 5f, 0xff53524b.toInt())
        art.image(c, "sonku/graphite.webp", left + 1f, 77f, width - 2f, 311f, fit = false)
        art.shade(c, sonKuHeaderShade, left + 1f, 48f, right - 1f, 77f)
        art.line(c, left + 3f, 77f, right - 3f, 77f, 0xff171917.toInt(), 2f)
        val presetX = if (compact) left + 8f else left + 95f
        if (!compact) art.text(c, "ArSonMix", left + 12f, 62f, 10f, light, Paint.Align.LEFT)
        val presetWidth = min(178f, width * .51f)
        art.rounded(c, presetX, 51f, presetX + presetWidth, 73f, 3f, 0xff46616d.toInt())
        art.rounded(c, presetX + 1f, 52f, presetX + presetWidth - 1f, 72f, 3f, 0xff182228.toInt())
        art.caption(c, controls.preset, presetX + (presetWidth - 18f) * .5f, 62f, 9f, light, presetWidth - 28f)
        art.caption(c, "⌄", presetX + presetWidth - 9f, 62f, 10f, light)
        click(presetX, 47f, presetWidth, 32f) {
            AlertDialog.Builder(host).setTitle("8D SonKu presets")
                .setItems(BrowserSonKu.presetNames) { _, index ->
                    controls.selectPreset(index)
                    commitBrowserSonKu()
                }.setNegativeButton("Cancel", null).show()
        }
        val powerX = right - 41f
        art.text(c, "BROWSER · FX", powerX - 7f, 62f, 8f, light, Paint.Align.RIGHT)
        val powerColor = if (enabled) 0xff7ce5be.toInt() else 0xffa6b7be.toInt()
        art.rounded(c, powerX, 51f, right - 9f, 73f, 3f,
            if (enabled) 0xff20524b.toInt() else 0xff28353b.toInt())
        art.paint.color = powerColor
        art.paint.strokeWidth = 1.35f
        art.paint.style = Paint.Style.STROKE
        val powerCenter = powerX + 16f
        c.drawArc(powerCenter - 5f, 57f, powerCenter + 5f, 67f, -45f, 270f, false, art.paint)
        art.paint.style = Paint.Style.FILL
        art.line(c, powerCenter, 55f, powerCenter, 61f, powerColor, 1.3f)
        click(powerX - 6f, 47f, 47f, 32f) {
            state.browserSonKuOn = !state.browserSonKuOn
            if (!state.browserSonKuOn) lastSonKuAngle = -1f
            commitBrowserSonKu()
        }

        art.text(c, if (compact) "SPATIAL FIELD" else "BINAURAL SPATIAL FIELD", roomX, 89f,
            if (compact) 7.5f else 9f, teal, Paint.Align.LEFT, 600)
        if (!compact) art.text(c, status, roomRight, 89f, 9f, gold, Paint.Align.RIGHT)
        if (angle >= 0f) lastSonKuAngle = angle
        val sceneAngle = when {
            angle >= 0f -> angle
            enabled && controls.orbit && lastSonKuAngle >= 0f -> lastSonKuAngle
            else -> controls.stageAngle
        }
        drawSonKuScene(c, roomX, 99f, roomRight, 283f, controls, sceneAngle, angle >= 0f, teal)
        // Follow display vsync only while the visible orbit has real mixer PCM.
        if (frames && controls.orbit && angle >= 0f) postInvalidateOnAnimation()
        if (collecting) {
            var anchor = 0f
            hits += Hit(RectF(roomX, 123f, roomRight, 283f), begin = {
                val observed = host.browserSonKuAngle
                anchor = if (observed < 0) controls.stageAngle else if (observed > 180f) observed - 360f else observed
            }, drag = { x, _ ->
                if (kotlin.math.abs(x - downX) >= 4f) {
                    controls.place(anchor + (x - downX) * 360f / (roomRight - roomX))
                    commitBrowserSonKu()
                }
            })
        }
        if (compact) {
            art.rounded(c, roomX + 5f, 103f, roomRight - 5f, 119f, 2f, 0xd7101719.toInt())
            art.text(c, status, (roomX + roomRight) * .5f, 111f, 7.6f, teal)
        }
        val step = (roomRight - roomX) / 4f
        val radius = min(26f, step * .40f)
        for (i in 0..3) {
            val dial = SonKuDial.entries[i]
            val x = roomX + step * (i + .5f)
            val low = controls.min(dial)
            val high = controls.max(dial)
            val fraction = if (dial == SonKuDial.REVOLUTION)
                kotlin.math.ln(controls[dial] / low) / kotlin.math.ln(high / low)
            else ((controls[dial] - low) / (high - low)).coerceIn(0f, 1f)
            val dialTitle = if (compact && dial == SonKuDial.SPREAD) "ANGLE"
                else if (compact && dial == SonKuDial.GAIN) "GAIN" else dial.title
            art.text(c, dialTitle, x, 296f, if (compact) 6.8f else 9f, light, weight = 600)
            drawSonKuRotary(c, x, 332f, radius, fraction, enabled, teal)
            val lcdHalf = min(36f, step * .46f)
            art.rounded(c, x - lcdHalf, 363f, x + lcdHalf, 381f, 2f, 0xff101719.toInt())
            art.text(c, controls.label(dial), x, 372f, if (compact) 8f else 10f, gold, weight = 600)
            click(x - step / 2f, 359f, step, 29f) { editSonKuDial(dial) }
            if (collecting) {
                var anchor = controls[dial]
                hits += Hit(RectF(x - step / 2f, 305f, x + step / 2f, 358f),
                    begin = { anchor = controls[dial] },
                    drag = { _, y ->
                        val change = (downY - y) / 170f
                        val next = if (dial == SonKuDial.REVOLUTION) anchor * (high / low).pow(change)
                            else anchor + change * (high - low)
                        if (controls.set(dial, next)) commitBrowserSonKu()
                    })
            }
        }

        art.text(c, "MOTION CONTROL", railX, 89f, if (compact) 7.7f else 9f, light, Paint.Align.LEFT, 600)
        val railWidth = railRight - railX
        val toggleWidth = (railWidth - 5f) * .5f
        sonKuKey(c, if (controls.orbit) "ORBIT" else "FIXED", railX, 99f, toggleWidth, 23f, controls.orbit, gold) {
            controls.toggleOrbit()
            commitBrowserSonKu()
        }
        val direction = if (compact) {
            if (controls.clockwise) "CW" else "CCW"
        } else if (controls.clockwise) "CLOCKWISE" else "COUNTERCLOCKWISE"
        sonKuKey(c, direction, railRight - toggleWidth, 99f, toggleWidth, 23f, controls.clockwise, gold) {
            controls.reverse()
            commitBrowserSonKu()
        }
        art.rounded(c, controlX, 128f, right - 5f, 382f, 5f, 0xd5222725.toInt())
        art.rounded(c, railRight - min(91f, railWidth * .66f), 134f, railRight, 151f, 2f, 0xff101719.toInt())
        art.text(c, "SPACE", railX, 142.5f, if (compact) 7.5f else 9f, light, Paint.Align.LEFT, 600)
        art.text(c, BrowserSonKu.roomDisplays[controls.room], railRight - 5f, 142.5f,
            if (compact) 7.5f else 10f, gold, Paint.Align.RIGHT, 600)
        val segment = (railWidth + 3f) / 4f
        for (i in BrowserSonKu.roomNames.indices) {
            val name = if (compact && i == 2) "CHMBR" else BrowserSonKu.roomNames[i]
            sonKuKey(c, name, railX + i * segment, 156f, segment - 3f, 21f, controls.room == i, gold) {
                controls.selectRoom(i)
                commitBrowserSonKu()
            }
        }
        for (i in 4..8) {
            val dial = SonKuDial.entries[i]
            val y = 189f + (i - 4) * 39f
            val low = controls.min(dial)
            val high = controls.max(dial)
            val fraction = ((controls[dial] - low) / (high - low)).coerceIn(0f, 1f)
            art.text(c, dial.title, railX, y, if (compact) 8f else 9f, light, Paint.Align.LEFT, 600)
            val lcdWidth = min(55f, railWidth * .40f)
            art.rounded(c, railRight - lcdWidth, y - 7f, railRight, y + 7f, 2f, 0xff101719.toInt())
            art.text(c, controls.label(dial), railRight - lcdWidth * .5f, y,
                if (compact) 8.5f else 10f, gold, weight = 600)
            click(railRight - lcdWidth - 4f, y - 9f, lcdWidth + 8f, 17f) { editSonKuDial(dial) }
            val trackY = y + 17f
            val x = railX + fraction * railWidth
            art.rounded(c, railX - 1f, trackY - 2f, railRight + 1f, trackY + 4f, 3f, 0xff6a6c63.toInt())
            art.rounded(c, railX - 1f, trackY - 3f, railRight + 1f, trackY + 2.5f, 3f, 0xff090d0e.toInt())
            art.line(c, railX + 1f, trackY, x, trackY,
                if (enabled && (controls.room != 0 || i < 7)) teal else 0xff4e6769.toInt(), 1.5f)
            art.image(c, "sonku/sonku_v12_pan_slider.webp", x - 5f, trackY - 11f, 10f, 22f)
            drag(railX - 3f, trackY - 8f, railWidth + 6f, 22f) { currentX, _ ->
                val currentLow = controls.min(dial)
                val currentHigh = controls.max(dial)
                if (controls.set(dial, currentLow + (currentX - railX) / railWidth * (currentHigh - currentLow)))
                    commitBrowserSonKu()
            }
        }
    }

    private val sonKuHeaderShade = android.graphics.LinearGradient(0f, 47f, 0f, 79f,
        0xff454744.toInt(), 0xff1a1e1d.toInt(), android.graphics.Shader.TileMode.CLAMP)

    private fun commitBrowserSonKu() {
        state.changed(audio = false)
        host.applyBrowserSonKu()
        invalidate()
    }

    private fun editSonKuDial(dial: SonKuDial) {
        val controls = state.browserSonKu
        editFxValue(dial.title, dial.unit, controls[dial], controls.min(dial), controls.max(dial)) {
            if (controls.set(dial, it)) commitBrowserSonKu()
        }
    }

    private fun sonKuKey(c: Canvas, label: String, x: Float, y: Float, width: Float, height: Float,
        active: Boolean, accent: Int, action: () -> Unit) {
        val down = held?.let { it.click != null && it.bounds.contains(x + width / 2f, y + height / 2f) } == true
        val motion = height > 22f
        val texture = when {
            motion && down -> "sonku/transport_pressed.webp"
            motion && active -> "sonku/transport_selected.webp"
            motion -> "sonku/transport_idle.webp"
            down -> "sonku/compact_pressed.webp"
            active -> "sonku/compact_selected.webp"
            else -> "sonku/compact_idle.webp"
        }
        art.image(c, texture, x, y, width, height * 1.18f, fit = false)
        art.caption(c, label, x + width * .5f, y + height * .5f, if (width < 46f) 6.4f else 8.4f,
            if (active || down) accent else 0xffe4e4df.toInt(), width - 6f)
        click(x, y, width, height, action)
    }

    private fun drawSonKuRotary(c: Canvas, x: Float, y: Float, r: Float, value: Float, powered: Boolean, teal: Int) {
        art.paint.style = Paint.Style.STROKE
        art.paint.strokeWidth = 2.1f
        art.paint.color = 0xff141917.toInt()
        c.drawArc(x - r, y - r, x + r, y + r, 135f, 270f, false, art.paint)
        if (powered && value > 0f) {
            art.paint.color = 0x5076edff
            art.paint.strokeWidth = 4.5f
            c.drawArc(x - r, y - r, x + r, y + r, 135f, 270f * value, false, art.paint)
            art.paint.color = teal
            art.paint.strokeWidth = 1.65f
            c.drawArc(x - r, y - r, x + r, y + r, 135f, 270f * value, false, art.paint)
        }
        art.paint.style = Paint.Style.FILL
        c.save()
        c.rotate(-135f + value * 270f, x, y)
        art.image(c, "sonku/rotary.webp", x - r * .91f, y - r * .91f, r * 1.82f, r * 1.82f)
        art.paint.color = 0xff28241b.toInt()
        c.drawCircle(x, y - r * .59f, r * .058f, art.paint)
        c.restore()
    }

    private fun drawSonKuScene(c: Canvas, left: Float, top: Float, right: Float, bottom: Float,
        controls: BrowserSonKu, angle: Float, active: Boolean, teal: Int) {
        val width = right - left
        val height = bottom - top
        art.rounded(c, left - 2f, top - 2f, right + 2f, bottom + 3f, 5f, 0xff0a1012.toInt())
        c.save()
        c.clipRect(left, top, right, bottom)
        val imageWidth = max(width, height * 16f / 9f)
        val imageHeight = imageWidth * 9f / 16f
        val center = (left + right) * .5f
        art.image(c, "sonku/room.webp", center - imageWidth * .5f, top + (height - imageHeight) * .55f,
            imageWidth, imageHeight, fit = false)
        val depthScale = (.88f + controls[SonKuDial.DISTANCE] * .045f).coerceIn(.8f, 1.33f)
        val orbitY = top + height * .66f
        val rx = width * .31f * min(depthScale, 1.23f)
        val ry = height * .15f * depthScale
        if (active && controls.orbit) {
            art.paint.style = Paint.Style.STROKE
            art.paint.strokeWidth = 1f
            art.paint.color = art.tint(teal, 115)
            c.drawOval(center - rx, orbitY - ry, center + rx, orbitY + ry, art.paint)
            art.paint.style = Paint.Style.FILL
        }
        val spread = Math.toRadians(controls[SonKuDial.SPREAD] * .5)
        val phase = Math.toRadians((angle - controls[SonKuDial.YAW]).toDouble())
        val leftSpeaker = phase - spread
        val rightSpeaker = phase + spread
        val leftDepth = kotlin.math.cos(leftSpeaker).toFloat()
        val rightDepth = kotlin.math.cos(rightSpeaker).toFloat()
        val elevation = controls[SonKuDial.ELEVATION]
        fun speaker(position: Double, depth: Float, name: String) {
            val x = center + kotlin.math.sin(position).toFloat() * rx
            val y = orbitY - depth * ry - elevation * .55f
            val size = min(width * .19f, height * .22f) * (1f - depth * .20f)
            art.image(c, "sonku-speaker.webp", x - size * .34f, y - size, size * .68f, size)
            art.text(c, name, x, y + 5f, 7f, 0xffe0e6e1.toInt())
        }
        val leftBehind = leftDepth >= rightDepth
        if (leftBehind && leftDepth >= 0f) speaker(leftSpeaker, leftDepth, "L")
        if (rightDepth >= 0f) speaker(rightSpeaker, rightDepth, "R")
        if (!leftBehind && leftDepth >= 0f) speaker(leftSpeaker, leftDepth, "L")
        val listener = min(width * .47f, height * .54f)
        art.image(c, "sonku-listener.webp", center - listener * .47f, orbitY - listener * .62f,
            listener * .94f, listener)
        if (leftBehind && leftDepth < 0f) speaker(leftSpeaker, leftDepth, "L")
        if (rightDepth < 0f) speaker(rightSpeaker, rightDepth, "R")
        if (!leftBehind && leftDepth < 0f) speaker(leftSpeaker, leftDepth, "L")
        c.restore()
    }

    private fun drawPlayerMic(c: Canvas, width: Float) {
        val channel = state.channels[state.selected].takeIf { it.input.startsWith("INPUT ") }
            ?: state.channels.firstOrNull { it.input.startsWith("INPUT ") }
        val target = channel ?: state.channels.firstOrNull { it.input == "UNASSIGNED" } ?: state.channels.first()
        val index = state.channels.indexOf(target)
        strip(c, 0f, target, target.level, if (channel != null) meters[index] else emptyMeter, false,
            label = "MIC", source = channel?.let { sourceLabel(it) } ?: "ASSIGN INPUT",
            tone = Tone.GREEN, keys = channel != null, width = width, faderEnabled = channel != null,
            readout = if (channel == null) "—" else null,
            set = { target.level = it; state.changed(); invalidate() }) {
            if (channel == null) host.chooseInput(target)
            else { state.selected = index; state.editingMain = false; show(Page.EDIT) }
        }
    }

    // Secondary functions are contextual, not a permanent row stealing video area.
    fun playerMenu() {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (browserSelected) {
            actions += "Recent videos" to { host.showRecentVideos() }
            actions += "Browser audio check" to { host.openBrowserAudioCheck() }
            actions += "Page text size" to { host.chooseBrowserTextSize() }
            actions += "Mixer" to { show(Page.MIX) }
            actions += "Open audio player" to { host.switchToFile(); browserSelected = false; refresh() }
            actions += "8D SonKu" to { openBrowserSonKu(Page.PLAYER) }
            if (!host.browserOwnsMedia) actions += "Audio source" to { host.chooseWebAudio() }
            actions += (if (focusBrowser) "Show Mic and Browser faders" else "Expand browser") to {
                focusBrowser = !focusBrowser; refresh()
            }
        } else {
            actions += "Open browser" to { host.switchToWeb(); browserSelected = true; refresh() }
        }
        AlertDialog.Builder(host).setTitle(if (browserSelected) "Browser · ${host.webStatus}" else "Player")
            .setItems(actions.map { it.first }.toTypedArray()) { _, index -> actions[index].second() }
            .show()
    }

    fun showBrowser() { host.switchToWeb(); browserSelected=true; show(Page.PLAYER) }

    private fun drawIo(c: Canvas) {
        editorHeader(c, Page.IO.title, if (host.metersLive) "LIVE PCM" else "AUTO")
        val col = (canvasWidth - 24f) / 2
        val x1 = 8f
        val x2 = 16f + col
        for ((x, input) in listOf(x1 to true, x2 to false)) {
            art.rounded(c, x, 52f, x + col, 160f, 3f, 0xff131c20.toInt())
            art.text(c, if (input) "INPUT DEVICE" else "OUTPUT DEVICE", x + 12f, 71f, 12f, CYAN, Paint.Align.LEFT, 600)
            art.text(c, host.deviceName(input).take(if (col < 200) 24 else 42), x + 12f, 91f, 12f, INK, Paint.Align.LEFT)
            art.text(c, ("ACTIVE · " + host.activeDeviceName(input)).take(if (col < 200) 26 else 48), x + 12f, 109f, 9f, LABEL, Paint.Align.LEFT)
            key(c, "SELECT", x + 8f, 120f, min(col - 16f, 174f), 35f, style = "wide") { host.chooseDevice(input) }
        }
        key(c, host.inputAction, x1, 174f, min(col, 146f), 40f,
            host.capturing, "wide") { host.toggleInput() }
        art.text(c, host.audioStatus.take(46), x2, 186f, if (col < 210f) 8f else 11f, LABEL, Paint.Align.LEFT)
        art.text(c, host.monitorHint, x2, 204f, if (col < 210f) 7f else 10f, LABEL, Paint.Align.LEFT)
        key(c, if (host.monitorArmed) "STOP MONITOR" else "MONITOR", x1, 221f, min(col, 146f), 40f,
            host.monitoring, "wide") { host.toggleMonitor() }
        val patch = state.outputPatch
        val patchLabel = when (patch) {
            0 -> "OUT: MAIN"
            in 1..4 -> "OUT: AUX $patch"
            splitPfl -> "MAIN + PFL"
            else -> "MAIN + AUX ${patch - firstSplitAux + 1}"
        }
        key(c, patchLabel, x2, 221f, min(col, 146f), 40f, style = "wide") {
            val patches = arrayOf("MAIN", "AUX 1", "AUX 2", "AUX 3", "AUX 4",
                "MAIN + AUX 1", "MAIN + AUX 2", "MAIN + AUX 3", "MAIN + AUX 4", "MAIN + PFL")
            AlertDialog.Builder(host).setTitle("Output patch · split needs 4-ch USB")
                .setSingleChoiceItems(patches, patch) { dialog, index -> host.setOutputPatch(index); dialog.dismiss() }.show()
        }
        if (patch >= firstSplitAux) art.text(c, if (host.outputChannels == 4) "PAIR 1 MAIN · PAIR 2 CUE / AUX"
            else "4-CH USB REQUIRED · MAIN FALLBACK", x2, 273f, if (col < 210f) 7f else 9f, LABEL, Paint.Align.LEFT)
        key(c, "AUTO SETUP", x1, 270f, min(col, 146f), 34f, style = "wide") { host.autoSetup() }
        art.text(c, state.channel.name, x2, 289f, 11f, CYAN, Paint.Align.LEFT, 600)
        key(c, "CHANNEL SOURCE", x1, 314f, min(col, 146f), 40f, style = "wide") { host.chooseInput(state.channel) }
        art.text(c, sourceLabel(state.channel), x2, 328f, 10f, LABEL, Paint.Align.LEFT)
        key(c, if (host.audioProfileEnabled) "STOP PROFILING" else "PROFILE AUDIO", x1, 351f,
            min(col, 146f), 38f, host.audioProfileEnabled, "wide") { host.toggleAudioProfile() }
        key(c, "COPY DIAGNOSTICS", x2, 351f, min(col, 146f), 38f, style = "wide") { host.copyDiagnostics() }
    }

    private fun liveMenu() {
        val tempo = (60000f / state.pongDivision.beatMs(state.fxTime[PONG_BUS])).roundToInt()
        val actions = listOf<Pair<String, () -> Unit>>(
            "Tap tempo · $tempo BPM" to { tapTempoDialog() },
            (if (state.muteFx) "Unmute FX" else "Mute FX") to { state.muteFx = !state.muteFx; state.changed(); refresh() },
            "Clear solo / PFL" to {
                state.channels.forEach { it.solo = false }
                state.pflChannel = -1
                state.changed()
                refresh()
            },
            "Jump to channel" to {
                val indices = deck()
                AlertDialog.Builder(host).setTitle("Jump to channel")
                    .setItems(indices.map { state.channels[it].name }.toTypedArray()) { _, i ->
                        val size = bankCapacity(false)
                        state.bank = (i / size * size).coerceAtMost(indices.size - size)
                        state.selected = indices[i]
                        show(Page.MIX)
                    }.show()
            },
            "Shows / Snapshots" to { show(Page.SESSION) },
            "View groups" to { groupMenu(false) },
            "Mute groups" to { groupMenu(true) },
            "Monitor mix" to { show(Page.MONITOR) }
        )
        AlertDialog.Builder(host).setTitle("Live controls")
            .setItems(actions.map { it.first }.toTypedArray()) { _, index -> actions[index].second() }.show()
    }

    private fun tapTempoDialog() {
        delayTempo.reset()
        val dialog = AlertDialog.Builder(host).setTitle("Tap tempo")
            .setMessage("Tap to the beat")
            .setPositiveButton("TAP", null).setNegativeButton("Done", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                delayTempo.tap(SystemClock.uptimeMillis())?.let { beat ->
                    setPongBeat(beat)
                    dialog.setMessage("${(60000f / beat).roundToInt()} BPM · ${state.fxTime[PONG_BUS].roundToInt()} ms")
                }
            }
        }
        dialog.show()
    }

    private fun groupMenu(mute: Boolean) {
        val groups = if (mute) state.muteGroups else state.viewGroups
        val labels = groups.indices.map { i ->
            val on = if (mute) state.activeMuteGroups and (1 shl i) != 0 else state.viewGroup == i
            "Group ${i + 1} · ${Integer.bitCount(groups[i])} channels" + if (on) " · ACTIVE" else ""
        }
        AlertDialog.Builder(host).setTitle(if (mute) "Mute groups" else "View groups")
            .setItems(labels.toTypedArray()) { _, i ->
                AlertDialog.Builder(host).setTitle("Group ${i + 1}")
                    .setItems(arrayOf("Toggle group", "Assign channels")) { _, action ->
                        if (action == 1) assignGroup(mute, i) else if (groups[i] != 0) {
                            if (mute) {
                                state.activeMuteGroups = state.activeMuteGroups xor (1 shl i)
                                state.changed()
                                refresh()
                            } else {
                                state.viewGroup = if (state.viewGroup == i) -1 else i
                                state.bank = 0
                                if (state.selected !in deck()) state.selected = deck().first()
                                show(Page.MIX)
                            }
                        }
                    }.show()
            }.show()
    }

    private fun assignGroup(mute: Boolean, slot: Int) {
        val groups = if (mute) state.muteGroups else state.viewGroups
        val selected = BooleanArray(state.channels.size) { groups[slot] and (1 shl it) != 0 }
        AlertDialog.Builder(host).setTitle("Group ${slot + 1} channels")
            .setMultiChoiceItems(state.channels.map { it.name }.toTypedArray(), selected) { _, index, on -> selected[index] = on }
            .setPositiveButton("Save") { _, _ ->
                var mask = 0
                selected.forEachIndexed { i, on -> if (on) mask = mask or (1 shl i) }
                groups[slot] = mask
                if (mute) state.activeMuteGroups = state.activeMuteGroups and (1 shl slot).inv()
                if (!mute && state.viewGroup == slot) state.bank = 0
                state.changed(mute)
                refresh()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun drawMonitor(c: Canvas) {
        val patch = state.outputPatch
        val ready = patch in firstSplitAux until splitPfl && host.outputChannels == 4
        editorHeader(c, Page.MONITOR.title, if (ready) "AUX ${patch - firstSplitAux + 1} · USB 3/4" else "USB MONITOR")
        val left = 12f
        val width = canvasWidth - 24f
        key(c, state.channels.getOrNull(state.monitorMic)?.name ?: "ASSIGN ME", left, 58f, min(150f, width), 42f, style = "wide") {
            AlertDialog.Builder(host).setTitle("Monitor source")
                .setSingleChoiceItems((listOf("Off") + state.channels.map { it.name }).toTypedArray(), state.monitorMic + 1) { d, i ->
                    state.monitorMic = i - 1
                    state.changed()
                    d.dismiss()
                    refresh()
                }.show()
        }
        if (ready) {
            horizontal(c, "ME", left, 133f, width, state.monitorMe, -60f, 6f, formatDb(state.monitorMe, false)) {
                state.monitorMe = it; state.changed()
            }
            horizontal(c, "BAND", left, 208f, width, state.monitorBand, -60f, 6f, formatDb(state.monitorBand, false)) {
                state.monitorBand = it; state.changed()
            }
            art.text(c, "Adjusts existing AUX sends", canvasWidth / 2f, 296f, 11f, LABEL)
        } else {
            art.text(c, "Connect 4-channel USB and select MAIN + AUX", canvasWidth / 2f, 147f, 12f, LABEL)
            key(c, "SMART I/O", left, 184f, min(width, 146f), 42f, style = "wide") { show(Page.IO) }
        }
    }

    private fun drawAuxEq(c: Canvas) {
        val bus = state.auxBus
        editorHeader(c, "AUX ${bus + 1} / OUTPUT EQ", "RTA · POST EQ")
        val x = 14f
        val width = canvasWidth - 28f
        art.rounded(c, x, 51f, x + width, 185f, 3f, 0xff131c20.toInt())
        for (i in 0..3) {
            val y = 61f + 37f * i
            art.line(c, x + 2f, y, x + width - 2f, y, 0xff2a4148.toInt())
        }
        if (auxSpectrumReady) {
            val step = (width - 8f) / (auxSpectrum.size - 1)
            fun y(i: Int) = 176f - ((auxSpectrum[i] + 90f) / 90f).coerceIn(0f, 1f) * 110f
            plotCurve.rewind()
            plotCurve.moveTo(x + 4f, y(0))
            for (i in 1 until auxSpectrum.size) plotCurve.lineTo(x + 4f + i * step, y(i))
            drawFilledCurve(c, x + 4f, x + width - 4f, 66f, 176f, CYAN, 1.5f)
        }
        val bandWidth = (width - 12f) / 3f
        val labels = listOf("100 Hz", "1 kHz", "8 kHz")
        for (i in 0..2) {
            val index = bus * 3 + i
            horizontal(c, labels[i], x + i * (bandWidth + 6f), 220f, bandWidth, state.auxEq[index],
                -12f, 12f, formatDb(state.auxEq[index], false)) { state.auxEq[index] = it; state.changed() }
        }
        key(c, "FLAT", x, 291f, min(106f, width), 42f, style = "wide") {
            state.auxEq.fill(0f, bus * 3, bus * 3 + 3)
            state.changed()
            invalidate()
        }
    }

    private var sceneSlot = 1

    private fun drawSession(c: Canvas) {
        editorHeader(c, "SHOWS / SNAPSHOTS", "LOCAL SESSION")
        val margin = 8f
        val width = canvasWidth - 2 * margin
        val actionWidth = min(132f, width * .25f)
        key(c, "SESSION FILE", margin, 48f, min(120f, width / 3f), 38f, style = "wide") {
            AlertDialog.Builder(host).setTitle("Session file")
                .setItems(arrayOf("Import", "Export")) { _, i -> host.sessionFiles(i == 1) }.show()
        }
        key(c, "CHANNEL SAFES", margin + min(128f, width / 3f + 8f), 48f, min(146f, width / 2f), 38f, style = "wide") { editSafes() }
        for (slot in 1..4) {
            val y = 102f + (slot - 1) * 63f
            val selected = sceneSlot == slot
            val name = if (state.snapshotExists(slot)) state.sceneName(slot) else "Empty slot $slot"
            art.rounded(c, margin, y, canvasWidth - actionWidth - 18f, y + 50f, 3f,
                if (selected) 0xff31444b.toInt() else 0xff1b262c.toInt())
            art.text(c, name.take(28), margin + 12f, y + 22f, 12f, INK, Paint.Align.LEFT, 600)
            if (state.activeScene == slot) art.text(c, "ACTIVE", margin + 12f, y + 38f, 9f, CYAN, Paint.Align.LEFT)
            click(margin, y, width - actionWidth - 10f, 50f) { sceneSlot = slot; refresh() }
        }
        val x = canvasWidth - actionWidth - margin
        val exists = state.snapshotExists(sceneSlot)
        key(c, "LOAD", x, 102f, actionWidth, 44f, exists, "wide") {
            if (exists) { state.recallSnapshot(sceneSlot); graph.dirty(); updateMeters(); refresh() }
        }
        key(c, "SAVE", x, 165f, actionWidth, 44f, style = "wide") { nameScene(false) }
        key(c, "RENAME", x, 228f, actionWidth, 44f, style = "wide") { if (exists) nameScene(true) }
        key(c, "DELETE", x, 291f, actionWidth, 44f, style = "wide") {
            if (exists) AlertDialog.Builder(host).setTitle("Delete ${state.sceneName(sceneSlot)}?")
                .setPositiveButton("Delete") { _, _ -> state.deleteSnapshot(sceneSlot); refresh() }
                .setNegativeButton("Cancel", null).show()
        }
    }

    private fun nameScene(rename: Boolean) {
        val slot = sceneSlot
        val input = android.widget.EditText(host).apply {
            setSingleLine()
            setText(state.sceneName(slot))
            selectAll()
        }
        val title = if (rename) "Rename snapshot" else if (state.snapshotExists(slot)) "Overwrite snapshot" else "Save snapshot"
        AlertDialog.Builder(host).setTitle(title).setView(input).setPositiveButton(if (rename) "Rename" else "Save") { _, _ ->
            val name = input.text.toString().trim().take(48).ifBlank { "Snapshot $slot" }
            if (rename) state.renameSnapshot(slot, name) else state.saveSnapshot(slot, name)
            refresh()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun editSafes() {
        val channels = listOf(state.main) + state.channels
        val selected = BooleanArray(channels.size + 1) { i ->
            if (i == 0) state.protectOutput else channels[i - 1].id in state.safeChannels
        }
        AlertDialog.Builder(host).setTitle("Protect on scene recall")
            .setMultiChoiceItems((listOf("Output patch") + channels.map { it.name }).toTypedArray(), selected) { _, i, on -> selected[i] = on }
            .setPositiveButton("Save") { _, _ ->
                state.protectOutput = selected[0]
                state.safeChannels.clear()
                channels.forEachIndexed { i, channel -> if (selected[i + 1]) state.safeChannels.add(channel.id) }
                state.changed(false)
                refresh()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun currentMeterMode(): Int = when {
        host.metersLive -> if (state.page == Page.GAIN) 3 else 2
        else -> 0
    }

    private fun updateMeters() {
        now = SystemClock.uptimeMillis()
        val mode = currentMeterMode()
        if (mode != meterMode) {
            meters.forEach(StereoMeter::clear)
            meterMode = mode
        }
        if (host.metersLive) { NativeAudio.readPeaks(peak, state.page == Page.GAIN); NativeAudio.readMainDynamics(mainDynamics) }
        else { mainDynamics[0] = 0f; mainDynamics[1] = 1f }
        if (host.metersLive) NativeAudio.readSendPeaks(sendPeak)
        for(i in sendMeters.indices) sendMeters[i].observe(if(host.metersLive) 20f*log10(sendPeak[i*2].coerceAtLeast(.000001f)) else -120f, if(host.metersLive) 20f*log10(sendPeak[i*2+1].coerceAtLeast(.000001f)) else -120f, now)
        for (i in meters.indices) {
            fun signal(side: Int): Float = if (host.metersLive)
                20f * log10(peak[i * 2 + side].coerceAtLeast(.000001f)) else -120f
            meters[i].observe(signal(0), signal(1), now)
        }
    }

    private companion object {
        val analysisWorker = Executors.newSingleThreadExecutor()
        val analysisHandler = android.os.Handler(android.os.Looper.getMainLooper())
        var analysisSequence = 0
        val deckPages = setOf(Page.MIX, Page.GAIN, Page.AUX, Page.FX)
        val sendPages = setOf(Page.AUX, Page.FX)
        val graphPages = setOf(Page.EQ, Page.COMP, Page.GATE, Page.LIMITER)
        val mainGraphPages = arrayOf(Page.EQ, Page.COMP, Page.ENHANCER, Page.LIMITER)
        val mainGraphNames = arrayOf("PEQ", "COMP", "ENHANCER", "LIMITER")
        val mainGraphColors = arrayOf(Tone.TEAL, Tone.GOLD, Tone.CHAMPAGNE, Tone.COPPER)
        val enhancerMeterMarks = arrayOf("0", "−15", "−30", "−45", "−60")
        val enhancerLabels = arrayOf("ENHANCE", "BASS", "BODY", "DETAIL", "WIDTH", "TRIM")
        val enhancerPresets = arrayOf("Neutral", "Signature Finish", "Warm & Full", "Open & Airy",
            "Punch & Definition", "Vocal Focus", "Mix Bus")
        val meterPages = deckPages + setOf(Page.METERS, Page.EDIT, Page.PLAYER, Page.SONKU, Page.ENHANCER, Page.CHANNEL_AUX, Page.CHANNEL_FX, Page.FX_EDIT)
        val auxNames = arrayOf("AUX 1", "AUX 2", "AUX 3", "AUX 4")
        val fxNames = arrayOf("FX 1 REVERB", "FX 2 DELAY", "FX 3 ROOM", "FX 4 CHORUS")
        val fxShortNames = arrayOf("REVERB", "DELAY", "ROOM", "CHORUS")
        val fxPresets = listOf(
            listOf(FxPreset("Vocal plate", 32f, .36f, .58f), FxPreset("Warm hall", 55f, .61f, .75f)),
            listOf(FxPreset("Vocal slap", 112f, .12f, division = DelayDivision.SIXTEENTH),
                FxPreset("Stereo dotted echo", 375f, .40f, division = DelayDivision.DOTTED_EIGHTH)),
            listOf(FxPreset("Tight room", 19f, .19f), FxPreset("Wide room", 48f, .36f)),
            listOf(FxPreset("Light chorus", 15f, .9f), FxPreset("Deep chorus", 24f, 4.2f))
        )
        val vocalPreset = floatArrayOf(-2f, 2f, 1f)
        val meterLabels = (1..12).map(Int::toString) + listOf("MEDIA", "WEB", "15", "16") + listOf("FX1", "FX2", "FX3", "FX4", "A1", "A2", "L", "R")
    }
}
