package com.arsonplay.mixer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.min
import kotlin.math.roundToInt

internal const val INK = 0xffe0e7e9.toInt()
internal const val LABEL = 0xffa7bdc6.toInt()
internal const val DIM = 0xff8298a1.toInt()
internal const val CYAN = 0xff7dc9de.toInt()

internal class Hardware(context: Context) {
    private val assets = context.assets
    private val images = HashMap<String, Bitmap>()
    private val baseFont = Typeface.createFromAsset(assets, "fonts/Inter.ttf")
    private val medium = Typeface.create(baseFont, 500, false)
    private val semibold = Typeface.create(baseFont, 600, false)
    private val bold = Typeface.create(baseFont, 700, false)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val destination = RectF()
    private val texture = bitmap("hardware-v3/graphite-brushed.png").let {
        BitmapShader(it, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
            setLocalMatrix(Matrix().apply { setScale(50f / it.width, 50f / it.height) })
        }
    }
    private val headerShade = LinearGradient(0f, 0f, 0f, 44f,
        intArrayOf(0x68111416, 0x38222729, 0xb807090a.toInt()), floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
    private val stripShade = LinearGradient(0f, 0f, 116f, 0f,
        intArrayOf(0x9b101416.toInt(), 0x3424272a, 0x3924272a, 0xa6101315.toInt()),
        floatArrayOf(0f, .12f, .75f, 1f), Shader.TileMode.CLAMP)
    private val slotWall = LinearGradient(77f, 0f, 83f, 0f,
        intArrayOf(0xff232b2e.toInt(), 0xff040607.toInt(), 0xff030405.toInt(), 0xff121a1e.toInt()),
        floatArrayOf(0f, .24f, .75f, 1f), Shader.TileMode.CLAMP)
    private val slotLight = LinearGradient(0f, 0f, 0f, 1f,
        intArrayOf(0x00147795, 0xff468ba3.toInt(), 0xff24667d.toInt(), 0x00147795),
        floatArrayOf(0f, .32f, .72f, 1f), Shader.TileMode.CLAMP)
    private val slotLightMatrix = Matrix()
    private val captionBounds = Rect()
    private val fxRackShade = LinearGradient(0f, 46f, 0f, 388f,
        intArrayOf(0xb5090e10.toInt(), 0x5e0e1518, 0xac090e10.toInt()),
        floatArrayOf(0f, .46f, 1f), Shader.TileMode.CLAMP)

    private val channelPlates = HashMap<Int, LinearGradient>()

    fun commandKey(c: Canvas, label: String, x: Float, width: Float, selected: Boolean, pressed: Boolean) {
        // Exact SonKuPik K500 Perform key skins, scene 197:6116.
        val active = selected || pressed
        val asset = if (active) "k500/standard-on.png" else "k500/standard-off.png"
        val capWidth = width.coerceAtMost(64f)
        val capHeight = capWidth * (37f / 72f)
        val centerX = x + width * .5f
        val centerY = if (pressed) 21f else 20f
        image(c, asset, centerX - capWidth * .5f, centerY - capHeight * .5f, capWidth, capHeight)
        val fontSize = when {
            width < 26f -> 6f
            width < 43f -> 8f
            else -> 10f
        }
        caption(c, label, centerX, centerY - capHeight * .075f, fontSize,
            if (active) 0xfff2fff5.toInt() else 0xff111b1f.toInt(), capWidth - 8f)
        if (selected) line(c, centerX - capWidth * .26f, 38f, centerX + capWidth * .26f,
            38f, 0xff6ce995.toInt(), 1.2f)
    }

    fun channelPlate(c: Canvas, accent: Int, selected: Boolean) {
        val surface = channelPlates.getOrPut(accent) {
            LinearGradient(0f, 317f, 0f, 349f, mixColor(0xff111b21.toInt(), accent, .30f),
                0xff0b1216.toInt(), Shader.TileMode.CLAMP)
        }
        shade(c, surface, 0f, 317f, 116f, 349f)
        line(c, 1f, 317.7f, 115f, 317.7f, tint(accent, if (selected) 255 else 172), 1.35f)
        if (selected) {
            rect(c, 0f, 315f, 116f, 317f, tint(accent, 42))
            line(c, 111f, 326f, 114f, 329f, INK, 1f)
            line(c, 114f, 329f, 111f, 332f, INK, 1f)
        }
    }

    private fun mixColor(a: Int, b: Int, amount: Float): Int {
        fun blend(start: Int, end: Int) = (start + (end - start) * amount).roundToInt()
        return Color.rgb(blend(Color.red(a), Color.red(b)), blend(Color.green(a), Color.green(b)),
            blend(Color.blue(a), Color.blue(b)))
    }

    fun fxPanel(c: Canvas, left: Float, right: Float) {
        rounded(c, left - 1f, 46f, right + 1f, 389f, 4f, Color.BLACK)
        shade(c, texture, left, 47f, right, 388f)
        shade(c, fxRackShade, left, 47f, right, 388f)
        rect(c, left, 47f, right, 91f, 0x77090d10)
        line(c, left, 92f, right, 92f, 0xff303a40.toInt())
        line(c, left, 353f, right, 353f, 0xff303a40.toInt())
    }

    fun fxReadout(c: Canvas, x: Float, y: Float, width: Float, value: String) {
        val half = width * .5f
        rounded(c, x - half, y - 13f, x + half, y + 13f, 3f, Color.BLACK)
        rounded(c, x - half + 1f, y - 12f, x + half - 1f, y + 12f, 2f, 0xff0a151a.toInt())
        text(c, value, x - 4f, y, if (width < 62f) 11f else 13f, CYAN, weight = 600)
        text(c, "⌄", x + half - 8f, y, 9f, DIM)
    }

    fun moduleFace(c: Canvas, x: Float, y: Float, right: Float, bottom: Float, accent: Int, active: Boolean) {
        rounded(c, x, y + 2f, right, bottom + 2f, 5f, 0xa0000000.toInt())
        rounded(c, x, y, right, bottom, 5f, 0xff2e393f.toInt())
        rounded(c, x + 1f, y + 1f, right - 1f, bottom - 1f, 4f, 0xff141b20.toInt())
        c.save()
        c.translate(x, y)
        shade(c, headerShade, 2f, 2f, right - x - 2f, 29f)
        c.restore()
        val color = if (active) accent else 0xff49575d.toInt()
        line(c, x + 10f, y + 28f, right - 10f, y + 28f, tint(color, 150))
        if (active) line(c, x + 10f, y + 29f, x + 57f, y + 29f, tint(color, 45), 3f)
    }

    fun fxKnob(c: Canvas, x: Float, y: Float, radius: Float, amount: Float, accent: Int) {
        c.save()
        c.translate(x, y)
        c.scale(radius, radius)

        // Rasterized from the ReverbSisGraphiteSkin radial profile and lighting
        // in masarray/arsonmix cbbad5c, under AGPL-3.0-only.
        image(c, "hardware-v3/arsonmix-reverb-sis-rotor.png", -1.08f, -1.08f, 2.16f, 2.16f)
        val steps = if (radius >= 43f) 17 else 13
        c.save()
        c.rotate(225f)
        for (i in 0 until steps) {
            val lit = amount > 0f && i.toFloat() / (steps - 1) <= amount
            rounded(c, -.059f, -1.086f, .059f, -.983f, .025f, 0xff090e11.toInt())
            if (lit) rounded(c, -.08f, -1.105f, .08f, -.963f, .04f, tint(accent, 55))
            rounded(c, -.043f, -1.067f, .043f, -1.001f, .019f,
                if (lit) accent else 0xff33464f.toInt())
            c.rotate(270f / (steps - 1))
        }
        c.restore()


        c.rotate(225f + 270f * amount)
        paint.color = tint(accent, 60)
        c.drawCircle(0f, -.60f, .104f, paint)
        paint.color = 0xff132a34.toInt()
        c.drawCircle(0f, -.60f, .073f, paint)
        paint.color = 0xffccf6ff.toInt()
        c.drawCircle(0f, -.60f, .043f, paint)
        c.restore()
    }

    private val enhancerHeaderShade = LinearGradient(0f, 0f, 0f, 45f,
        0xff292a27.toInt(), 0xff111211.toInt(), Shader.TileMode.CLAMP)
    private val enhancerLcdFont by lazy { Typeface.create(Typeface.createFromAsset(assets, "enhancer/Doto.ttf"), 850, false) }

    fun enhancerChassis(c: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        rounded(c, left, top + 3f, right, bottom + 3f, 6f, 0xa8000000.toInt())
        rounded(c, left, top, right, bottom, 6f, 0xff605d52.toInt())
        rounded(c, left + 1f, top + 1f, right - 1f, bottom - 1f, 5f, 0xff121312.toInt())
        image(c, "enhancer/brushed-chassis.webp", left + 2f, top + 44f, right - left - 4f,
            bottom - top - 89f, fit = false)
        rect(c, left + 2f, top + 44f, right - 2f, bottom - 45f, 0xbb080a0a.toInt())
        c.save()
        c.translate(0f, top)
        shade(c, enhancerHeaderShade, left + 2f, 2f, right - 2f, 44f)
        c.restore()
        c.save()
        c.translate(0f, bottom - 45f)
        shade(c, enhancerHeaderShade, left + 2f, 0f, right - 2f, 43f)
        c.restore()
        line(c, left + 2f, bottom - 45f, right - 2f, bottom - 45f, 0xff515046.toInt())
        enhancerScrew(c, left + 9f, top + 52f)
        enhancerScrew(c, right - 9f, top + 52f)
        enhancerScrew(c, left + 9f, bottom - 53f)
        enhancerScrew(c, right - 9f, bottom - 53f)
    }

    private fun enhancerScrew(c: Canvas, x: Float, y: Float) {
        paint.color = 0xff050505.toInt()
        c.drawCircle(x, y + .9f, 4f, paint)
        paint.color = 0xffbc9c59.toInt()
        c.drawCircle(x, y, 3.4f, paint)
        line(c, x - 2.35f, y + 1.5f, x + 2.2f, y - 1.5f, 0xff50401f.toInt(), 1.15f)
    }

    fun enhancerGoldKnob(c: Canvas, x: Float, y: Float, radius: Float, amount: Float, powered: Boolean) {
        c.save()
        c.translate(x, y)
        c.scale(radius, radius)
        paint.color = 0x8a000000.toInt()
        c.drawCircle(.03f, .075f, .86f, paint)
        paint.color = 0xff101311.toInt()
        c.drawCircle(0f, 0f, .85f, paint)
        image(c, "enhancer/gold-cap.webp", -.98f, -.98f, 1.96f, 1.96f)
        c.save()
        c.rotate(225f)
        val count = if (radius < 22f) 13 else 21
        for (i in 0 until count) {
            val lit = powered && amount > 0f && i <= (amount * (count - 1)).roundToInt()
            if (lit) rounded(c, -.061f, -1.058f, .061f, -.972f, .03f, 0x703796c1)
            rounded(c, -.044f, -1.04f, .044f, -.992f, .019f,
                if (lit) 0xffb4e8fb.toInt() else 0xff34464e.toInt())
            c.rotate(270f / (count - 1))
        }
        c.restore()
        c.rotate(225f + amount * 270f)
        rounded(c, -.035f, -.649f, .035f, -.468f, .025f, 0xff392508.toInt())
        line(c, .026f, -.621f, .026f, -.493f, 0xffead9ab.toInt(), .016f)
        c.restore()
    }

    fun enhancerLcd(c: Canvas, x: Float, y: Float, width: Float, height: Float, value: String) {
        val half = width / 2f
        rounded(c, x - half, y - height / 2f, x + half, y + height / 2f, 3f, 0xff080e12.toInt())
        line(c, x - half + 3f, y + height / 2f, x + half - 3f, y + height / 2f, 0xff393c37.toInt(), .8f)
        paint.color = 0xffb2e9ff.toInt()
        paint.textSize = if (width >= 67f) 17f else 12f
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = enhancerLcdFont
        c.drawText(value, x, y - (paint.ascent() + paint.descent()) * .5f, paint)
    }

    private val graphGradients = HashMap<Int, LinearGradient>()
    private val graphMatrix = Matrix()
    private val tubeHalo = RadialGradient(0f, 0f, 1f,
        intArrayOf(0xffff872d.toInt(), 0x60f46a19, 0x00f46a19),
        floatArrayOf(0f, .43f, 1f), Shader.TileMode.CLAMP)

    fun graphFill(c: Canvas, area: Path, top: Float, bottom: Float, color: Int) {
        val shader = graphGradients.getOrPut(color) {
            LinearGradient(0f, 0f, 0f, 1f, intArrayOf(tint(color, 117), tint(color, 58), tint(color, 3)),
                floatArrayOf(0f, .52f, 1f), Shader.TileMode.CLAMP)
        }
        graphMatrix.setScale(1f, bottom - top)
        graphMatrix.postTranslate(0f, top)
        shader.setLocalMatrix(graphMatrix)
        paint.color = Color.WHITE
        paint.shader = shader
        c.drawPath(area, paint)
        paint.shader = null
    }

    fun graphStroke(c: Canvas, path: Path, color: Int, width: Float, luminous: Boolean = false) {
        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        if (luminous) {
            paint.strokeWidth = width + 9f
            paint.color = tint(color, 24)
            c.drawPath(path, paint)
        }
        paint.strokeWidth = width + 3.2f
        paint.color = tint(color, if (luminous) 87 else 40)
        c.drawPath(path, paint)
        paint.strokeWidth = width
        paint.color = color
        c.drawPath(path, paint)
        paint.style = Paint.Style.FILL
        paint.strokeJoin = Paint.Join.MITER
    }

    fun enhancerTube(c: Canvas, x: Float, y: Float, width: Float, height: Float, amount: Float) {
        if (amount > 0f) {
            c.save()
            c.translate(x + width * .5f, y + height * .58f)
            c.scale(width * .68f, height * .56f)
            paint.color = Color.WHITE
            paint.alpha = (105f * amount).roundToInt()
            paint.shader = tubeHalo
            c.drawCircle(0f, 0f, 1f, paint)
            paint.shader = null
            c.restore()
        }
        image(c, "enhancer-kt88-cold.webp", x, y, width, height)
        if (amount > 0f) image(c, "enhancer-kt88-warm.webp", x, y, width, height,
            alpha = (255f * amount).roundToInt())
    }

    private val meterSource = Rect()
    private val meterAtlas by lazy { buildMeterAtlas() }

    fun meterLane(c: Canvas, x: Float, y: Float, height: Float, lit: Int, peak: Int) {
        val atlas = meterAtlas
        val cell = 20
        val top = 20 - lit
        fun slice(column: Int, first: Int, end: Int) {
            if (first >= end) return
            meterSource.set(column * 16, first * cell, (column + 1) * 16, end * cell)
            destination.set(x - 1.75f, y + first * height / 20f, x + 6.85f, y + end * height / 20f)
            paint.alpha = 255
            c.drawBitmap(atlas, meterSource, destination, paint)
        }
        slice(0, 0, top)
        slice(1, top, 20)
        if (peak > lit) slice(1, 20 - peak, 21 - peak)
    }

    private fun buildMeterAtlas(): Bitmap {
        val bitmap = Bitmap.createBitmap(32, 400, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val led = Paint(Paint.ANTI_ALIAS_FLAG)
        val colors = meterColors
        for (row in colors.indices) {
            val y = (19 - row) * 20f
            led.color = 0xff16252d.toInt()
            canvas.drawRoundRect(3.5f, y + 3f, 12.8f, y + 19.6f, 1.1f, 1.1f, led)
            val color = colors[row]
            val cx = 24.2f
            val halo = RadialGradient(0f, 0f, 1f,
                intArrayOf(tint(color, 155), tint(color, 70), tint(color, 0)),
                floatArrayOf(0f, .58f, 1f), Shader.TileMode.CLAMP)
            canvas.save()
            canvas.translate(cx, y + 10.5f)
            canvas.scale(8f, 10.4f)
            led.color = Color.WHITE
            led.shader = halo
            canvas.drawCircle(0f, 0f, 1f, led)
            led.shader = null
            canvas.restore()
            led.color = color
            canvas.drawRoundRect(19.5f, y + 3f, 28.8f, y + 19.6f, 1.1f, 1.1f, led)
            led.color = 0x5cffffff
            canvas.drawRect(20.5f, y + 4f, 27.8f, y + 6f, led)
        }
        return bitmap
    }

    private val glow = HashMap<Int, RadialGradient>()

    private fun bitmap(name: String) = images.getOrPut(name) {
        assets.open(name).use { requireNotNull(BitmapFactory.decodeStream(it)) { "Invalid artwork $name" } }
    }

    fun rect(c: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int) {
        paint.color = color
        c.drawRect(l, t, r, b, paint)
    }

    fun rounded(c: Canvas, l: Float, t: Float, r: Float, b: Float, radius: Float, color: Int) {
        paint.color = color
        c.drawRoundRect(l, t, r, b, radius, radius, paint)
    }

    fun line(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float = 1f) {
        paint.color = color
        paint.strokeWidth = width
        c.drawLine(x1, y1, x2, y2, paint)
    }

    fun text(c: Canvas, text: String, x: Float, y: Float, size: Float,
        color: Int = INK, align: Paint.Align = Paint.Align.CENTER, weight: Int = 500) {
        paint.color = color
        paint.textSize = size
        paint.textAlign = align
        paint.typeface = when (weight) { 600 -> semibold; 700 -> bold; else -> medium }
        c.drawText(text, x, y - (paint.ascent() + paint.descent()) * .5f, paint)
    }

    fun image(c: Canvas, name: String, x: Float, y: Float, w: Float, h: Float, fit: Boolean = true, alpha: Int = 255) {
        val bitmap = bitmap(name)
        if (fit) {
            val scale = min(w / bitmap.width, h / bitmap.height)
            val dx = (w - bitmap.width * scale) * .5f
            val dy = (h - bitmap.height * scale) * .5f
            destination.set(x + dx, y + dy, x + w - dx, y + h - dy)
        } else {
            destination.set(x, y, x + w, y + h)
        }
        paint.alpha = alpha
        c.drawBitmap(bitmap, null, destination, paint)
        paint.alpha = 255
    }

    fun eqFaceplate(c: Canvas, width: Float) {
        shade(c, texture, 0f, 44f, width, 393f)
        shade(c, fxRackShade, 0f, 44f, width, 393f)
        line(c, 0f, 44.5f, width, 44.5f, 0xff556068.toInt(), .8f)
    }

    fun background(c: Canvas, width: Float) {
        shade(c, texture, 0f, 0f, width, 393f)
        rect(c, 0f, 0f, width, 393f, 0xa90a0d0e.toInt())
        shade(c, headerShade, 0f, 0f, width, 44f)
        line(c, 0f, 42f, width, 42f, 0xff314149.toInt(), 1f)
        line(c, 0f, 43f, width, 43f, Color.BLACK, 1f)
    }

    fun strip(c: Canvas) = shade(c, stripShade, 0f, 0f, 116f, 349f)

    fun faderWell(c: Canvas, capY: Float) {
        image(c, "hardware-stereo/fader-pocket-original.png", 64f, 48f, 32f, 263f)
        rounded(c, 76f, 70f, 84f, 289f, 1.2f, 0xff07090a.toInt())
        shade(c, slotWall, 77f, 72f, 83f, 287f)
        line(c, 84f, 72f, 84f, 287f, 0xff535a5d.toInt(), .65f)
        line(c, 77f, 288f, 83f, 288f, 0xff454e53.toInt(), .7f)
        val lightTop = capY + 23f
        if (lightTop < 287f) {
            slotLightMatrix.setScale(1f, 287f - lightTop)
            slotLightMatrix.postTranslate(0f, lightTop)
            slotLight.setLocalMatrix(slotLightMatrix)
            shade(c, slotLight, 79f, lightTop, 81f, 287f)
        }
    }

    fun shade(c: Canvas, shader: Shader, l: Float, t: Float, r: Float, b: Float) {
        paint.color = Color.WHITE
        paint.shader = shader
        c.drawRect(l, t, r, b, paint)
        paint.shader = null
    }

    private val keyColors = HashMap<Int, ColorMatrixColorFilter>()

    fun key(c: Canvas, label: String, x: Float, y: Float, w: Float, h: Float, active: Boolean,
        style: String = "standard", accent: Int = Tone.GREEN.color) {
        val lit = active || style == "gain" || style == "fx"
        val cap = if (lit && accent == Tone.GREEN.color) "standard-on" else "standard-off"
        val filter = if (lit && cap == "standard-off") keyColors.getOrPut(accent) {
            ColorMatrixColorFilter(floatArrayOf(
                Color.red(accent) / 255f, 0f, 0f, 0f, 0f,
                0f, Color.green(accent) / 255f, 0f, 0f, 0f,
                0f, 0f, Color.blue(accent) / 255f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            ))
        } else null
        paint.colorFilter = filter
        image(c, "hardware-stereo/$cap.png", x, y, w, h, fit = style != "wide" && style != "long")
        paint.colorFilter = null
        val fit = style != "wide" && style != "long"
        val faceHeight = if (fit) destination.height() else h
        caption(c, label, x + w * .5f, y + h * .5f - faceHeight * .075f,
            if (label.length == 1) 14f else 10f,
            if (lit) 0xfff7f9fa.toInt() else 0xff181c1e.toInt(), destination.width() - 8f)
    }

    fun caption(c: Canvas, label: String, x: Float, y: Float, size: Float, color: Int,
        availableWidth: Float = Float.POSITIVE_INFINITY) {
        if (label.isEmpty()) return
        paint.color = color
        paint.textSize = size
        paint.textAlign = Paint.Align.LEFT
        paint.typeface = bold
        val advance = paint.measureText(label)
        if (advance > availableWidth && availableWidth > 0f) {
            paint.textSize = size * availableWidth / advance
        }
        paint.getTextBounds(label, 0, label.length, captionBounds)
        c.drawText(label, x - captionBounds.exactCenterX(), y - captionBounds.exactCenterY(), paint)
    }

    fun handle(c: Canvas, x: Float, y: Float, color: Int, label: String, active: Boolean, pressed: Boolean) {
        val radius = if (pressed) 27f else if (active) 22f else 15f
        c.save()
        c.translate(x, y)
        c.scale(radius, radius)
        paint.color = Color.WHITE
        paint.shader = glow.getOrPut(color) {
            RadialGradient(0f, 0f, 1f, intArrayOf(tint(color, 100), tint(color, 39), tint(color, 0)),
                floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
        }
        c.drawCircle(0f, 0f, 1f, paint)
        paint.shader = null
        c.restore()
        paint.color = tint(color, if (active) 210 else 92)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = if (active) 1.3f else .75f
        c.drawCircle(x, y, radius - 1f, paint)
        paint.style = Paint.Style.FILL
        val core = if (active) 11.5f else 10f
        paint.color = if (active) mixColor(color, Color.WHITE, .25f) else color
        c.drawCircle(x, y, core, paint)
        paint.style = Paint.Style.STROKE
        paint.color = 0xffdfedf2.toInt()
        paint.strokeWidth = if (active) 1.9f else .8f
        c.drawCircle(x, y, core, paint)
        paint.style = Paint.Style.FILL
        text(c, label, x, y, 10f, 0xff142126.toInt(), weight = 700)
    }

    fun tint(color: Int, alpha: Int) = (color and 0x00ffffff) or (alpha shl 24)
}

internal class StereoMeter {
    private val held = IntArray(2)
    private val release = LongArray(2)
    private val db = FloatArray(2) { -120f }
    fun clear() {
        held.fill(0)
        release.fill(0)
        db.fill(-120f)
    }

    fun observe(left: Float, right: Float, now: Long) {
        db[0] = left
        db[1] = right
        for (lane in 0..1) {
            val value = cells(db[lane])
            if (value >= held[lane]) {
                held[lane] = value
                release[lane] = now + 850
            } else if (now >= release[lane]) {
                val steps = 1 + ((now - release[lane]) / 120).toInt()
                held[lane] = (held[lane] - steps).coerceAtLeast(value)
                release[lane] += steps * 120L
            }
        }
    }

    private fun cells(value: Float) = ((value.roundToInt() + 60).coerceIn(0, 60) * 20 + 30) / 60

    fun housing(c: Canvas, h: Hardware, x: Float, y: Float) {
        h.rounded(c, x, y, x + 59.387f, y + 263, 4.24f, Color.BLACK)
        h.rounded(c, x + .8f, y + .8f, x + 58.58f, y + 262.2f, 3.5f, 0xff0a1013.toInt())
        h.rounded(c, x + 1f, y + 1f, x + 32f, y + 262f, 3.5f, Color.BLACK)
        h.rounded(c, x + 1.8f, y + 1.8f, x + 31.2f, y + 261.2f, 3.2f, 0xff091116.toInt())
        lane(c, h, x + 7.6f, y + 15.9f, 235f, 0)
        lane(c, h, x + 18.6f, y + 15.9f, 235f, 1)
        for (i in 0..5) {
            val mark = y + 15.7f + i * 47f
            h.line(c, x + 34, mark, x + 38, mark, 0xff9cb8c2.toInt(), .8f)
            h.text(c, scale[i], x + 53, mark, 7.64f, 0xffc0d3db.toInt(), Paint.Align.RIGHT)
        }
    }

    fun lane(c: Canvas, h: Hardware, x: Float, y: Float, height: Float, side: Int) {
        val lit = cells(db[side])
        val peak = held[side]
        val clipping = db[side] >= -.1f
        if (clipping) h.rounded(c, x - 2f, y - 11.2f, x + 7.1f, y - 3.6f, 1.3f, 0x66ff4d26)
        h.rounded(c, x - 1.3f, y - 10.4f, x + 6.4f, y - 4.4f, .8f, 0xff58332f.toInt())
        h.rounded(c, x -.55f, y - 9.65f, x + 5.65f, y - 5.15f, .6f,
            if (clipping) 0xffff462a.toInt() else 0xff221b1c.toInt())
        h.meterLane(c, x, y, height, lit, peak)
    }

    fun maxDb(): Float = maxOf(db[0], db[1])

    private companion object {
        val scale = arrayOf("0", "−12", "−24", "−36", "−48", "−60")
    }
}

private val meterRamp = intArrayOf(
    0xff087146.toInt(), 0xff12a757.toInt(), 0xff46df42.toInt(), 0xffa5ee30.toInt(),
    0xffe3e522.toInt(), 0xffffa627.toInt(), 0xffff6230.toInt(), 0xfff92d30.toInt()
)
private val meterColors = IntArray(20) { i ->
    val p = i.toFloat() / 19 * (meterRamp.size - 1)
    val a = meterRamp[p.toInt()]
    val b = meterRamp[(p.toInt() + 1).coerceAtMost(meterRamp.lastIndex)]
    val mix = p - p.toInt()
    fun mixChannel(q: Int, r: Int) = (q + (r - q) * mix).roundToInt()
    Color.rgb(mixChannel(Color.red(a), Color.red(b)), mixChannel(Color.green(a), Color.green(b)),
        mixChannel(Color.blue(a), Color.blue(b)))
}
