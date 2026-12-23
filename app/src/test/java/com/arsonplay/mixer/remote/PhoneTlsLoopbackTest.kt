package com.arsonplay.mixer.remote

import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/** Actual TLS 1.3 client against an independent minimal mock owner; physical Android + PC acceptance remains separate. */
class PhoneTlsLoopbackTest {
    private fun fixture(action: (SSLServerSocket, String, String) -> Unit) {
        val ip = Collections.list(NetworkInterface.getNetworkInterfaces()).flatMap {
            Collections.list(it.inetAddresses)
        }.filterIsInstance<Inet4Address>().firstOrNull {
            val a = it.address[0].toInt() and 255; val b = it.address[1].toInt() and 255
            a == 10 || a == 172 && b in 16..31 || a == 192 && b == 168
        } ?: error("Private local IPv4 required for TLS probe")
        val dir = Files.createTempDirectory("phone-tls-probe")
        try {
            val p = dir.resolve("fixture.p12")
            val keytool = Path.of(System.getProperty("java.home"),"bin","keytool").toString()
            val process = ProcessBuilder(keytool, "-genkeypair", "-alias","fixture", "-keyalg","EC",
                "-groupname","secp256r1", "-dname","CN=ArSonPlay Test Only", "-validity","1",
                "-storetype","PKCS12","-keystore",p.toString(),"-storepass","test-only-password",
                "-keypass","test-only-password","-noprompt").redirectErrorStream(true).start()
            assertTrue(process.waitFor(15, TimeUnit.SECONDS))
            assertEquals(0,process.exitValue())
            val ks = KeyStore.getInstance("PKCS12")
            val password = "test-only-password".toCharArray()
            Files.newInputStream(p).use { ks.load(it,password) }
            val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            km.init(ks,password); password.fill('\u0000')
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(km.keyManagers,null,null)
            val pin = MessageDigest.getInstance("SHA-256").digest(ks.getCertificate("fixture").encoded)
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            val token = "a".repeat(32)
            (ctx.serverSocketFactory.createServerSocket(0, 1, ip) as SSLServerSocket).use { server ->
                server.enabledProtocols = arrayOf("TLSv1.3"); server.soTimeout = 10_000
                action(server,"arsonremote://${ip.hostAddress}:${server.localPort}/v1#$pin:$token",token)
            }
        } finally { dir.toFile().deleteRecursively() }
    }
    private fun state(fader: Double): String = """{"schema":"arsonlink.state.v2","status":"READY","workspace":"0","device":"2","graph":"3","roster":"4","page":"0","moreChannels":false,"channels":[{"id":"9","name":"Mic","role":"INPUT","known":true,"faderDb":$fader,"pan":0.0,"mute":false,"stereo":false,"peakLDb":-35.0,"SET_FADERAllowed":true,"SET_FADERFence":"${if(fader == -10.0) 7 else 11}","SET_PANAllowed":true,"SET_PANFence":"8","SET_MUTEAllowed":true,"SET_MUTEFence":"9"}]}"""
    @Test fun pinnedTlsRoleAckAndFreshReadback() = fixture { server, invite, token ->
        val errors = LinkedBlockingQueue<Throwable>()
        val owner = thread(isDaemon = true) {
            try {
                (server.accept() as SSLSocket).use { ssl ->
                    ssl.soTimeout = 5000; ssl.startHandshake()
                    val input = DataInputStream(ssl.inputStream.buffered())
                    val output = DataOutputStream(ssl.outputStream.buffered())
                    assertEquals("PHONE/1\n$token\nHP ArSonPlay",PhoneFrame.read(input))
                    PhoneFrame.send(output,"WAIT"); PhoneFrame.send(output,"OK")
                    assertEquals("CAPS",PhoneFrame.read(input)); PhoneFrame.send(output,"CAPS\t0\t0")
                    var fader = -10.0
                    while (true) {
                        when(val req = PhoneFrame.read(input)) {
                            "STATE\t0" -> PhoneFrame.send(output,state(fader))
                            "SET\t1\t0\t2\t3\t4\t7\tSET_FADER\t9\t0\t-4.0" -> {
                                fader = -4.0; PhoneFrame.send(output,"ACK\t1\tACCEPTED")
                            }
                            else -> error("Unexpected request")
                        }
                    }
                }
            } catch (_: java.io.EOFException) { /* client revoked */ }
            catch (_: java.net.SocketException) { /* client revoked */ }
            catch (e: Throwable) { errors.add(e) }
        }
        val events = LinkedBlockingQueue<PhoneUpdate>()
        val client = PhoneRemoteClient(PhoneInvite.parse(invite)!!) { events.add(it) }
        val worker = client.start()
        try {
            var first: PhoneUpdate? = null
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (System.nanoTime() < end) {
                val e = events.poll(1, TimeUnit.SECONDS)
                if(e?.phase == PhonePhase.ACTIVE) { first = e; break }
                assertNotEquals(PhonePhase.FAILED,e?.phase)
            }
            assertEquals(-10.0, first?.snapshot?.rows?.single()?.fader ?: -999.0, .001)
            assertTrue(client.submit(9UL,PhoneOp.FADER,-4.0))
            var receipt: PhoneUpdate? = null
            val ackEnd = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while(System.nanoTime()<ackEnd) {
                val e=events.poll(500,TimeUnit.MILLISECONDS)
                if(e?.receipt != null) { receipt=e; break }
            }
            assertTrue(receipt?.receipt?.accepted == true)
            assertEquals(-4.0,receipt?.snapshot?.rows?.single()?.fader ?: -999.0,.001)
            assertFalse(client.submit(9UL,PhoneOp.FADER,-1.0,first?.snapshot)) // stale beginning-of-gesture fence
        } finally { client.stop();worker.join(5000);owner.join(5000) }
        assertTrue(errors.toString(),errors.isEmpty())
        assertFalse(worker.isAlive)
    }
    @Test fun wrongCertificateNeverReceivesPhoneSecret() = fixture { server, invite, _ ->
        val received = java.util.concurrent.atomic.AtomicBoolean(false)
        val owner = thread(isDaemon=true) {
            try {
                (server.accept() as SSLSocket).use { ssl ->
                    ssl.soTimeout=5000;ssl.startHandshake()
                    val input=DataInputStream(ssl.inputStream)
                    PhoneFrame.read(input);received.set(true)
                }
            } catch (_: java.io.IOException) {}
        }
        val wrong = invite.substringBefore('#') + "#" + "0".repeat(64) + ":" + invite.substringAfterLast(':')
        val events = LinkedBlockingQueue<PhoneUpdate>()
        val client = PhoneRemoteClient(PhoneInvite.parse(wrong)!!) { events.add(it) }
        val worker=client.start()
        worker.join(8000); client.stop(); owner.join(6000)
        assertFalse(received.get())
        assertTrue(events.any { it.phase==PhonePhase.FAILED })
        assertFalse(events.any { it.phase==PhonePhase.ACTIVE })
    }
}
