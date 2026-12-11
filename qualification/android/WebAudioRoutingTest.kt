package com.arsonplay.mixer

import android.os.SystemClock
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max

@RunWith(AndroidJUnit4::class)
class WebAudioRoutingTest {
    @Test fun htmlVideoRoutesThroughNativeMixer() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val origin="https://appassets.androidplatform.net"
        val params=FloatArray(13*26+20)
        val ruby=12*26
        val main=13*26
        params[ruby]=6f; params[ruby+1]=1f
        params[ruby+2]=1f; params[ruby+3]=1f; params[main]=1f
        val peaks=FloatArray(28)
        val received=AtomicInteger()
        val error=AtomicReference<String?>(null)
        var view: WebView?=null
        fun until(label:String, test:()->Boolean) {
            val end=SystemClock.elapsedRealtime()+15000
            while(SystemClock.elapsedRealtime()<end) {
                error.get()?.let { fail(it) }
                if(test()) return
                SystemClock.sleep(80)
            }
            fail(label+" blocks="+received.get())
        }
        fun peak():Float {
            NativeAudio.readPeaks(peaks,false)
            return max(peaks[26],peaks[27])
        }
        try {
            assertTrue(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER))
            assertTrue(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER))
            NativeAudio.setSonKuEnabled(false)
            NativeAudio.setMediaPlaying(false)
            NativeAudio.resetMedia()
            assertEquals(0,NativeAudio.open(-1,0,false,false))
            NativeAudio.apply(params)
            NativeAudio.startBrowserPcm()
            inst.runOnMainSync {
                val loader=WebViewAssetLoader.Builder().addPathHandler("/assets/",
                    WebViewAssetLoader.AssetsPathHandler(inst.context)).build()
                val scratch=ByteBuffer.allocateDirect(2048*8).order(ByteOrder.nativeOrder())
                view=WebView(inst.targetContext).also { web ->
                    web.settings.javaScriptEnabled=true
                    web.settings.mediaPlaybackRequiresUserGesture=false
                    web.webViewClient=object:WebViewClient(){
                        override fun shouldInterceptRequest(v:WebView, req:WebResourceRequest):WebResourceResponse? =
                            loader.shouldInterceptRequest(req.url)
                    }
                    WebViewCompat.addWebMessageListener(web,"ArSonPCM",setOf(origin)) { _, msg, source, top, reply ->
                        if(!top || source.toString()!=origin) return@addWebMessageListener
                        if(msg.type==WebMessageCompat.TYPE_STRING){
                            msg.data?.takeIf{it.startsWith("error:")}?.let{error.set(it)}
                            return@addWebMessageListener
                        }
                        val bytes=msg.arrayBuffer
                        if(bytes.size!=4+2048*8){error.set("Invalid PCM block");return@addWebMessageListener}
                        val rate=ByteBuffer.wrap(bytes,0,4).order(ByteOrder.LITTLE_ENDIAN).int
                        if(rate !in 8000..192000){error.set("Invalid PCM rate");return@addWebMessageListener}
                        if(NativeAudio.pendingBrowserPcm()<=4096){
                            scratch.clear()
                            scratch.put(bytes,4,2048*8)
                            val accepted=NativeAudio.pushBrowserPcm(scratch,2048,rate)
                            if(accepted==2048)received.incrementAndGet()
                            else if(accepted!=0)error.set("Unexpected partial browser packet")
                        }
                        reply.postMessage("ack")
                    }
                    web.loadUrl("$origin/assets/routing.html")
                }
            }
            var base=0f
            until("HTML video did not feed native mixer") {
                val p=peak()
                base=max(base,p)
                received.get()>8 && p>.02f && max(peaks[24],peaks[25])>.02f
            }
            // 1 kHz fixture: native parametric EQ cuts the tone by 12 dB.
            params[main+1]=1f
            for(i in 0..2){
                params[main+2+i*3]=floatArrayOf(100f,1000f,8000f)[i]
                params[main+3+i*3]=if(i==1)-12f else 0f
                params[main+4+i*3]=1f
            }
            NativeAudio.apply(params)
            SystemClock.sleep(400);peak()
            until("Native PEQ cut not reflected in MAIN") {
                val p=peak()
                p>0.003f && p<base*.45f && max(peaks[24],peaks[25])>.02f
            }
            params[main+1]=0f;params[main]=0f
            NativeAudio.apply(params)
            SystemClock.sleep(400);peak()
            until("MAIN mute did not control browser PCM") {
                peak()<.0001f && max(peaks[24],peaks[25])>.02f
            }
            params[main]=1f
            NativeAudio.apply(params)
            until("MAIN unmute did not recover") {peak()>.02f}
            android.util.Log.i("ArSonPlayQualification","PASS HTML video -> Web Audio -> native EQ/mixer; blocks="+received.get())
        } finally {
            inst.runOnMainSync {view?.stopLoading();view?.destroy()}
            NativeAudio.stopBrowserPcm()
            NativeAudio.setMediaPlaying(false)
            NativeAudio.close()
        }
    }
}
