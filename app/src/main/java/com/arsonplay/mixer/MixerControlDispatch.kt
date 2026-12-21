package com.arsonplay.mixer

/** Main-thread intent adapter. Native accepted controls are authoritative for
 * the renderer; the cache records only successful native publications.
 * No per-drag allocations, worker queues or JNI full snapshot for scalar edits.
 * Structural intent uses stable IDs; native session prepares the render graph. */
internal class MixerControlDispatch(size: Int) {
    companion object {
        const val STRIDE = 29
        const val CHANNELS = 14
        const val MAIN = CHANNELS * STRIDE
        const val SENDS = MAIN + 26
        const val BUSES = SENDS + CHANNELS * 8
        private const val SEND_MUTES = BUSES + 17
        private const val BUS_MUTES = SEND_MUTES + CHANNELS * 8
        private const val FX_PARAMS = BUS_MUTES + 8
        private const val TONE = FX_PARAMS + 8
        private const val EXTRA_PEQ = 8
        private const val DS_FREQUENCY = EXTRA_PEQ + (PEQ_BANDS - 4) * 3
        private const val TONE_STRIDE = DS_FREQUENCY + 1
        private const val PFL = TONE + (CHANNELS + 1) * TONE_STRIDE
        private const val TRUE_PEAK = PFL + 1
        private const val LIVE_MUTE_MASK = TRUE_PEAK + 1
        private const val LIVE_FX_MUTE = LIVE_MUTE_MASK + 1
        private const val MONITOR_SOURCE = LIVE_FX_MUTE + 1
        private const val MONITOR_ME = MONITOR_SOURCE + 1
        private const val MONITOR_BAND = MONITOR_ME + 1
        private const val AUX_EQ = MONITOR_BAND + 1
        private const val REVERB_DAMPING = AUX_EQ + 12
        private const val ENHANCER = REVERB_DAMPING + 1
        const val SIZE = ENHANCER + 8
    }
    val owners = intArrayOf(100, 0, 100, 102)
    private val parameters = FloatArray(size)
    private val last = FloatArray(size)
    private val delta = FloatArray(size * 2)
    private var initialized = false
    private var hasAccepted = false
    fun publish(next: FloatArray): Boolean {
        require(next.size == last.size)
        var count = 0
        if (initialized) {
            for (i in next.indices) if (next[i] != last[i]) {
                delta[count*2] = i.toFloat()
                delta[count*2+1] = next[i]
                count++
            }
            if (count == 0) return true
        }
        val accepted = if (!initialized || count * 2 >= next.size)
            NativeAudio.submitSession(next) else NativeAudio.submitSessionChanges(delta, count)
        if (accepted) {
            next.copyInto(last)
            initialized = true
            hasAccepted = true
            NativeAudio.readSessionOwners(owners)
        } else {
            // Force a full retry after rejection. Never turn a failed first
            // submission into a sparse update against an uninitialized native session.
            hasAccepted = NativeAudio.readSession(last)
            initialized = false
            if (hasAccepted) NativeAudio.readSessionOwners(owners)
        }
        return accepted
    }

    /** UI model is an editable projection. Rejected audio intent is restored
     * from native accepted values before persistence, not silently kept as UI truth. */
    fun publish(state: MixerState, returning: Boolean, capturing: Boolean, monitoring: Boolean, mediaPlaying: Boolean, browserPlaying: Boolean, hardwareMonitor: Boolean): Boolean {
        state.channels.forEachIndexed { index, channel ->
            val i = index * STRIDE
            parameters[i] = Channel.inputs.indexOf(channel.input).coerceAtLeast(0).toFloat()
            parameters[i + 1] = channel.trim
            parameters[i + 2] = channel.level
            parameters[i + 3] = channel.pan
            parameters[i + 26] = channel.nativeId.toFloat()
            parameters[i + 27] = if (channel.mute) 1f else 0f
            parameters[i + 28] = if (channel.solo) 1f else 0f
            parameters[i + 4] = if (channel.gateOn) 1f else 0f
            channel.gate.copyInto(parameters, i + 5)
            parameters[i + 10] = if (channel.eqOn) 1f else 0f
            for (bandIndex in 0..2) {
                val band = channel.bands[bandIndex]
                val b = i + 11 + bandIndex * 3
                parameters[b] = band.hz
                parameters[b + 1] = band.db
                parameters[b + 2] = band.q
            }
            writeTone(channel, index)
            parameters[i + 20] = if (channel.compOn) 1f else 0f
            channel.comp.copyInto(parameters, i + 21)
            channel.aux.copyInto(parameters, SENDS + index * 8)
            channel.fx.copyInto(parameters, SENDS + index * 8 + 4)
            for (b in channel.sendMute.indices) {
                parameters[SEND_MUTES + index * 8 + b] = if (channel.sendMute[b]) 1f else 0f
            }
        }
        val base = MAIN
        val main = state.main
        parameters[base] = main.level
        parameters[base + 1] = if (main.eqOn) 1f else 0f
        for (i in 0..2) {
            val b = main.bands[i]
            parameters[base + 2 + i * 3] = b.hz
            parameters[base + 3 + i * 3] = b.db
            parameters[base + 4 + i * 3] = b.q
        }
        writeTone(main, CHANNELS)
        parameters[base + 11] = if (main.compOn) 1f else 0f
        main.comp.copyInto(parameters, base + 12)
        parameters[base + 17] = if (state.limiterOn) 1f else 0f
        parameters[base + 18] = state.limiterCeiling
        parameters[base + 19] = state.limiterRelease
        parameters[base + 20] = if (returning) 1f else 0f
        parameters[base + 21] = if (capturing) 1f else 0f
        parameters[base + 22] = if (monitoring) 1f else 0f
        parameters[base + 23] = if (mediaPlaying) 1f else 0f
        parameters[base + 24] = if (main.mute) 1f else 0f
        parameters[base + 25] = if (browserPlaying) 1f else 0f
        state.auxBuses.copyInto(parameters, BUSES)
        state.fxBuses.copyInto(parameters, BUSES + 4)
        for (i in 0..3) { parameters[BUSES + 8 + i] = if (state.auxPre[i]) 1f else 0f; parameters[BUSES + 12 + i] = if (state.fxPre[i]) 1f else 0f }
        parameters[BUSES + 16] = state.outputPatch.toFloat()
        for (b in state.busMute.indices) parameters[BUS_MUTES + b] = if (state.busMute[b]) 1f else 0f
        state.fxTime.copyInto(parameters, FX_PARAMS)
        state.fxShape.copyInto(parameters, FX_PARAMS + 4)
        parameters[PFL] = state.pflChannel.toFloat()
        parameters[TRUE_PEAK] = if (state.limiterTruePeak) 1f else 0f
        parameters[LIVE_MUTE_MASK] = state.effectiveMuteMask().toFloat()
        parameters[LIVE_FX_MUTE] = if (state.muteFx) 1f else 0f
        parameters[MONITOR_SOURCE] = if (hardwareMonitor) (state.monitorMic + 1).toFloat() else 0f
        parameters[MONITOR_ME] = state.monitorMe
        parameters[MONITOR_BAND] = state.monitorBand
        state.auxEq.copyInto(parameters, AUX_EQ)
        parameters[REVERB_DAMPING] = state.reverbDamping
        parameters[ENHANCER] = if (state.enhancerOn) 1f else 0f
        state.enhancer.copyInto(parameters, ENHANCER + 1)
        val accepted = publish(parameters)
        if (!accepted && hasAccepted) restore(state)
        return accepted
    }

    private fun restore(state: MixerState) {
        state.channels.forEachIndexed { index, channel ->
            val i = index * STRIDE
            channel.input = Channel.inputs[last[i].toInt()]
            channel.trim = last[i + 1]
            channel.level = last[i + 2]
            channel.pan = last[i + 3]
            channel.gateOn = last[i + 4] > .5f
            last.copyInto(channel.gate, 0, i + 5, i + 10)
            channel.eqOn = last[i + 10] > .5f
            for (b in 0..2) {
                val band = channel.bands[b]
                val j = i + 11 + b * 3
                band.hz = last[j]; band.db = last[j + 1]; band.q = last[j + 2]
            }
            readTone(channel, index)
            channel.compOn = last[i + 20] > .5f
            last.copyInto(channel.comp, 0, i + 21, i + 26)
            channel.mute = last[i + 27] > .5f
            channel.solo = last[i + 28] > .5f
            last.copyInto(channel.aux,0,SENDS + index*8,SENDS + index*8+4)
            last.copyInto(channel.fx, 0, SENDS + index * 8 + 4, SENDS + index * 8 + 8)
            for (b in channel.sendMute.indices) channel.sendMute[b] = last[SEND_MUTES + index * 8 + b] > .5f
        }
        val main = state.main
        main.level = last[MAIN]
        main.eqOn = last[MAIN + 1] > .5f
        for (b in 0..2) {
            val band = main.bands[b]
            val j = MAIN + 2 + b * 3
            band.hz = last[j]; band.db = last[j + 1]; band.q = last[j + 2]
        }
        readTone(main, CHANNELS)
        main.compOn = last[MAIN + 11] > .5f
        last.copyInto(main.comp, 0, MAIN + 12, MAIN + 17)
        state.limiterOn = last[MAIN + 17] > .5f
        state.limiterCeiling = last[MAIN + 18]
        state.limiterRelease = last[MAIN + 19]
        main.mute = last[MAIN + 24] > .5f
        last.copyInto(state.auxBuses,0,BUSES,BUSES+4)
        last.copyInto(state.fxBuses,0,BUSES+4,BUSES+8)
        for(i in 0..3){state.auxPre[i]=last[BUSES+8+i]>.5f;state.fxPre[i]=last[BUSES+12+i]>.5f}
        state.outputPatch = last[BUSES + 16].toInt()
        state.pflChannel = last[PFL].toInt()
        state.limiterTruePeak = last[TRUE_PEAK] > .5f
        for (b in state.busMute.indices) state.busMute[b] = last[BUS_MUTES + b] > .5f
        last.copyInto(state.fxTime, 0, FX_PARAMS, FX_PARAMS + 4)
        last.copyInto(state.fxShape, 0, FX_PARAMS + 4, FX_PARAMS + 8)
        state.muteFx = last[LIVE_FX_MUTE] > .5f
        state.monitorMe = last[MONITOR_ME]
        state.monitorBand = last[MONITOR_BAND]
        last.copyInto(state.auxEq, 0, AUX_EQ, AUX_EQ + 12)
        state.reverbDamping = last[REVERB_DAMPING]
        state.enhancerOn = last[ENHANCER] > .5f
        last.copyInto(state.enhancer, 0, ENHANCER + 1, ENHANCER + 8)
    }

    private fun writeTone(channel: Channel, slot: Int) {
        val start = TONE + slot * TONE_STRIDE
        val band = channel.bands[3]
        parameters[start] = band.hz
        parameters[start + 1] = band.db
        parameters[start + 2] = band.q
        parameters[start + 3] = channel.highPass
        parameters[start + 4] = channel.lowPass
        parameters[start + 5] = if (channel.deEsser) 1f else 0f
        parameters[start + 6] = channel.deEsserThreshold
        parameters[start + 7] = channel.deEsserDepth
        for (i in 4 until PEQ_BANDS) {
            val extra = channel.bands[i]
            val offset = start + EXTRA_PEQ + (i - 4) * 3
            parameters[offset] = extra.hz
            parameters[offset + 1] = extra.db
            parameters[offset + 2] = extra.q
        }
        parameters[start + DS_FREQUENCY] = channel.deEsserFrequency
    }

    private fun readTone(channel: Channel, slot: Int) {
        val start = TONE + slot * TONE_STRIDE
        val band = channel.bands[3]
        band.hz = last[start]
        band.db = last[start + 1]
        band.q = last[start + 2]
        channel.highPass = last[start + 3]
        channel.lowPass = last[start + 4]
        channel.deEsser = last[start + 5] > .5f
        channel.deEsserThreshold = last[start + 6]
        channel.deEsserDepth = last[start + 7]
        for (i in 4 until PEQ_BANDS) {
            val extra = channel.bands[i]
            val offset = start + EXTRA_PEQ + (i - 4) * 3
            extra.hz = last[offset]
            extra.db = last[offset + 1]
            extra.q = last[offset + 2]
        }
        channel.deEsserFrequency = last[start + DS_FREQUENCY]
    }
}
