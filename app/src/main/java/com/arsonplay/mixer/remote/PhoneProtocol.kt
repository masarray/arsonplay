package com.arsonplay.mixer.remote

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** The phone credential cannot be confused with desktop support ID/password or an HTTP URL. */
internal class PhoneInvite private constructor(
    val ip: ByteArray, val port: Int, val certificatePin: ByteArray, private val secret: ByteArray
) {
    override fun toString() = "PhoneInvite(redacted)"
    fun hello(): ByteArray = "PHONE/1\n".toByteArray(Charsets.US_ASCII) + secret +
        "\nHP ArSonPlay".toByteArray(Charsets.US_ASCII)
    fun clear() = secret.fill(0)

    companion object {
        private val syntax = Regex("^arsonremote://([0-9]{1,3}(?:\\.[0-9]{1,3}){3}):([0-9]{1,5})/v1#([0-9a-f]{64}):([0-9a-f]{32})$")
        fun parse(text: String): PhoneInvite? {
            if (text.length > 160) return null
            val parts = syntax.matchEntire(text.trim())?.groupValues ?: return null
            val octets = parts[1].split('.').map { it.toIntOrNull() ?: return null }
            if (octets.any { it !in 0..255 } || octets.joinToString(".") != parts[1]) return null
            val a = octets[0]
            val b = octets[1]
            if (!(a == 10 || a == 172 && b in 16..31 || a == 192 && b == 168)) return null
            val port = parts[2].toIntOrNull()?.takeIf { it in 1..65535 && it.toString() == parts[2] } ?: return null
            val pin = ByteArray(32) { i -> parts[3].substring(i * 2, i * 2 + 2).toInt(16).toByte() }
            return PhoneInvite(octets.map { it.toByte() }.toByteArray(), port, pin, parts[4].toByteArray(Charsets.US_ASCII))
        }
    }
}

internal object PhoneFrame {
    const val LIMIT = 16_384
    fun send(out: DataOutputStream, payload: ByteArray) {
        if (payload.isEmpty() || payload.size > LIMIT) throw IOException("Invalid message length")
        out.writeInt(payload.size)
        out.write(payload)
        out.flush()
    }
    fun send(out: DataOutputStream, payload: String) = send(out, payload.toByteArray(Charsets.UTF_8))
    fun read(input: DataInputStream): String {
        val length = input.readInt()
        if (length !in 1..LIMIT) throw IOException("Invalid message length")
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    }
}

internal enum class PhoneOp(val wire: String) {
    FADER("SET_FADER"), PAN("SET_PAN"), MUTE("SET_MUTE")
}

internal data class PhoneRevision(val workspace: ULong, val device: ULong, val graph: ULong, val roster: ULong)
internal data class PhoneRow(val id: ULong, val name: String, val role: String, val known: Boolean,
    val fader: Double, val pan: Double, val mute: Boolean, val peakL: Double?, val peakR: Double?,
    val stereo: Boolean, val permits: Set<PhoneOp>, val fences: Map<PhoneOp, ULong>) {
    fun allows(op: PhoneOp) = known && role in setOf("INPUT", "GROUP", "FX_RETURN") &&
        op in permits && (fences[op] ?: 0UL) != 0UL
}
internal data class PhoneSnapshot(val revision: PhoneRevision, val ready: Boolean, val rows: List<PhoneRow>)
internal data class PhoneIntent(val sequence: ULong, val revision: PhoneRevision, val id: ULong,
    val fence: ULong, val op: PhoneOp, val value: String) {
    fun frame() = listOf("SET", sequence.toString(), revision.workspace.toString(), revision.device.toString(),
        revision.graph.toString(), revision.roster.toString(), fence.toString(), op.wire, id.toString(), "0", value)
        .joinToString("\t")

    companion object {
        fun build(seq: ULong, snapshot: PhoneSnapshot, id: ULong, op: PhoneOp, scalar: Double): PhoneIntent? {
            val row = snapshot.rows.firstOrNull { it.id == id } ?: return null
            if (!snapshot.ready || !row.allows(op) || seq == 0UL || !scalar.isFinite()) return null
            val value = when(op) {
                PhoneOp.FADER -> scalar.takeIf { it >= -60.0 && it <= if(row.role == "INPUT") 10.0 else 12.0 }?.toString()
                PhoneOp.PAN -> scalar.takeIf { it in -1.0..1.0 }?.toString()
                PhoneOp.MUTE -> when(scalar) { 0.0 -> "false"; 1.0 -> "true"; else -> null }
            } ?: return null
            return PhoneIntent(seq, snapshot.revision, id, row.fences.getValue(op), op, value)
        }
    }
}
internal fun decimalId(value: Any?, allowZero: Boolean = false): ULong? {
    if (value !is String || value.isEmpty() || value.length > 20 || value.any { it !in '0'..'9' } ||
        value.length > 1 && value[0] == '0') return null
    return value.toULongOrNull()?.takeIf { allowZero || it != 0UL }
}
