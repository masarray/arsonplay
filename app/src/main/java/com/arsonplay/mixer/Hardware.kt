package com.arsonplay.mixer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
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
    private val slotShade = LinearGradient(0f, 75f, 0f, 284f,
        intArrayOf(0xff070a0b.toInt(), 0xff101516.toInt(), 0xff917245.toInt(), 0xff16272d.toInt(), 0xff061922.toInt()),
        floatArrayOf(0f, .42f, .62f, .82f, 1f), Shader.TileMode.CLAMP)
    private val fxFace = LinearGradient(0f, 92f, 0f, 333f,
        0xff41464a.toInt(), 0xff262a2d.toInt(), Shader.TileMode.CLAMP)
    private val fxGlass = LinearGradient(0f, 0f, 0f, 30f,
        0xff254654.toInt(), 0xff132630.toInt(), Shader.TileMode.CLAMP)
    private val fxKnobBody by lazy(::renderFxKnobBody)

    private fun renderFxKnobBody(): Bitmap {
        // Bake the machining and lighting once. The arc and pointer are drawn live.
        val size = 256
        val extent = 1.16f
        val body = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(body)
        val finish = Paint(Paint.ANTI_ALIAS_FLAG)
        c.translate(size / 2f, size / 2f)
        c.scale(size / (2f * extent), size / (2f * extent))

        fun surface(radius: Float, shader: Shader, x: Float = 0f, y: Float = 0f) {
            finish.color = Color.WHITE
            finish.shader = shader
            c.drawCircle(x, y, radius, finish)
            finish.shader = null
        }

        surface(1.02f, RadialGradient(.035f, .13f, 1.02f,
            intArrayOf(0xb0000000.toInt(), 0x83000000.toInt(), 0x26000000, Color.TRANSPARENT),
            floatArrayOf(0f, .73f, .91f, 1f), Shader.TileMode.CLAMP), .035f, .13f)
        finish.color = 0xff0c1013.toInt()
        c.drawCircle(0f, .045f, .87f, finish)

        surface(.855f, SweepGradient(0f, 0f, intArrayOf(
            0xff39444c.toInt(), 0xff7d8c93.toInt(), 0xff252d33.toInt(), 0xff13181c.toInt(),
            0xff687882.toInt(), 0xffafbac0.toInt(), 0xff414d54.toInt(), 0xff39444c.toInt()),
            floatArrayOf(0f, .17f, .29f, .43f, .62f, .69f, .84f, 1f)))
        finish.color = 0xff151b20.toInt()
        c.drawCircle(0f, 0f, .79f, finish)
        surface(.765f, SweepGradient(0f, 0f, intArrayOf(
            0xff313940.toInt(), 0xff505b63.toInt(), 0xff252c33.toInt(), 0xff2d363c.toInt(),
            0xff6c7880.toInt(), 0xff384149.toInt(), 0xff46515a.toInt(), 0xff313940.toInt()),
            floatArrayOf(0f, .13f, .28f, .46f, .63f, .78f, .9f, 1f)))
        surface(.765f, RadialGradient(-.21f, -.42f, 1.14f,
            intArrayOf(0x36d5e2e7, Color.TRANSPARENT, 0x7c070a0d),
            floatArrayOf(0f, .58f, 1f), Shader.TileMode.CLAMP))

        finish.style = Paint.Style.STROKE
        finish.strokeWidth = .004f
        for (i in 1..104) {
            // Vary the catch light so adjacent cuts do not form a regular pinstripe.
            val radius = i * .0073f
            val alpha = 10 + i * 73 % 21
            finish.color = if (i % 3 == 0) Color.argb(alpha, 205, 223, 231)
                else Color.argb(alpha, 5, 8, 12)
            c.drawCircle(0f, 0f, radius, finish)
        }
        return body
    }

    fun fxPanel(c: Canvas, left: Float, right: Float) {
        rounded(c, left - 1f, 46f, right + 1f, 388f, 5f, 0xff0a0c0d.toInt())
        rect(c, left, 49f, right, 91f, 0xff20272c.toInt())
        shade(c, fxFace, left, 92f, right, 332f)
        c.save()
        c.translate(left, 332f)
        shade(c, fxGlass, 0f, 0f, right - left, 30f)
        c.restore()
        rect(c, left, 362f, right, 385f, 0xff2a3034.toInt())
        line(c, left, 92f, right, 92f, 0xff686e72.toInt())
        line(c, left, 332f, right, 332f, 0xff477180.toInt())
    }

    fun fxKnob(c: Canvas, x: Float, y: Float, radius: Float, amount: Float, accent: Int) {
        c.save()
        c.translate(x, y)
        c.scale(radius, radius)
        val body = fxKnobBody
        destination.set(-1.16f, -1.16f, 1.16f, 1.16f)
        paint.alpha = 255
        c.drawBitmap(body, null, destination, paint)

        // Canvas angles start at the right. Match the pointer's lower-left zero stop.
        val start = 135f
        val sweep = 270f * amount
        val ring = 1.015f
        fun arc(length: Float, width: Float, color: Int) {
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = width
            paint.color = color
            c.drawArc(-ring, -ring, ring, ring, start, length, false, paint)
        }
        arc(270f, .078f, 0xff161c20.toInt())
        arc(270f, .032f, 0xff50606a.toInt())
        if (sweep > 0f) {
            arc(sweep, .13f, tint(accent, 18))
            arc(sweep, .088f, tint(accent, 55))
            arc(sweep, .038f, accent)
        }
        paint.style = Paint.Style.FILL
        paint.strokeCap = Paint.Cap.BUTT

        c.rotate(225f + sweep)
        rounded(c, -.052f, -.736f, .052f, -.488f, .04f, 0x9706090c.toInt())
        rounded(c, -.029f, -.71f, .029f, -.512f, .026f, accent)
        rounded(c, -.012f, -.692f, .012f, -.546f, .012f, 0xffe4fbff.toInt())
        c.restore()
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

    fun image(c: Canvas, name: String, x: Float, y: Float, w: Float, h: Float, fit: Boolean = true) {
        val bitmap = bitmap(name)
        if (fit) {
            val scale = min(w / bitmap.width, h / bitmap.height)
            val dx = (w - bitmap.width * scale) * .5f
            val dy = (h - bitmap.height * scale) * .5f
            destination.set(x + dx, y + dy, x + w - dx, y + h - dy)
        } else {
            destination.set(x, y, x + w, y + h)
        }
        paint.alpha = 255
        c.drawBitmap(bitmap, null, destination, paint)
    }

    fun background(c: Canvas, width: Float) {
        shade(c, texture, 0f, 0f, width, 393f)
        rect(c, 0f, 0f, width, 393f, 0xa90a0d0e.toInt())
        shade(c, headerShade, 0f, 0f, width, 44f)
    }

    fun strip(c: Canvas) = shade(c, stripShade, 0f, 0f, 116f, 349f)

    fun rail(c: Canvas) = shade(c, slotShade, 82.5f, 75f, 87.5f, 284f)

    fun shade(c: Canvas, shader: Shader, l: Float, t: Float, r: Float, b: Float) {
        paint.color = Color.WHITE
        paint.shader = shader
        c.drawRect(l, t, r, b, paint)
        paint.shader = null
    }

    fun key(c: Canvas, label: String, x: Float, y: Float, w: Float, h: Float, active: Boolean,
        style: String = "standard", ink: Int? = null) {
        val status = if (active) "on" else "off"
        val path = if (style == "gain" || style == "fx") "$style-on" else "$style-$status"
        image(c, "hardware-stereo/$path.png", x, y, w, h)
        val lightText = active || style == "wide" || style == "long"
        text(c, label, x + w / 2, y + h / 2 - .5f, if (label.length == 1) 14f else 10f,
            ink ?: if (lightText) 0xfff6f7f5.toInt() else 0xff181c1e.toInt(), weight = 600)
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
        paint.color = color
        c.drawCircle(x, y, 10f, paint)
        paint.style = Paint.Style.STROKE
        paint.color = 0xffdfedf2.toInt()
        paint.strokeWidth = .8f
        c.drawCircle(x, y, 10f, paint)
        paint.style = Paint.Style.FILL
        text(c, label, x, y, 10f, 0xff142126.toInt(), weight = 700)
    }

    fun tint(color: Int, alpha: Int) = (color and 0x00ffffff) or (alpha shl 24)
}

internal class StereoMeter {
    private val held = IntArray(2)
    private val release = LongArray(2)
    private val db = FloatArray(2) { -120f }
    private val ramp = intArrayOf(
        0xff087146.toInt(), 0xff12a757.toInt(), 0xff46df42.toInt(), 0xffa5ee30.toInt(),
        0xffe3e522.toInt(), 0xffffa627.toInt(), 0xffff6230.toInt(), 0xfff92d30.toInt()
    )
    private val colors = IntArray(20) { i ->
        val p = i.toFloat() / 19 * (ramp.size - 1)
        val a = ramp[p.toInt()]
        val b = ramp[(p.toInt() + 1).coerceAtMost(ramp.lastIndex)]
        val mix = p - p.toInt()
        fun mixChannel(q: Int, r: Int) = (q + (r - q) * mix).roundToInt()
        Color.rgb(mixChannel(Color.red(a), Color.red(b)), mixChannel(Color.green(a), Color.green(b)),
            mixChannel(Color.blue(a), Color.blue(b)))
    }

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
        val pitch = height / 20
        h.rounded(c, x - 1.3f, y - 10.4f, x + 6.4f, y - 4.4f, .8f, 0xff58332f.toInt())
        h.rounded(c, x -.55f, y - 9.65f, x + 5.65f, y - 5.15f, .6f,
            if (db[side] >= -.1f) 0xffff462a.toInt() else 0xff221b1c.toInt())
        for (row in 0 until 20) {
            val bottom = y + height - row * pitch
            val on = row < lit || row == peak - 1
            val color = if (on) colors[row] else 0xff16252d.toInt()
            h.rect(c, x, bottom - pitch + 1.65f, x + 5.09f, bottom, color)
            h.rect(c, x, bottom - pitch + 1.65f, x + .78f, bottom, 0x56000000)
            h.rect(c, x + 4.4f, bottom - pitch + 1.65f, x + 5.09f, bottom, 0x5a000000)
            h.rect(c, x + .8f, bottom - pitch + 2.25f, x + 4.4f, bottom - pitch + 3.05f,
                if (on) 0x25ffffff else 0x0cffffff)
        }
    }

    private companion object {
        val scale = arrayOf("0", "−12", "−24", "−36", "−48", "−60")
    }
}
