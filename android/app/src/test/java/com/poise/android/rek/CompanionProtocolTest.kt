package com.poise.android.rek

import org.junit.Assert.*
import org.junit.Test
import java.io.*

class CompanionProtocolTest {
    @Test fun inviteRoundTripAndRejectsPublicAddresses() {
        val first = CompanionInvite.create("192.168.1.20",40200,ByteArray(32){ 7 })
        val second = CompanionInvite.parse(first.encode())!!
        assertEquals(first.address,second.address)
        assertEquals(first.port,second.port)
        assertArrayEquals(first.secret,second.secret)
        assertArrayEquals(first.fingerprint,second.fingerprint)
        assertFalse(first.toString().contains(CompanionProtocol.hex(first.secret)))
        assertNull(CompanionInvite.parse(first.encode().replace("192.168.1.20","8.8.8.8")))
        assertNull(CompanionInvite.parse(first.encode().replace("192.168.1.20","127.0.0.1")))
        assertNull(CompanionInvite.parse(first.encode().replace(":40200:",":80:")))
    }
    @Test fun privateRangesAndMalformedAddresses() {
        listOf("10.0.0.1","172.16.1.2","172.31.1.2","169.254.1.2","192.168.1.1")
            .forEach { assertTrue(it,CompanionProtocol.isLocalIpv4(it)) }
        listOf("172.32.1.2","192.169.1.1","01.2.3.4","256.1.1.1","localhost","::1")
            .forEach { assertFalse(it,CompanionProtocol.isLocalIpv4(it)) }
    }
    @Test fun boundedHandshake() {
        val secret = CompanionProtocol.random(16)
        val buffer = ByteArrayOutputStream()
        CompanionProtocol.writeHello(DataOutputStream(buffer),secret,"Phone\nA")
        val hello = CompanionProtocol.readHello(DataInputStream(ByteArrayInputStream(buffer.toByteArray())))
        assertArrayEquals(secret,hello.first)
        assertEquals("PhoneA",hello.second)
        assertThrows(IllegalArgumentException::class.java) {
            CompanionProtocol.readHello(DataInputStream(ByteArrayInputStream(ByteArray(20))))
        }
    }
}
