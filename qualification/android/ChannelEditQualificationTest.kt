package com.arsonplay.mixer

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChannelEditQualificationTest {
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
                    view.draw(canvas)
                    context.openFileOutput("channel-edit.png", 0).use {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    fun tap(x: Float, y: Float) {
                        val timestamp = SystemClock.uptimeMillis()
                        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                            val event = MotionEvent.obtain(timestamp, timestamp, action, x, y, 0)
                            view.onTouchEvent(event)
                            event.recycle()
                        }
                        view.draw(canvas)
                    }
                    tap(480f, 115f)
                    assertEquals(Page.EQ, state.page)
                    assertEquals(channel.id, state.channel.id)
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
                    tap(837f, 22f)
                    assertEquals(Page.EDIT, state.page)
                    tap(360f, 380f)
                    assertEquals("ch2", state.channel.id)
                    tap(480f, 115f)
                    assertEquals(Page.EQ, state.page)
                    assertEquals("ch2", state.channel.id)
                } finally {
                    view.dispose()
                }
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
