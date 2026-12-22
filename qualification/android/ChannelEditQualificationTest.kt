package com.arsonplay.mixer

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChannelEditQualificationTest {
    @Test fun recallsSceneWithoutOverwritingSafeChannelPatchOrNavigation() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        instrument.runOnMainSync {
            val base = instrument.targetContext
            val context = object : android.content.ContextWrapper(base) {
                override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences =
                    base.getSharedPreferences("scene-qualification", mode)
            }
            val prefs = context.getSharedPreferences("scene-qualification", 0)
            prefs.edit().clear().commit()
            val state = MixerState(context)
            state.channels[0].level = -18f
            state.channels[1].level = -21f
            state.outputPatch = 5
            state.saveSnapshot(1, "Soundcheck")
            state.outputPatch = 0
            state.channels[0].level = -6f
            state.channels[1].level = -4f
            state.selected = 1
            state.safeChannels.add(state.channels[0].id)
            state.recallSnapshot(1)
            assertEquals(-6f, state.channels[0].level, 0f)
            assertEquals(-21f, state.channels[1].level, 0f)
            assertEquals(0, state.outputPatch)
            assertEquals(1, state.selected)
            assertEquals(1, state.activeScene)
            assertEquals("Soundcheck", state.sceneName(1))
            val saved = state.exportSession()
            assertTrue(state.importSession(saved))
            assertTrue(state.channels[0].id in state.safeChannels)
            assertTrue(state.protectOutput)
            state.protectOutput = false
            state.recallSnapshot(1)
            assertEquals(5, state.outputPatch)
        }
    }

    @Test fun twoFadersContinueIndependentlyWhenFirstFingerLifts() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val activity = instrument.startActivitySync(
            Intent(instrument.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        try {
            instrument.runOnMainSync {
                val state = MixerState(activity)
                state.page = Page.MIX
                state.bank = 0
                state.viewGroup = -1
                val view = MixerView(activity, state)
                try {
                    view.layout(0, 0, 873, 393)
                    view.draw(Canvas(Bitmap.createBitmap(873, 393, Bitmap.Config.ARGB_8888)))
                    val down = SystemClock.uptimeMillis()
                    fun send(action: Int, vararg points: Triple<Int, Float, Float>) {
                        val props = points.map { (id, _, _) -> MotionEvent.PointerProperties().apply {
                            this.id = id
                            toolType = MotionEvent.TOOL_TYPE_FINGER
                        } }.toTypedArray()
                        val coords = points.map { (_, x, y) -> MotionEvent.PointerCoords().apply {
                            this.x = x
                            this.y = y
                            pressure = 1f
                            size = .1f
                        } }.toTypedArray()
                        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, points.size,
                            props, coords, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
                        view.onTouchEvent(event)
                        event.recycle()
                    }
                    send(MotionEvent.ACTION_DOWN, Triple(0, 92f, 144f))
                    send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                        Triple(0, 92f, 144f), Triple(1, 218f, 160f))
                    val first = state.channels[0].level
                    val second = state.channels[1].level
                    send(MotionEvent.ACTION_MOVE, Triple(0, 92f, 240f), Triple(1, 218f, 265f))
                    assertTrue(state.channels[0].level < first)
                    assertTrue(state.channels[1].level < second)
                    send(MotionEvent.ACTION_POINTER_UP, Triple(0, 92f, 240f), Triple(1, 218f, 265f))
                    val released = state.channels[0].level
                    val held = state.channels[1].level
                    send(MotionEvent.ACTION_MOVE, Triple(1, 218f, 290f))
                    send(MotionEvent.ACTION_UP, Triple(1, 218f, 290f))
                    assertEquals(released, state.channels[0].level, 0f)
                    assertTrue(state.channels[1].level < held)
                } finally {
                    view.dispose()
                }
            }
        } finally {
            instrument.runOnMainSync { activity.finish() }
        }
    }

    @Test fun opensChannelProcessingFromBothGraphs() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        try {
            instrumentation.runOnMainSync {
                val state = MixerState(activity)
                state.page = Page.EDIT
                state.selected = 0
                state.editingMain = false
                val channel = state.channel
                channel.eqOn = true
                channel.compOn = true
                channel.bands[0].db = 8f
                channel.bands[1].db = -5f
                channel.comp[0] = -36f
                channel.bands[3].db = 4f
                channel.highPass = 80f
                channel.deEsser = true
                val saved = state.exportSession()
                channel.highPass = 0f
                channel.deEsser = false
                assertTrue(!state.importSession("{}"))
                assertEquals(0f, channel.highPass, 0f)
                assertTrue(state.importSession(saved))
                assertEquals(80f, channel.highPass, 0f)
                assertEquals(4f, channel.bands[3].db, 0f)
                assertTrue(channel.deEsser)
                val view = MixerView(activity, state)
                try {
                    val bitmap = Bitmap.createBitmap(873, 393, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bitmap)
                    view.layout(0, 0, bitmap.width, bitmap.height)
                    state.page = Page.MIX
                    view.refresh()
                    view.draw(canvas)
                    context.openFileOutput("mixer-polish.png", 0).use {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    state.page = Page.EDIT
                    view.refresh()
                    view.draw(canvas)
                    context.openFileOutput("channel-edit.png", 0).use {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    fun touch(action: Int, x: Float, y: Float) {
                        val timestamp = SystemClock.uptimeMillis()
                        val event = MotionEvent.obtain(timestamp, timestamp, action, x, y, 0)
                        view.onTouchEvent(event)
                        event.recycle()
                    }
                    fun tap(x: Float, y: Float) {
                        touch(MotionEvent.ACTION_DOWN, x, y)
                        touch(MotionEvent.ACTION_UP, x, y)
                        view.draw(canvas)
                    }
                    tap(480f, 115f)
                    assertEquals(Page.EQ, state.page)
                    assertEquals(channel.id, state.channel.id)
                    fun slide(x: Float, y: Float, toX: Float, toY: Float) {
                        touch(MotionEvent.ACTION_DOWN, x, y)
                        touch(MotionEvent.ACTION_MOVE, toX, toY)
                        touch(MotionEvent.ACTION_UP, toX, toY)
                        view.draw(canvas)
                    }
                    slide(169f, 219f, 214f, 219f) // HPF 80 Hz
                    assertTrue(channel.highPass > 100f)
                    slide(647f, 219f, 591f, 219f) // LPF from its off marker
                    assertTrue(channel.lowPass in 6000f..10000f)
                    slide(664f, 197f, 630f, 161f) // Band 5
                    assertTrue(channel.bands[4].db > 3f)
                    val fifth = channel.bands[4]
                    val hz = fifth.hz
                    val db = fifth.db
                    val originalQ = fifth.q
                    fun twoFingers(action: Int, first: Float, second: Float) {
                        val time = SystemClock.uptimeMillis()
                        val pointers = Array(2) { index -> MotionEvent.PointerProperties().apply {
                            id = index * 3
                            toolType = MotionEvent.TOOL_TYPE_FINGER
                        } }
                        val coords = Array(2) { index -> MotionEvent.PointerCoords().apply {
                            x = if (index == 0) first else second
                            y = 120f
                            pressure = 1f
                        } }
                        val event = MotionEvent.obtain(time, time, action, 2, pointers, coords, 0, 0,
                            1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
                        view.onTouchEvent(event)
                        event.recycle()
                    }
                    touch(MotionEvent.ACTION_DOWN, 330f, 120f)
                    twoFingers(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 330f, 510f)
                    twoFingers(MotionEvent.ACTION_MOVE, 368f, 472f)
                    assertTrue(fifth.q > originalQ * 1.5f)
                    twoFingers(MotionEvent.ACTION_MOVE, 288f, 552f)
                    assertTrue(fifth.q < originalQ)
                    twoFingers(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 288f, 552f)
                    touch(MotionEvent.ACTION_MOVE, 460f, 260f)
                    touch(MotionEvent.ACTION_UP, 460f, 260f)
                    assertEquals(hz, fifth.hz, 0f)
                    assertEquals(db, fifth.db, 0f)
                    view.draw(canvas)
                    slide(581f, 256f, 604f, 256f) // DS focus
                    assertTrue(channel.deEsserFrequency > 7200f)
                    tap(692f, 370f)
                    assertEquals(9, state.band)
                    slide(594f, 197f, 613f, 155f)
                    assertTrue(channel.bands[9].db > 5f)
                    val peq = state.exportSession()
                    channel.bands[9].db = 0f
                    channel.bands[4].db = 0f
                    channel.deEsserFrequency = DS_DEFAULT_HZ
                    assertTrue(state.importSession(peq))
                    assertTrue(channel.bands[9].db > 5f)
                    assertTrue(channel.bands[4].db > 3f)
                    assertTrue(channel.deEsserFrequency > 7200f)
                    context.openFileOutput("peq-touch.png", 0).use {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    // Two bands at the exact same point can both be selected without moving either.
                    val topBand = channel.bands[9]
                    val underlyingBand = channel.bands[4]
                    underlyingBand.hz = topBand.hz
                    underlyingBand.db = topBand.db
                    tap(837f, 22f)
                    tap(480f, 115f)
                    val nodeX = 31f + 657f * kotlin.math.log10(topBand.hz / 20f) / 3f
                    val nodeY = 329f - 264f * (topBand.db + 18f) / 36f
                    val before = state.band
                    val unchanged = topBand.copy()
                    tap(nodeX, nodeY)
                    assertTrue(state.band in listOf(4, 9) && before != state.band)
                    tap(nodeX, nodeY)
                    assertEquals(before, state.band)
                    assertEquals(unchanged, topBand)
                    tap(837f, 22f)
                    assertEquals(Page.EDIT, state.page)
                    tap(480f, 260f)
                    assertEquals(Page.COMP, state.page)
                    tap(837f, 22f)
                    assertEquals(Page.EDIT, state.page)
                    tap(800f, 320f)
                    assertEquals(Page.CHANNEL_FX, state.page)
                    assertEquals(channel.id, state.channel.id)
                    tap(833f, 88f)
                    assertTrue(channel.sendMute[4])
                    assertTrue(!channel.mute)
                    val sendLevel = channel.fx[0]
                    tap(164f, 88f)
                    assertEquals(Page.FX_EDIT, state.page)
                    assertEquals(0, state.fxBus)
                    val fxLayout = FxPhoneLayout.resolve(873f)
                    val reverbTime = state.fxTime[0]
                    val knob = fxLayout.parameterX(0, 3)
                    touch(MotionEvent.ACTION_DOWN, knob, 217f)
                    assertEquals(reverbTime, state.fxTime[0], 0f)
                    touch(MotionEvent.ACTION_MOVE, knob, 189f)
                    touch(MotionEvent.ACTION_UP, knob, 189f)
                    view.draw(canvas)
                    assertTrue(state.fxTime[0] > reverbTime)
                    val decay = fxLayout.parameterX(1, 3)
                    val originalDecay = state.fxShape[0]
                    tap(decay, 314f)
                    val dialog = WindowInspector.getGlobalWindowViews().last {
                        it.findViewById<View>(android.R.id.button1) != null
                    }
                    val field = requireNotNull(numericField(dialog))
                    val apply = dialog.findViewById<View>(android.R.id.button1)
                    field.setText("9.00")
                    apply.performClick()
                    assertEquals(originalDecay, state.fxShape[0], 0f)
                    assertTrue(field.error != null)
                    field.setText("2.00")
                    apply.performClick()
                    assertEquals(.35f, state.fxShape[0], .0001f)
                    view.draw(canvas)
                    assertEquals(sendLevel, channel.fx[0], 0f)
                    assertTrue(channel.sendMute[4])
                    context.openFileOutput("fx-reverb.png", 0).use {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    tap(fxLayout.left + fxLayout.tabWidth * 1.5f, 70f)
                    assertEquals(PONG_BUS, state.fxBus)
                    context.openFileOutput("fx-edit.png", 0).use {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    val compact = Bitmap.createBitmap(480, 393, Bitmap.Config.ARGB_8888)
                    view.layout(0, 0, compact.width, compact.height)
                    view.draw(Canvas(compact))
                    context.openFileOutput("fx-compact.png", 0).use {
                        assertTrue(compact.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    view.layout(0, 0, bitmap.width, bitmap.height)
                    view.draw(canvas)
                    tap(837f, 22f)
                    assertEquals(Page.CHANNEL_FX, state.page)
                    assertEquals(channel.id, state.channel.id)
                    tap(837f, 22f)
                    assertEquals(Page.EDIT, state.page)
                    tap(360f, 380f)
                    assertEquals("ch2", state.channel.id)
                    tap(480f, 115f)
                    assertEquals(Page.EQ, state.page)
                    assertEquals("ch2", state.channel.id)
                    tap(837f, 22f)
                    tap(178f, 377f)
                    assertTrue(state.editingMain)
                    tap(462f, 232f)
                    assertTrue(state.enhancerOn)
                    fun tubeRed() = (260..352 step 4).sumOf { y ->
                        (165..280 step 4).sumOf { x -> android.graphics.Color.red(bitmap.getPixel(x, y)) }
                    }
                    val initialGlow = tubeRed()
                    val amount = state.enhancer[0]
                    val knobX = 403f
                    touch(MotionEvent.ACTION_DOWN, knobX, 303f)
                    assertEquals(amount, state.enhancer[0], 0f)
                    touch(MotionEvent.ACTION_MOVE, knobX, 284f)
                    touch(MotionEvent.ACTION_UP, knobX, 284f)
                    assertTrue(state.enhancer[0] > amount)
                    view.draw(canvas)
                    assertTrue(tubeRed() > initialGlow)
                    val meterBitmap = Bitmap.createBitmap(220, 282, Bitmap.Config.ARGB_8888)
                    val meterCanvas = Canvas(meterBitmap)
                    val meterHardware = Hardware(activity)
                    meterCanvas.drawColor(0xff151d21.toInt())
                    val meter = StereoMeter()
                    meter.housing(meterCanvas, meterHardware, 5f, 9f)
                    meter.observe(-21f, -9f, 1000)
                    meter.housing(meterCanvas, meterHardware, 77f, 9f)
                    meter.observe(0f, -4f, 1010)
                    meter.housing(meterCanvas, meterHardware, 149f, 9f)
                    assertTrue(android.graphics.Color.green(meterBitmap.getPixel(86, 246)) >
                        android.graphics.Color.green(meterBitmap.getPixel(14, 246)))
                    context.openFileOutput("meter-glow.png", 0).use {
                        assertTrue(meterBitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    context.openFileOutput("main-graphs.png", 0).use {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    for ((page, x, y) in listOf(Triple(Page.EQ, 310f, 120f), Triple(Page.COMP, 674f, 120f),
                        Triple(Page.ENHANCER, 310f, 290f), Triple(Page.LIMITER, 674f, 290f))) {
                        tap(x, y)
                        assertEquals(page, state.page)
                        assertTrue(state.editingMain)
                        if (page == Page.ENHANCER) {
                            assertEquals(.65f, requireNotNull(NativeAudio.enhancerPreset(1))[0], .0001f)
                            tap(791f, 80f)
                            assertTrue(!state.enhancerOn)
                            tap(791f, 80f)
                            assertTrue(state.enhancerOn)
                            tap(544f, 80f)
                            assertEquals(.72f, state.enhancer[0], .0001f)
                            context.openFileOutput("main-enhancer.png", 0).use {
                                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                            }
                            val savedMain = state.exportSession()
                            state.enhancerOn = false
                            assertTrue(state.importSession(savedMain))
                            assertTrue(state.enhancerOn)
                        }
                        tap(837f, 22f)
                        assertEquals(Page.EDIT, state.page)
                    }
                    state.page = Page.SONKU
                    state.editingMain = false
                    view.refresh()
                    view.draw(canvas)
                    tap(840f, 62f)
                    assertTrue(state.browserSonKuOn)
                    assertTrue(!state.sonKuOn)
                    tap(660f, 111f)
                    assertTrue(!state.browserSonKu.orbit)
                    tap(660f, 111f)
                    assertTrue(state.browserSonKu.orbit)
                    tap(678f, 167f)
                    assertEquals(1, state.browserSonKu.room)
                    tap(685f, 206f)
                    assertTrue(state.browserSonKu[SonKuDial.DISTANCE] < 2.7f)
                    val spatial = state.exportSession()
                    state.browserSonKu.selectPreset(0)
                    assertTrue(state.importSession(spatial))
                    assertEquals(1, state.browserSonKu.room)
                    state.browserSonKu.selectPreset(0)
                    view.draw(canvas)
                    context.openFileOutput("browser-sonku.png", 0).use {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    val phone = Bitmap.createBitmap(568, 393, Bitmap.Config.ARGB_8888)
                    view.layout(0, 0, phone.width, phone.height)
                    view.draw(Canvas(phone))
                    context.openFileOutput("browser-sonku-compact.png", 0).use {
                        assertTrue(phone.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    phone.recycle()
                } finally {
                    view.dispose()
                }
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun numericField(view: View): EditText? {
        if (view is EditText) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                numericField(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

}
