package com.arsonplay.mixer.remote

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

class PhoneProtocolTest {
    private val pin = "1".repeat(64)
    private val token = "2".repeat(32)
    private fun code(address: String = "192.168.0.2", port: String = "65432") =
        "arsonremote://$address:$port/v1#$pin:$token"
    @Test fun exactPhoneRoleAndPrivateAddress() {
        val invite = PhoneInvite.parse(code())!!
        assertEquals(65432, invite.port)
        assertArrayEquals(byteArrayOf(192.toByte(),168.toByte(),0,2), invite.ip)
        assertEquals("PHONE/1\n$token\nHP ArSonPlay", invite.hello().toString(Charsets.US_ASCII))
        assertFalse(invite.toString().contains(token))
        invite.clear()
        for (bad in listOf(code("8.8.8.8"),code("127.0.0.1"),code("172.32.1.2"),code("192.168.00.1"),
            code(port="0"),code(port="65536"),code(port="00080"),code().replace("arsonremote://","arsonlink://"),
            code().replace("arsonremote://","https://"),code().replace("/v1#","/v2#"),code()+"?unexpected",
            code().replace(pin,"A".repeat(64)))) assertNull(bad,PhoneInvite.parse(bad))
        assertNotNull(PhoneInvite.parse(code("10.1.2.3")))
        assertNotNull(PhoneInvite.parse(code("172.16.1.2")))
        assertNotNull(PhoneInvite.parse(code("172.31.1.2")))
    }
    @Test fun realQrDecoderAcceptsOnlyPhonePayload() {
        val content = code()
        val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(content, com.google.zxing.BarcodeFormat.QR_CODE, 256, 256)
        val pixels = IntArray(matrix.width * matrix.height) { i ->
            if(matrix[i % matrix.width, i / matrix.width]) 0xff000000.toInt() else 0xffffffff.toInt()
        }
        val luminance = com.google.zxing.RGBLuminanceSource(matrix.width, matrix.height, pixels)
        val bitmap = com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(luminance))
        val result = com.google.zxing.qrcode.QRCodeReader().decode(bitmap)
        assertEquals(content,result.text)
        assertNotNull(PhoneInvite.parse(result.text))
        assertNull(PhoneInvite.parse(result.text.replace("arsonremote://","arsonlink://")))
    }
    @Test fun boundedFrameAndExactBytes() {
        val bytes = ByteArrayOutputStream()
        PhoneFrame.send(DataOutputStream(bytes),"STATE\t0")
        assertArrayEquals(byteArrayOf(0,0,0,7), bytes.toByteArray().copyOfRange(0,4))
        assertEquals("STATE\t0",PhoneFrame.read(DataInputStream(ByteArrayInputStream(bytes.toByteArray()))))
        for (invalid in listOf(byteArrayOf(0,0,0,0),byteArrayOf(0,0,64,1),byteArrayOf(-1,-1,-1,-1),
            byteArrayOf(0,0,0,2,65),byteArrayOf(0,0,0,1,(-1).toByte()))) {
            try { PhoneFrame.read(DataInputStream(ByteArrayInputStream(invalid))); fail("Accepted invalid frame") }
            catch (_: java.io.IOException) {}
        }
    }
    @Test fun exactSetFieldsAndPermission() {
        val r = PhoneRevision(0UL,2UL,3UL,4UL)
        val row = PhoneRow(ULong.MAX_VALUE,"Mic","INPUT",true,-10.0,0.0,false,null,null,false,
            setOf(PhoneOp.FADER,PhoneOp.PAN,PhoneOp.MUTE), mapOf(PhoneOp.FADER to 7UL,PhoneOp.PAN to 8UL,PhoneOp.MUTE to 9UL))
        val s = PhoneSnapshot(r,true,listOf(row))
        assertEquals("SET\t1\t0\t2\t3\t4\t7\tSET_FADER\t18446744073709551615\t0\t-5.0",
            PhoneIntent.build(1UL,s,row.id,PhoneOp.FADER,-5.0)?.frame())
        assertEquals("SET\t2\t0\t2\t3\t4\t9\tSET_MUTE\t18446744073709551615\t0\ttrue",
            PhoneIntent.build(2UL,s,row.id,PhoneOp.MUTE,1.0)?.frame())
        assertNull(PhoneIntent.build(1UL,s,row.id,PhoneOp.FADER,11.0))
        assertNull(PhoneIntent.build(1UL,s,row.id,PhoneOp.PAN,Double.NaN))
        assertNull(PhoneIntent.build(1UL,s.copy(ready=false),row.id,PhoneOp.PAN,0.0))
        assertNull(PhoneIntent.build(1UL,s.copy(rows=listOf(row.copy(role="MAIN"))),row.id,PhoneOp.MUTE,1.0))
        assertNull(PhoneIntent.build(1UL,s.copy(rows=listOf(row.copy(permits=emptySet()))),row.id,PhoneOp.MUTE,1.0))
        assertNull(decimalId("01")); assertNull(decimalId("18446744073709551616")); assertEquals(ULong.MAX_VALUE,decimalId("18446744073709551615"))
    }
}
