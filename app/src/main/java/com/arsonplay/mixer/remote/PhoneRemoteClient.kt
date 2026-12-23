package com.arsonplay.mixer.remote

import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

internal class ExactPhoneCertificatePin(pin: ByteArray) : X509TrustManager {
    private val expected = pin.copyOf()
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("Client certificate is not used")
    }
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("Certificate absent")
        val digest = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
        if (!MessageDigest.isEqual(expected, digest)) throw CertificateException("Certificate mismatch")
    }
}

internal enum class PhonePhase { CONNECTING, WAITING, ACTIVE, VIEW_ONLY, ENDED, FAILED }
internal data class PhoneReceipt(val id: ULong, val op: PhoneOp, val accepted: Boolean)
internal data class PhoneUpdate(val phase: PhonePhase, val snapshot: PhoneSnapshot? = null,
    val receipt: PhoneReceipt? = null)

/** A dedicated worker owns one private, pinned TLS socket. Nothing calls NativeAudio. */
internal class PhoneRemoteClient(private val invite: PhoneInvite, private val update: (PhoneUpdate) -> Unit) {
    private val closed = AtomicBoolean(false)
    private val socket = AtomicReference<Socket?>()
    private val accepted = AtomicReference<PhoneSnapshot?>()
    private val queue = ArrayBlockingQueue<PhoneIntent>(16)
    private var sequence = 0UL
    fun start() = Thread(::run, "arsonremote-phone").apply { isDaemon = true; start() }
    // UI thread only; capture the observed native revisions at the final gesture.
    fun submit(id: ULong, op: PhoneOp, value: Double, observed: PhoneSnapshot? = accepted.get()): Boolean {
        if (closed.get() || sequence == ULong.MAX_VALUE) return false
        val state = accepted.get() ?: return false
        val command = PhoneIntent.build(sequence + 1UL, observed ?: return false, id, op, value) ?: return false
        val current = state.rows.firstOrNull { it.id == id } ?: return false
        if (state.revision != command.revision || !current.allows(op) || current.fences[op] != command.fence) return false
        if (!queue.offer(command)) return false
        sequence = command.sequence
        return true
    }
    fun stop() {
        closed.set(true)
        queue.clear()
        accepted.set(null)
        // Closing the live socket cancels connect/read/approval without waiting on worker.
        runCatching { socket.getAndSet(null)?.close() }
    }
    private fun ensureOpen() { if (closed.get()) throw IOException("Connection ended") }
    private fun publish(value: PhoneUpdate) { if (!closed.get()) update(value) }

    private fun run() {
        var terminal = PhonePhase.FAILED
        try {
            publish(PhoneUpdate(PhonePhase.CONNECTING))
            val raw = Socket()
            if (!socket.compareAndSet(null, raw) || closed.get()) {
                raw.close(); throw IOException("Connection ended")
            }
            raw.connect(InetSocketAddress(InetAddress.getByAddress(invite.ip), invite.port), 4000)
            raw.soTimeout = 4000
            val context = SSLContext.getInstance("TLS")
            context.init(null, arrayOf(ExactPhoneCertificatePin(invite.certificatePin)), null)
            val ssl = context.socketFactory.createSocket(raw, InetAddress.getByAddress(invite.ip).hostAddress, invite.port, true) as SSLSocket
            if (!socket.compareAndSet(raw, ssl) || closed.get()) {
                ssl.close(); throw IOException("Connection ended")
            }
            if ("TLSv1.3" !in ssl.supportedProtocols) throw IOException("TLS 1.3 not supported")
            ssl.enabledProtocols = arrayOf("TLSv1.3")
            ssl.useClientMode = true
            ssl.soTimeout = 4000
            ssl.startHandshake()
            // Check the end-to-end peer again, including if a provider resumed a session.
            val cert = ssl.session.peerCertificates.firstOrNull() as? X509Certificate
                ?: throw CertificateException("Certificate absent")
            if (ssl.session.protocol != "TLSv1.3" ||
                !MessageDigest.isEqual(invite.certificatePin, MessageDigest.getInstance("SHA-256").digest(cert.encoded)))
                throw CertificateException("Connection rejected")
            ensureOpen()
            val input = DataInputStream(ssl.inputStream.buffered())
            val output = DataOutputStream(ssl.outputStream.buffered())
            val hello = invite.hello()
            try { PhoneFrame.send(output, hello) } finally { hello.fill(0); invite.clear() }
            if (PhoneFrame.read(input) != "WAIT") throw IOException("Pairing not accepted")
            publish(PhoneUpdate(PhonePhase.WAITING))
            ssl.soTimeout = 125_000
            if (PhoneFrame.read(input) != "OK") { terminal = PhonePhase.ENDED; return }
            ssl.soTimeout = 12_000
            ensureOpen()
            PhoneFrame.send(output, "CAPS")
            if (PhoneFrame.read(input) != "CAPS\t0\t0") throw IOException("Controller role not admitted")
            while (!closed.get()) {
                // Refresh complete readback before accepting user controls.
                val state = readSnapshot(input, output)
                accepted.set(state?.takeIf { it.ready })
                publish(PhoneUpdate(if (state?.ready == true) PhonePhase.ACTIVE else PhonePhase.VIEW_ONLY, state))
                val command = queue.poll(180, TimeUnit.MILLISECONDS) ?: continue
                ensureOpen()
                // Do not replay or migrate stale requests into a new revision.
                val now = accepted.get()
                val row = now?.rows?.firstOrNull { it.id == command.id }
                if (now == null || row == null || now.revision != command.revision ||
                    !row.allows(command.op) || row.fences[command.op] != command.fence) {
                    publish(PhoneUpdate(if (now != null) PhonePhase.ACTIVE else PhonePhase.VIEW_ONLY, now,
                        PhoneReceipt(command.id, command.op, false)))
                    continue
                }
                PhoneFrame.send(output, command.frame())
                val answer = PhoneFrame.read(input)
                val prefix = "ACK\t${command.sequence}\t"
                if (!answer.startsWith(prefix)) throw IOException("Invalid acknowledgement")
                val ack = answer == prefix + "ACCEPTED"
                val fresh = readSnapshot(input, output)
                accepted.set(fresh?.takeIf { it.ready })
                val actual = fresh?.rows?.firstOrNull { it.id == command.id }
                // Positive ACK alone is insufficient: display success only after matching
                // fresh accepted readback and no more recent local-control supersession.
                val confirmed = ack && fresh?.ready == true && actual != null &&
                    when(command.op) {
                        PhoneOp.FADER -> kotlin.math.abs(actual.fader - command.value.toDouble()) <= .12
                        PhoneOp.PAN -> kotlin.math.abs(actual.pan - command.value.toDouble()) <= .011
                        PhoneOp.MUTE -> actual.mute == (command.value == "true")
                    }
                publish(PhoneUpdate(if (fresh?.ready == true) PhonePhase.ACTIVE else PhonePhase.VIEW_ONLY, fresh,
                    PhoneReceipt(command.id, command.op, confirmed)))
            }
            terminal = PhonePhase.ENDED
        } catch (_: Exception) {
            // A token, private host address, raw response or stack trace must not be logged.
        } finally {
            invite.clear()
            accepted.set(null)
            queue.clear()
            runCatching { socket.getAndSet(null)?.close() }
            if (!closed.getAndSet(true)) update(PhoneUpdate(terminal))
        }
    }

    private fun readSnapshot(input: DataInputStream, output: DataOutputStream): PhoneSnapshot? {
        var revision: PhoneRevision? = null
        var ready = false
        val rows = ArrayList<PhoneRow>()
        val ids = HashSet<ULong>()
        for (page in 0 until 64) {
            ensureOpen()
            PhoneFrame.send(output, "STATE\t$page")
            var response = PhoneFrame.read(input)
            if (response == "WAIT_STATE") {
                Thread.sleep(65)
                ensureOpen()
                PhoneFrame.send(output, "STATE\t$page")
                response = PhoneFrame.read(input)
            }
            if (response == "WAIT_STATE" || response == "STATE_UNAVAILABLE") return null
            val packet = PhoneStateDecoder.page(response, page) ?: throw IOException("Invalid mixer state")
            if (revision == null) { revision = packet.revision; ready = packet.ready }
            if (revision != packet.revision || ready != packet.ready) return null
            for (row in packet.rows) {
                if (!ids.add(row.id)) throw IOException("Duplicate channel")
                if (row.role != "MAIN") rows.add(row)
            }
            if (!packet.more) return PhoneSnapshot(revision, ready, rows)
            Thread.sleep(65)
        }
        return null
    }
}
internal data class PhoneStatePage(val revision: PhoneRevision, val ready: Boolean, val more: Boolean,
    val rows: List<PhoneRow>)
internal object PhoneStateDecoder {
    fun page(payload: String, index: Int): PhoneStatePage? {
        if (!boundedJson(payload)) return null
        return try { parse(JSONObject(payload), index) } catch (_: Exception) { null }
    }
    // Bound nesting before Android's platform JSON parser; a frame cap alone
    // does not prevent thousands of nested arrays. Quoted text is not syntax.
    private fun boundedJson(text: String): Boolean {
        if (text.length > PhoneFrame.LIMIT || text.firstOrNull() != '{' || text.lastOrNull() != '}') return false
        var depth=0; var quoted=false; var escaped=false
        for (ch in text) {
            if (quoted) {
                if (escaped) escaped=false
                else if (ch == '\\') escaped=true
                else if (ch == '"') quoted=false
                else if (ch.code < 32) return false
            } else when(ch) {
                '"' -> quoted=true
                '{','[' -> if (++depth > 12) return false
                '}',']' -> if (--depth < 0) return false
            }
        }
        return depth==0 && !quoted && !escaped
    }
    private fun parse(j: JSONObject, index: Int): PhoneStatePage? {
        if (j.opt("schema") != "arsonlink.state.v2" || decimalId(j.opt("page"), true) != index.toULong()) return null
        val status = j.opt("status")
        if (status != "READY" && status != "VIEW_ONLY") return null
        val rev = PhoneRevision(decimalId(j.opt("workspace"), true) ?: return null,
            decimalId(j.opt("device")) ?: return null, decimalId(j.opt("graph")) ?: return null,
            decimalId(j.opt("roster")) ?: return null)
        val more = j.opt("moreChannels") as? Boolean ?: return null
        val arr = j.optJSONArray("channels") ?: return null
        if (arr.length() > 16) return null
        fun number(o: JSONObject, key: String, low: Double, high: Double): Double? =
            (o.opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() && it in low..high }
        val rows = ArrayList<PhoneRow>()
        for (idx in 0 until arr.length()) {
            val o = arr.optJSONObject(idx) ?: return null
            val id = decimalId(o.opt("id")) ?: return null
            val name = (o.opt("name") as? String)?.takeIf { it.length <= 32 } ?: return null
            val role = (o.opt("role") as? String)?.takeIf { it in setOf("MAIN", "INPUT", "GROUP", "FX_RETURN") } ?: return null
            val fader = number(o, "faderDb", -60.0, 12.0) ?: return null
            val pan = number(o, "pan", -1.0, 1.0) ?: return null
            val known = o.opt("known") as? Boolean ?: return null
            val mute = o.opt("mute") as? Boolean ?: return null
            val stereo = o.opt("stereo") == true
            val l = number(o, "peakLDb", -60.0, 0.0)
            val r = number(o, "peakRDb", -60.0, 0.0)
            val validMeter = l != null && (!stereo || r != null)
            val fences = HashMap<PhoneOp, ULong>()
            val allowed = HashSet<PhoneOp>()
            for (op in PhoneOp.entries) {
                fences[op] = decimalId(o.opt(op.wire + "Fence"), true) ?: return null
                if ((o.opt(op.wire + "Allowed") as? Boolean ?: return null) && role != "MAIN") allowed.add(op)
            }
            rows.add(PhoneRow(id, name, role, known, fader, pan, mute, if(validMeter) l else null,
                if(validMeter && stereo) r else null, stereo, allowed, fences))
        }
        return PhoneStatePage(rev, status == "READY", more, rows)
    }
}
