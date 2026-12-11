package com.arsonplay.mixer

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Qualification-only Media3 adapter. No AudioTrack, no WebView capture,
 * no second producer. Only the isolated instrumented test owns NativeAudio.
 * The clock is the mixer-consumed source position, NOT physical playout.
 */
@UnstableApi
internal class MixerOutputProvider : AudioOutputProvider {
    @Volatile var creations = 0
        private set
    private var active = false

    override fun getFormatSupport(config: AudioOutputProvider.FormatConfig): AudioOutputProvider.FormatSupport {
        val f = config.format
        if (config.enableTunneling || f.sampleMimeType != MimeTypes.AUDIO_RAW ||
            f.channelCount !in 1..2 || f.sampleRate !in 8000..384000 ||
            f.pcmEncoding !in setOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT))
            return AudioOutputProvider.FormatSupport.UNSUPPORTED
        return AudioOutputProvider.FormatSupport.Builder()
            .setFormatSupportLevel(AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY).build()
    }

    override fun getOutputConfig(config: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig {
        if (getFormatSupport(config).supportLevel != AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY)
            throw AudioOutputProvider.ConfigurationException("Only mono/stereo decoded PCM")
        val f = config.format
        val bytes = if (f.pcmEncoding == C.ENCODING_PCM_FLOAT) 4 else 2
        return AudioOutputProvider.OutputConfig.Builder()
            .setEncoding(f.pcmEncoding).setSampleRate(f.sampleRate)
            .setChannelMask(if (f.channelCount == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO)
            .setBufferSize(16384 * f.channelCount * bytes)
            .setAudioAttributes(config.audioAttributes)
            .setAudioSessionId(C.AUDIO_SESSION_ID_UNSET)
            .setUsePlaybackParameters(false).setIsOffload(false).setIsTunneling(false).build()
    }

    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        if (active || config.isOffload || config.isTunneling ||
            config.encoding !in setOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT) ||
            config.channelMask !in setOf(AudioFormat.CHANNEL_OUT_MONO, AudioFormat.CHANNEL_OUT_STEREO) ||
            config.sampleRate !in 8000..384000)
            throw AudioOutputProvider.InitializationException(IllegalStateException("Mixer sink unavailable"))
        active = true
        creations++
        return MixerOutput(config) { active = false }
    }

    override fun addListener(listener: AudioOutputProvider.Listener) = Unit
    override fun removeListener(listener: AudioOutputProvider.Listener) = Unit
    override fun release() = Unit
}

@UnstableApi
private class MixerOutput(
    private val config: AudioOutputProvider.OutputConfig, private val onRelease: () -> Unit
) : AudioOutput {
    private val listeners = mutableListOf<AudioOutput.Listener>()
    private val scratch = ByteBuffer.allocateDirect(256 * 2 * 4).order(ByteOrder.nativeOrder())
    private val channels = if (config.channelMask == AudioFormat.CHANNEL_OUT_MONO) 1 else 2
    private val bytes = if (config.encoding == C.ENCODING_PCM_FLOAT) 4 else 2
    private var playing = false
    private var advancing = false
    private var released = false
    private var gain = 1f
    private var lastPosition = 0L
    private var written = 0L

    init {
        NativeAudio.setMediaPlaying(false)
        NativeAudio.resetMedia()
    }

    override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
        if (released) throw AudioOutput.WriteException(-1, false)
        if (!buffer.hasRemaining()) return true
        val frameBytes = channels * bytes
        if (!buffer.isDirect || buffer.order() != ByteOrder.nativeOrder() ||
            buffer.remaining() % frameBytes != 0 || encodedAccessUnitCount != 1)
            throw AudioOutput.WriteException(-2, false)
        val count = minOf(256, buffer.remaining() / frameBytes)
        val start = buffer.position()
        scratch.clear()
        for (i in 0 until count) {
            val offset = start + i * frameBytes
            val l = sample(buffer, offset)
            val r = if (channels == 2) sample(buffer, offset + bytes) else l
            scratch.putFloat(l * gain).putFloat(r * gain)
        }
        // Backpressure: leave every unaccepted byte in Media3's buffer.
        val sent = NativeAudio.pushMedia(scratch, 0, count, config.sampleRate)
        buffer.position(start + sent * frameBytes)
        written += sent
        return !buffer.hasRemaining()
    }

    private fun sample(b: ByteBuffer, index: Int): Float =
        if (bytes == 2) b.getShort(index) / 32768f else b.getFloat(index).takeIf { it.isFinite() } ?: 0f

    override fun getPositionUs(): Long {
        if (released) return lastPosition
        val next = minOf(written, NativeAudio.consumedMediaFrames()) * 1_000_000L / config.sampleRate
        lastPosition = maxOf(lastPosition, next)
        if (!advancing && lastPosition > 0 && playing) {
            advancing = true
            listeners.toList().forEach { it.onPositionAdvancing(System.currentTimeMillis()) }
        }
        return lastPosition
    }

    override fun play() { if (!released) { playing = true; NativeAudio.setMediaPlaying(true) } }
    override fun pause() { if (!released) { playing = false; NativeAudio.setMediaPlaying(false) } }
    override fun flush() {
        if (released) return
        NativeAudio.setMediaPlaying(false)
        NativeAudio.resetMedia()
        written = 0; lastPosition = 0; advancing = false
        NativeAudio.setMediaPlaying(playing)
    }
    // End of stream: keep render consuming queued PCM until Media3 releases.
    override fun stop() { if (!released && playing) NativeAudio.setMediaPlaying(true) }
    override fun release() {
        if (released) return
        getPositionUs()
        released = true
        NativeAudio.setMediaPlaying(false)
        NativeAudio.resetMedia()
        onRelease()
        listeners.toList().forEach { it.onReleased() }
        listeners.clear()
    }

    override fun setVolume(volume: Float) { gain = volume.coerceIn(0f, 1f) }
    override fun isOffloadedPlayback() = false
    override fun getAudioSessionId() = C.AUDIO_SESSION_ID_UNSET
    override fun getSampleRate() = config.sampleRate
    override fun getBufferSizeInFrames() = 16384L
    override fun getPlaybackParameters() = PlaybackParameters.DEFAULT
    override fun isStalled() = false
    override fun addListener(listener: AudioOutput.Listener) { listeners.add(listener) }
    override fun removeListener(listener: AudioOutput.Listener) { listeners.remove(listener) }
    override fun setPlaybackParameters(playbackParams: PlaybackParameters) = Unit
    override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) = Unit
    override fun setOffloadEndOfStream() = Unit
    override fun attachAuxEffect(effectId: Int) = Unit
    override fun setAuxEffectSendLevel(level: Float) = Unit
    override fun setPreferredDevice(preferredDevice: AudioDeviceInfo?) = Unit
}
