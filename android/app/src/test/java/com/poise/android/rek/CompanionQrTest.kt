package com.poise.android.rek

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.*
import org.junit.Test

class CompanionQrTest {
    @Test fun generatedQrDecodesToExactPrivateInvite() {
        val invite = CompanionInvite.create("192.168.1.20",40200,ByteArray(32){7})
        val matrix = CompanionQr.matrix(invite)
        val pixels = IntArray(matrix.width*matrix.height) { i ->
            if (matrix[i%matrix.width,i/matrix.width]) 0xff000000.toInt() else 0xffffffff.toInt()
        }
        val source = RGBLuminanceSource(matrix.width,matrix.height,pixels)
        val result = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)))
        val parsed = CompanionInvite.parse(result.text)!!
        assertEquals(invite.address,parsed.address)
        assertEquals(invite.port,parsed.port)
        assertArrayEquals(invite.secret,parsed.secret)
        assertArrayEquals(invite.fingerprint,parsed.fingerprint)
    }
    @Test fun unrelatedQrContentIsNotAnInvite() {
        assertNull(CompanionInvite.parse("https://example.com/"))
        assertNull(CompanionInvite.parse("WIFI:T:WPA;S:network;P:password;;"))
        assertNull(CompanionInvite.parse("rek1:8.8.8.8:443:invalid"))
    }
}
