package com.arsonplay.mixer

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

internal class DspGraph(private val hardware: Hardware, private val state: MixerState) {
    val touchBounds = RectF()
    val panel = RectF()
    private val plot = RectF()
    private val response = Path()
    private val previews = Array(2) { Path() }
    private var previewsDirty = true
    private val previewScreenPath = Path()
    private val previewAreas = Array(2) { Path() }
    private val previewWetScreenArea = Path()
    private val previewSurfaces = arrayOf(
        LinearGradient(0f, 49f, 0f, 179f, 0xff202c32.toInt(), 0xff0e1519.toInt(), Shader.TileMode.CLAMP),
        LinearGradient(0f, 188f, 0f, 318f, 0xff202c32.toInt(), 0xff0e1519.toInt(), Shader.TileMode.CLAMP)
    )
    private val previewTransform = android.graphics.Matrix()
    private val area = Path()
    private val dsBand = Path()
    private val dsArea = Path()
    private val bands = Array(PEQ_BANDS) { Path() }
    private val telemetry = Path()
    private val secondary = Path()
    private val xPositions = FloatArray(145) { it / 144f }
    private val frequencies = DoubleArray(145) { 20.0 * 1000.0.pow(it / 144.0) }
    private val handleX = FloatArray(PEQ_BANDS + 3)
    private val handleY = FloatArray(PEQ_BANDS + 3)
    private var handleCount = 0
    private var dragIndex = -1
    private var graphDirty = true
    private var lastPage = Page.EQ
    private var lastWidth = 0f
    var eqHandle = 0
        private set
    fun selectEqHandle(index: Int) { eqHandle = index }
    private var dragX = 0f
    private var dragY = 0f
    private var dragHandleX = 0f
    private var dragHandleY = 0f
    private var shade = arrayOfNulls<LinearGradient>(PEQ_BANDS)
    private var telemetryShade: LinearGradient? = null
    private var preShade: LinearGradient? = null
    private var postShade: LinearGradient? = null
    private val gatePeaks = FloatArray(2)
    private val gatePre = FloatArray(100)
    private val gatePost = FloatArray(100)
    private var gateWrite = 0
    private var gateChannel = -1
    private var rate = 48000
    private val spectrum = FloatArray(96) { -120f }
    private var spectrumReady = false
    private val reduction = FloatArray(100)
    private var reductionWrite = 0

    fun setRate(value: Int): Boolean {
        val next = value.coerceIn(8000,384000)
        if (rate == next) return false
        rate = next; dirty(); clearSpectrum(); return true
    }
    fun clearSpectrum() { spectrumReady = false; spectrum.fill(-120f) }
    fun setSpectrum(values: FloatArray) {
        for(i in spectrum.indices) spectrum[i] = if (spectrumReady) max(values[i],spectrum[i]-4f) else values[i]
        spectrumReady = true
    }
    fun resetHistory() { gateChannel = -1; gatePre.fill(0f); gatePost.fill(0f); reduction.fill(0f); reductionWrite = 0 }
    fun sampleReduction(live: Boolean, db: Float) {
        if (!live) { reduction.fill(0f); reductionWrite = 0; return }
        reduction[reductionWrite] = db.coerceIn(0f,24f)
        reductionWrite = (reductionWrite+1)%reduction.size
    }

    fun sampleGate(live: Boolean) {
        if (!live || gateChannel != state.selected) {
            gatePre.fill(0f)
            gatePost.fill(0f)
            gateWrite = 0
            gateChannel = if (live) state.selected else -1
        }
        if (!live) return
        NativeAudio.readGateActivity(state.selected, gatePeaks)
        gatePre[gateWrite] = displayPeak(gatePeaks[0])
        gatePost[gateWrite] = displayPeak(gatePeaks[1])
        gateWrite = (gateWrite + 1) % gatePre.size
    }

    private fun displayPeak(peak: Float): Float =
        (1f + 20f * log10(peak.coerceAtLeast(.00001f)) / 100f).coerceIn(0f, 1f)

    fun dirty() {
        graphDirty = true
        previewsDirty = true
    }
    private var cycleOnTap = false
    private var moved = false

    fun endTouch() { dragIndex = -1 }

    fun finishTap(x: Float, y: Float, page: Page): Boolean {
        if (page != Page.EQ || dragIndex < 0 || !cycleOnTap || moved ||
            hypot(x - dragX, y - dragY) > 4f) return false
        for (offset in 1 until handleCount) {
            val index = (dragIndex + offset) % handleCount
            if (hypot(handleX[index] - handleX[dragIndex], handleY[index] - handleY[dragIndex]) > 15f ||
                hypot(x - handleX[index], y - handleY[index]) > 24f) continue
            eqHandle = index
            if (index < PEQ_BANDS) state.band = index
            return true
        }
        return false
    }

    fun beginIfHandle(x: Float, y: Float, page: Page) {
        dragIndex = -1
        cycleOnTap = false
        moved = false
        if (page !in pages || !touchBounds.contains(x, y)) return
        var nearest = 24f
        for (i in 0 until handleCount) {
            val distance = hypot(x - handleX[i], y - handleY[i])
            if (distance <= nearest) {
                nearest = distance
                dragIndex = i
            }
        }
        if (dragIndex >= 0) {
            if (page == Page.EQ &&
                hypot(x - handleX[eqHandle], y - handleY[eqHandle]) <= 24f &&
                hypot(handleX[eqHandle] - handleX[dragIndex], handleY[eqHandle] - handleY[dragIndex]) <= 15f) {
                dragIndex = eqHandle
                cycleOnTap = true
            }
            dragX = x
            dragY = y
            dragHandleX = handleX[dragIndex]
            dragHandleY = handleY[dragIndex]
            if (page == Page.EQ) {
                eqHandle = dragIndex
                if (dragIndex < PEQ_BANDS) state.band = dragIndex
            }
        }
    }

    fun move(x: Float, y: Float, page: Page): Boolean {
        val index = dragIndex
        if (index < 0 || page !in pages) return false
        val nx = ((dragHandleX + x - dragX - plot.left) / plot.width()).coerceIn(0f, 1f)
        val ny = ((plot.bottom - (dragHandleY + y - dragY)) / plot.height()).coerceIn(0f, 1f)
        val channel = state.channel
        when (page) {
            Page.EQ -> {
                // A touch selects a handle. Movement is the explicit edit.
                if (!moved && hypot(x - dragX, y - dragY) <= 4f) return false
                moved = true
                val hz = 20f * 1000f.pow(nx)
                when (index) {
                    HPF_HANDLE -> { channel.highPass = hz.coerceIn(20f, 400f); channel.eqOn = true }
                    LPF_HANDLE -> { channel.lowPass = hz.coerceIn(2000f, 20000f); channel.eqOn = true }
                    DS_HANDLE -> { channel.deEsserFrequency = hz.coerceIn(2500f, 12000f); channel.deEsser = true }
                    else -> {
                        channel.bands[index].hz = hz
                        channel.bands[index].db = ny * 36f - 18f
                        channel.eqOn = true
                    }
                }
            }
            Page.COMP -> {
                if (index == 0) channel.comp[0] = nx * 90f - 90f
                else {
                    val output = ny * 90f - 90f
                    val threshold = channel.comp[0]
                    val inAtHandle = threshold + (0f - threshold) * .83f
                    channel.comp[1] = ((inAtHandle - threshold) / max(.1f, output - threshold)).coerceIn(1f, 12f)
                }
            }
            Page.GATE -> {
                if (index == 0) channel.gate[0] = (nx * 100f - 100f).coerceIn(-90f, 0f)
                else channel.gate[1] = (channel.gate[0] - (ny * 100f - 100f)).coerceIn(0f, 80f)
            }
            else -> return false
        }
        dirty()
        return true
    }

    fun draw(c: Canvas, width: Float, page: Page, live: Boolean, gr: Float = 0f) {
        val eq = page == Page.EQ
        val isGate = page == Page.GATE
        if (width != lastWidth || page != lastPage) {
            lastWidth = width
            lastPage = page
            val panelSize = if (eq) min(145f, width * .26f) else min(330f, width * .42f)
            touchBounds.set(5f, 49f, width - panelSize - 8f, if (eq) 351f else 387f)
            panel.set(touchBounds.right + if (eq) 26f else 4f, 49f, width - 14f, 386f)
            plot.set(if (eq) 31f else 39f, if (eq) 65f else 75f,
                touchBounds.right - if (eq) 32f else if (isGate) 17f else 33f, if (eq) 329f else 353f)
            telemetryShade = LinearGradient(0f, plot.top, 0f, plot.bottom,
                0x7059a4be, 0x064b8793, Shader.TileMode.CLAMP)
            val historyTop = plot.bottom - min(58f, plot.height() * .21f)
            preShade = LinearGradient(0f, historyTop, 0f, plot.bottom,
                0x748fa461, 0x0f537449, Shader.TileMode.CLAMP)
            postShade = LinearGradient(0f, historyTop, 0f, plot.bottom,
                0xc798d5aa.toInt(), 0x1a61a77d, Shader.TileMode.CLAMP)
            graphDirty = true
        }
        if (graphDirty) {
            if (eq) updateEq() else updateDynamics(isGate)
            graphDirty = false
        }
        val h = hardware
        h.rounded(c, touchBounds.left, touchBounds.top, touchBounds.right, touchBounds.bottom, 2f, 0xff36474f.toInt())
        h.rounded(c, touchBounds.left + .8f, touchBounds.top + .8f, touchBounds.right - .8f,
            touchBounds.bottom - .8f, 1.6f, 0xff111a1e.toInt())
        h.text(c, if (eq) (if (state.channel.rta && live && spectrumReady) (if (state.editingMain) "RTA POST · LIVE" else "RTA PRE · LIVE") else "PEQ · RESPONSE")
            else "OUT dBFS", if (eq) 36f else 10f, 57f, 7.6f, DIM, Paint.Align.LEFT)
        c.save()
        c.clipRect(plot.left - .5f, plot.top - .5f, plot.right + .5f, plot.bottom + .5f)
        h.graphFill(c, area, plot.top, plot.bottom, if (isGate) Tone.GREEN.color else CYAN)
        if (eq) {
            if (live && state.channel.rta && spectrumReady) drawSpectrum(c)
            if (!state.editingMain && state.channel.deEsser) {
                h.graphFill(c, dsArea, plot.top, plot.bottom, Tone.GREEN.color)
                h.line(c, handleX[DS_HANDLE], plot.top, handleX[DS_HANDLE], plot.bottom,
                    h.tint(Tone.GREEN.color, 105), 1f)
                h.graphStroke(c, dsBand, h.tint(Tone.GREEN.color, 170), 1.2f)
            }
            for (i in bands.indices) {
                fill(c, bands[i], shade[i])
                stroke(c, bands[i], h.tint(state.channel.bands[i].tone.color, 110), .65f)
            }
        } else {
            if (isGate && live) drawGateHistory(c)
            if (!isGate && live) drawGainHistory(c)
        }
        drawGrid(c, eq, isGate)
        if (!eq) {
            val paint = h.paint
            paint.pathEffect = dash
            h.line(c, plot.left, plot.bottom, plot.right, plot.top, 0x79617b83, .8f)
            paint.pathEffect = null
        }
        val liveEq = eq && state.channel.eqOn
        h.graphStroke(c, response, if (liveEq) 0xffb8f5ff.toInt() else if (eq) INK
            else if (isGate) 0xff80d8b3.toInt() else CYAN, if (eq) 2.9f else 2f, luminous = liveEq)
        c.restore()
        for (order in 0 until handleCount) {
            val i = if (!eq) order else if (order == handleCount - 1) eqHandle
                else if (order < eqHandle) order else order + 1
            val active = if (eq) i == eqHandle else i == 0
            val color = if (eq) when (i) {
                HPF_HANDLE -> Tone.BLUE.color
                LPF_HANDLE -> Tone.COPPER.color
                DS_HANDLE -> Tone.GREEN.color
                else -> state.channel.bands[i].tone.color
            } else if (i == 0) Tone.GOLD.color else if (isGate) Tone.GREEN.color else CYAN
            val label = if (eq) when (i) {
                HPF_HANDLE -> "HPF"
                LPF_HANDLE -> "LPF"
                DS_HANDLE -> "DS"
                else -> bandLabels[i]
            } else if (i == 0) "T" else if (isGate) "D" else "R"
            h.handle(c, handleX[i], handleY[i], color, label, active || i == dragIndex, i == dragIndex)
        }
        drawLabels(c, eq, isGate, live, gr)
    }

    fun drawPreview(c: Canvas, eq: Boolean, left: Float, top: Float, width: Float, panelHeight: Float = 130f) {
        if (previewsDirty) {
            val channel = state.channel
            val filters = channel.bands.map { coefficients(it.hz.toDouble(), it.db.toDouble(), it.q.toDouble()) }
            val responseFilters = filters + cutFilters(channel)
            previews.forEach(Path::rewind)
            for (i in xPositions.indices) {
                val x = xPositions[i]
                val db = if (channel.eqOn) responseFilters.sumOf { it.dbAt(frequencies[i], rate).toDouble() }.toFloat() else 0f
                point(previews[0], i, x, (.5f - db / 36f).coerceIn(0f, 1f))
                val input = -90f * (1f - x)
                val threshold = channel.comp[0]
                val output = if (channel.compOn && input > threshold)
                    threshold + (input - threshold) / channel.comp[1] else input
                point(previews[1], i, x, (-output / 90f).coerceIn(0f, 1f))
            }
            for (i in previews.indices) {
                closeArea(previewAreas[i], previews[i], 0f, 1f, 1f)
            }
            previewsDirty = false
        }
        val h = hardware
        val start = left + 20f
        val end = left + width - 7f
        val plotTop = top + 6f
        val height = panelHeight - if (eq) 24f else 18f
        val bottom = plotTop + height
        h.paint.color = 0xffffffff.toInt()
        h.paint.shader = previewSurfaces[if (eq) 0 else 1]
        c.drawRect(left, top, left + width, top + panelHeight, h.paint)
        h.paint.shader = null
        h.line(c, left, top, left + width, top, 0xff3b494e.toInt(), .75f)
        previewTransform.setScale(end - start, height)
        previewTransform.postTranslate(start, plotTop)
        previewAreas[if (eq) 0 else 1].transform(previewTransform, previewWetScreenArea)
        h.graphFill(c, previewWetScreenArea, plotTop, bottom, CYAN)
        for (i in 0..6) {
            val y = plotTop + height * i / 6f
            h.line(c, start, y, end, y, if (i == 3) 0xff48585e.toInt() else 0xff2b383e.toInt(), .7f)
            h.text(c, if (eq) eqTicks[i] else compTicks[6 - i], start - 2f, y, 6.5f, LABEL, Paint.Align.RIGHT)
        }
        val columns = if (eq) 10 else 6
        for (i in 0..columns) {
            val x = start + (end - start) * i / columns
            h.line(c, x, plotTop, x, bottom, 0xff2b383e.toInt(), .7f)
        }
        if (width >= 133f) {
            val labels = if (eq) previewFrequencies else previewLevels
            labels.forEachIndexed { i, label ->
                val x = start + 9f + (end - start - 21f) * i / labels.lastIndex
                h.text(c, label, x, bottom + 8f, 6.5f, LABEL)
            }
        }
        // Transform the normalized path without stretching the line width.
        previews[if (eq) 0 else 1].transform(previewTransform, previewScreenPath)
        h.graphStroke(c, previewScreenPath, if (eq) INK else CYAN, 1.3f)
    }

    private fun updateEq() {
        response.rewind()
        val channel = state.channel
        val coefficients = channel.bands.map { coefficients(it.hz.toDouble(), it.db.toDouble(), it.q.toDouble()) }
        val cuts = cutFilters(channel)
        val zero = toY(0f, -18f, 18f)
        for (band in bands) band.rewind()
        for (i in xPositions.indices) {
            val x = toX(xPositions[i])
            var total = if (channel.eqOn) cuts.sumOf { it.dbAt(frequencies[i], rate).toDouble() }.toFloat() else 0f
            for (j in bands.indices) {
                val amplitude = if (channel.eqOn) coefficients[j].dbAt(frequencies[i],rate) else 0f
                val y = toY(amplitude, -18f, 18f)
                point(bands[j], i, x, y)
                total += amplitude
            }
            point(response, i, x, toY(total, -18f, 18f))
        }
        closeArea(area, response, plot.left, plot.right, plot.bottom)
        channel.bands.forEachIndexed { i, band ->
            val color = band.tone.color
            bands[i].lineTo(plot.right, zero)
            bands[i].lineTo(plot.left, zero)
            bands[i].close()
            val extremum = toY(if (abs(band.db) < .05f) .05f else band.db, -18f, 18f)
            shade[i] = LinearGradient(0f, zero, 0f, extremum,
                hardware.tint(color, 4), hardware.tint(color, 78), Shader.TileMode.CLAMP)
            handleX[i] = frequencyX(band.hz)
            handleY[i] = toY(band.db, -18f, 18f)
        }
        handleX[HPF_HANDLE] = frequencyX(channel.highPass.takeIf { it > 0f } ?: 65f)
        handleY[HPF_HANDLE] = toY(-3f, -18f, 18f)
        handleX[LPF_HANDLE] = frequencyX(channel.lowPass.takeIf { it > 0f } ?: 13000f)
        handleY[LPF_HANDLE] = toY(-3f, -18f, 18f)
        handleX[DS_HANDLE] = frequencyX(channel.deEsserFrequency)
        handleY[DS_HANDLE] = toY(-8f, -18f, 18f)
        handleCount = if (state.editingMain) DS_HANDLE else DS_HANDLE + 1
        if (eqHandle >= handleCount) eqHandle = state.band
        dsBand.rewind()
        if (!state.editingMain && channel.deEsser) {
            val w = 2 * PI * min(channel.deEsserFrequency.toDouble(), rate * .34) / rate
            val alpha = sin(w) / 1.9
            val detector = Peaking(alpha, 0.0, -alpha, 1 + alpha, -2 * cos(w), 1 - alpha)
            for (i in xPositions.indices) {
                val db = detector.dbAt(frequencies[i], rate)
                point(dsBand, i, toX(xPositions[i]), toY(-8f + db, -18f, 18f))
            }
            closeArea(dsArea, dsBand, plot.left, plot.right, plot.bottom)
        }
    }

    private fun updateDynamics(gate: Boolean) {
        response.rewind()
        val values = if (gate) state.channel.gate else state.channel.comp
        val minDb = if (gate) -100f else -90f
        val threshold = values[0]
        val range = values[1]
        fun transfer(input: Float): Float {
            if (!gate) return if (!state.channel.compOn || input <= threshold) input else threshold + (input - threshold) / range
            val distance = threshold - input
            val shaping = if (distance > -6 && distance < 6) (distance + 6) * (distance + 6) / 24f else max(0f, distance)
            return input - min(range, 2f * shaping)
        }
        for (i in xPositions.indices) {
            val input = minDb * (1 - xPositions[i])
            point(response, i, toX(xPositions[i]), toY(transfer(input), minDb, 0f))
        }
        closeArea(area, response, plot.left, plot.right, plot.bottom)
        val second = if (gate) threshold else threshold + (0 - threshold) * .83f
        handleX[0] = toX(1f - threshold / minDb)
        handleY[0] = toY(transfer(threshold), minDb, 0f)
        handleX[1] = toX(1f - second / minDb)
        handleY[1] = toY(if (gate) threshold - range else transfer(second), minDb, 0f)
        handleCount = 2
    }

    private fun drawGrid(c: Canvas, eq: Boolean, gate: Boolean) {
        val color = 0xff293a41.toInt()
        if (eq) {
            for (f in freqTicks) {
                val x = frequencyX(f)
                hardware.line(c, x, plot.top, x, plot.bottom, color, .7f)
            }
        } else {
            val segments = if (gate) 5 else 6
            for (i in 0..segments) {
                val x = toX(i.toFloat() / segments)
                hardware.line(c, x, plot.top, x, plot.bottom, color, .7f)
            }
        }
        val rows = if (gate) 5 else 6
        for (i in 0..rows) {
            val y = plot.top + plot.height() * i / rows
            hardware.line(c, plot.left, y, plot.right, y, if (eq && i == 3) 0x867e9299.toInt() else color, .7f)
        }
    }

    private fun drawLabels(c: Canvas, eq: Boolean, gate: Boolean, live: Boolean, gr: Float) {
        val h = hardware
        if (eq) {
            for (i in freqTicks.indices) h.text(c, freqLabels[i], frequencyX(freqTicks[i]), 339f, 7.5f, LABEL)
            for (i in eqTicks.indices) h.text(c, eqTicks[i], 20f, plot.top + plot.height() * i / 6f,
                8f, LABEL, Paint.Align.RIGHT)
            if (live && state.channel.rta && spectrumReady) {
                for (i in 0..3) h.text(c, rtaLabels[i], plot.right + 4f, plot.top + plot.height()*i/3f, 7f, DIM, Paint.Align.LEFT)
            }
            val channel = state.channel
            val band = channel.bands[state.band]
            val readout = when (eqHandle) {
                HPF_HANDLE -> if (channel.highPass > 0f) "HPF  ${channel.highPass.toInt()} Hz" else "HPF  OFF"
                LPF_HANDLE -> if (channel.lowPass > 0f) "LPF  ${channel.lowPass.toInt()} Hz" else "LPF  OFF"
                DS_HANDLE -> "DS  ${channel.deEsserFrequency.toInt()} Hz  ${if (channel.deEsser) "ON" else "OFF"}"
                else -> "BAND ${state.band + 1}   ${band.hz.toInt()} Hz    ${"%.1f".format(java.util.Locale.US, band.db)} dB    Q ${"%.1f".format(java.util.Locale.US, band.q)}"
            }
            h.text(c, readout, 15f, 370f, if (touchBounds.width() < 300) 7f else 12f, CYAN, Paint.Align.LEFT)
        } else {
            val labels = if (gate) gateTicks else compTicks
            for (i in labels.indices) {
                val f = i.toFloat() / labels.lastIndex
                h.text(c, labels[i], 32f, plot.bottom - plot.height() * f, 8f, LABEL, Paint.Align.RIGHT)
                h.text(c, labels[i], toX(f), 362f, 8f, LABEL)
            }
            h.text(c, "INPUT dBFS", plot.centerX(), 376f, 8f, DIM)
            val ratio = state.channel.comp[1]
            val name = if (gate) "EXPANDER · 3:1" else "TRANSFER · ${"%.1f".format(java.util.Locale.US, ratio)}:1 · PRE MAKEUP"
            h.text(c, name, 88f, 61f, if (plot.width() < 250) 6.8f else 9f, LABEL, Paint.Align.LEFT, 600)
            val status = if (gate && live) "PRE / POST · LIVE" else if (!gate && live) "GR ${"%.1f".format(java.util.Locale.US, gr)} dB" else "TRANSFER"
            h.text(c, status, touchBounds.right - 10f, 61f, if (plot.width() < 250) 6.8f else 9f,
                if (gate) Tone.GREEN.color else Tone.GOLD.color, Paint.Align.RIGHT)
        }
    }

    private fun drawSpectrum(c: Canvas) {
        telemetry.rewind()
        for (i in spectrum.indices) {
            val y = plot.bottom - plot.height() * ((spectrum[i]+90f)/90f).coerceIn(0f,1f)
            point(telemetry,i,toX(i.toFloat()/spectrum.lastIndex),y)
        }
        secondary.set(telemetry)
        secondary.lineTo(plot.right,plot.bottom); secondary.lineTo(plot.left,plot.bottom); secondary.close()
        fill(c,secondary,telemetryShade); stroke(c,telemetry,0xff538a9d.toInt(),.8f)
    }

    private fun drawGateHistory(c: Canvas) {
        val extent = min(58f, plot.height() * .21f)
        telemetry.rewind(); secondary.rewind()
        val step = plot.width() / gatePre.size
        for(i in gatePre.indices) {
            val index = (gateWrite+i)%gatePre.size
            val x = plot.left+i*step
            telemetry.addRect(x,plot.bottom-extent*gatePre[index],x+step*.8f,plot.bottom,Path.Direction.CW)
            secondary.addRect(x,plot.bottom-extent*gatePost[index],x+step*.62f,plot.bottom,Path.Direction.CW)
        }
        fill(c,telemetry,preShade);fill(c,secondary,postShade)
    }

    private fun drawGainHistory(c: Canvas) {
        telemetry.rewind()
        for(i in reduction.indices) {
            val db = reduction[(reductionWrite+i)%reduction.size]
            point(telemetry,i,toX(i.toFloat()/reduction.lastIndex),plot.top+min(58f,plot.height()*.21f)*db/24f)
        }
        val end = plot.top + min(58f, plot.height() * .21f)
        closeArea(secondary, telemetry, plot.left, plot.right, end)
        hardware.graphFill(c, secondary, plot.top, end, Tone.COPPER.color)
        hardware.graphStroke(c, telemetry, Tone.COPPER.color, 1f)
    }

    private fun closeArea(target: Path, curve: Path, left: Float, right: Float, baseline: Float) {
        target.set(curve)
        target.lineTo(right, baseline)
        target.lineTo(left, baseline)
        target.close()
    }

    private fun point(path: Path, index: Int, x: Float, y: Float) {
        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }

    private fun fill(c: Canvas, path: Path, shader: Shader?) {
        val paint = hardware.paint
        paint.color = 0xffffffff.toInt()
        paint.shader = shader
        c.drawPath(path, paint)
        paint.shader = null
    }

    private fun stroke(c: Canvas, path: Path, color: Int, width: Float) {
        val paint = hardware.paint
        paint.color = color
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
        c.drawPath(path, paint)
        paint.style = Paint.Style.FILL
    }

    private fun frequencyX(hz: Float) = toX((ln(hz / 20f) / ln(1000f)).coerceIn(0f, 1f))
    private fun toX(fraction: Float) = plot.left + plot.width() * fraction
    private fun toY(value: Float, low: Float, high: Float) =
        plot.bottom - plot.height() * ((value - low) / (high - low)).coerceIn(0f, 1f)

    private data class Peaking(val b0: Double, val b1: Double, val b2: Double, val a0: Double, val a1: Double, val a2: Double) {
        fun dbAt(hz: Double, rate: Int): Float {
            val w = 2 * PI * min(hz,rate*.475) / rate
            val nReal = b0 + b1 * cos(w) + b2 * cos(2 * w)
            val nImag = -b1 * sin(w) - b2 * sin(2 * w)
            val dReal = a0 + a1 * cos(w) + a2 * cos(2 * w)
            val dImag = -a1 * sin(w) - a2 * sin(2 * w)
            return (10 * log10((nReal * nReal + nImag * nImag) / (dReal * dReal + dImag * dImag))).toFloat()
        }
    }

    private fun cutFilters(channel: Channel) = listOfNotNull(
        channel.highPass.takeIf { it > 0f }?.let { cut(it, high = true) },
        channel.lowPass.takeIf { it > 0f }?.let { cut(it, high = false) }
    )

    private fun cut(hz: Float, high: Boolean): Peaking {
        val w = 2 * PI * min(hz.toDouble(), rate * .475) / rate
        val cosine = cos(w)
        val alpha = sin(w) * .7071067811865475
        val b = (if (high) 1 + cosine else 1 - cosine) * .5
        return Peaking(b, (if (high) -2 else 2) * b, b, 1 + alpha, -2 * cosine, 1 - alpha)
    }

    private fun coefficients(hz: Double, gain: Double, q: Double): Peaking {
        val a = 10.0.pow(gain / 40)
        val w = 2 * PI * min(hz,rate*.475) / rate
        val alpha = sin(w) / (2 * q)
        val b = -2 * cos(w)
        return Peaking(1 + alpha * a, b, 1 - alpha * a, 1 + alpha / a, b, 1 - alpha / a)
    }

    companion object {
        val pages = setOf(Page.EQ, Page.COMP, Page.GATE)
        val dash = android.graphics.DashPathEffect(floatArrayOf(4f, 5f), 0f)
        private val bandLabels = Array(PEQ_BANDS) { (it + 1).toString() }
        const val HPF_HANDLE = PEQ_BANDS
        const val LPF_HANDLE = PEQ_BANDS + 1
        const val DS_HANDLE = PEQ_BANDS + 2
        val freqTicks = floatArrayOf(20f, 50f, 100f, 200f, 500f, 1000f, 2000f, 5000f, 10000f, 20000f)
        val freqLabels = arrayOf("20", "50", "100", "200", "500", "1k", "2k", "5k", "10k", "20k")
        val rtaLabels = arrayOf("0","−30","−60","−90")
        val eqTicks = arrayOf("18", "12", "6", "0", "−6", "−12", "−18")
        val gateTicks = arrayOf("−100", "−80", "−60", "−40", "−20", "0")
        val previewFrequencies = arrayOf("20", "100", "500", "2k", "10k", "20k")
        val previewLevels = arrayOf("−90", "−72", "−54", "−36", "−18", "0")
        val compTicks = arrayOf("−90", "−75", "−60", "−45", "−30", "−15", "0")
    }
}
