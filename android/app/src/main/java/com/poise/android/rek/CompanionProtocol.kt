package com.poise.android.rek

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/** Explicit invitation: local IPv4, TCP port, 128-bit one-use secret, full SHA-256
 * fingerprint of the ephemeral host certificate. No stream credentials. */
internal class CompanionInvite private constructor(
    val address: String, val port: Int, val secret: ByteArray, val fingerprint: ByteArray
) {
    fun encode() = "rek1:" + address + ":" + port + ":" + CompanionProtocol.hex(secret) + ":" + CompanionProtocol.hex(fingerprint)
    companion object {
        fun parse(value: String): CompanionInvite? = runCatching {
            require(value.length <= 160)
            val parts = value.trim().split(':')
            require(parts.size == 5 && parts[0] == "rek1")
            require(CompanionProtocol.isLocalIpv4(parts[1]))
            val port = parts[2].toInt()
            require(port in 1024..65535)
            CompanionInvite(parts[1],port,CompanionProtocol.unhex(parts[3],16),CompanionProtocol.unhex(parts[4],32))
        }.getOrNull()

        fun create(address: String, port: Int, fingerprint: ByteArray): CompanionInvite {
            require(CompanionProtocol.isLocalIpv4(address) && port in 1024..65535 && fingerprint.size == 32)
            return CompanionInvite(address,port,CompanionProtocol.random(16),fingerprint.copyOf())
        }
    }
}

internal object CompanionProtocol {
    const val VERSION = 6
    const val MAGIC = 0x52454B31
    const val HELLO = 1
    const val APPROVED = 2
    const val DENIED = 3
    const val PING = 4
    const val PONG = 5
    const val BYE = 6
    const val CAMERA_ALLOWED = 7
    const val CAMERA_FRAME = 8
    const val CAMERA_STOP = 9
    const val CAMERA_ACK = 10
    const val CAMERA_DENIED = 11
    const val CAMERA_LIVE_FRAME = 12
    const val PROGRAM_PULL = 13
    const val PROGRAM_FRAME = 14
    const val PROGRAM_EMPTY = 15
    const val CHAT_PULL = 16
    const val CHAT_SNAPSHOT = 17
    const val CONTROL_REQUEST = 18
    const val CONTROL_RESULT = 19
    const val CONTROL_STATUS = 20
    const val MAX_JPEG = 256 * 1024
    const val MAX_NAME = 48

    private val rng = SecureRandom()
    fun random(size: Int) = ByteArray(size).also(rng::nextBytes)
    fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    fun equal(a: ByteArray,b: ByteArray) = MessageDigest.isEqual(a,b)
    fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(Locale.ROOT,it.toInt() and 255) }
    fun unhex(value: String,size: Int): ByteArray {
        require(value.length == size*2 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
        return ByteArray(size) { value.substring(it*2,it*2+2).toInt(16).toByte() }
    }
    fun isLocalIpv4(value: String): Boolean {
        val p = value.split('.')
        if (p.size != 4 || p.any { it.isEmpty() || it.length > 3 || it.any { c -> c !in '0'..'9' } || (it.length > 1 && it[0]=='0') }) return false
        val n = p.map { it.toInt() }
        return n.all { it in 0..255 } && (n[0]==10 || (n[0]==172 && n[1] in 16..31) ||
            (n[0]==192 && n[1]==168) || (n[0]==169 && n[1]==254))
    }
    fun name(value: String): String = value.filter { !it.isISOControl() && it.code !in 0x202A..0x202E &&
        it.code !in 0x2066..0x2069 }.trim().take(MAX_NAME).ifBlank { "Companion" }

    fun writeHello(out: DataOutputStream,secret: ByteArray,name: String) {
        require(secret.size == 16)
        val text = name(name).toByteArray(Charsets.UTF_8)
        out.writeInt(MAGIC); out.writeByte(VERSION); out.writeByte(HELLO)
        out.write(secret); out.writeShort(text.size); out.write(text); out.flush()
    }
    fun readHello(input: DataInputStream): Pair<ByteArray,String> {
        require(input.readInt()==MAGIC && input.readUnsignedByte()==VERSION && input.readUnsignedByte()==HELLO)
        val secret = ByteArray(16).also(input::readFully)
        val length = input.readUnsignedShort()
        require(length in 1..MAX_NAME*4)
        val text = ByteArray(length).also(input::readFully).toString(Charsets.UTF_8)
        return secret to name(text)
    }
    fun writeMessage(out: DataOutputStream,type: Int) { out.writeByte(type); out.flush() }

    fun writeJpeg(out: DataOutputStream, jpeg: ByteArray, allowBroadcast: Boolean = false) {
        require(jpeg.size in 4..MAX_JPEG)
        out.writeByte(if (allowBroadcast) CAMERA_LIVE_FRAME else CAMERA_FRAME)
        out.writeInt(jpeg.size)
        out.write(jpeg)
        out.flush()
    }

    fun writeProgram(out: DataOutputStream, jpeg: ByteArray?) {
        if (jpeg == null) { writeMessage(out,PROGRAM_EMPTY); return }
        require(jpeg.size in 4..MAX_JPEG)
        out.writeByte(PROGRAM_FRAME); out.writeInt(jpeg.size); out.write(jpeg); out.flush()
    }

    fun writeControl(out: DataOutputStream,command: String) {
        require(command in LiveRemoteCommands.ALL)
        out.writeByte(CONTROL_REQUEST); out.writeUTF(command); out.flush()
    }
    fun writeControlResult(out: DataOutputStream,allowed: Boolean) {
        out.writeByte(CONTROL_RESULT); out.writeBoolean(allowed); out.flush()
    }
    fun readControlResult(input: DataInputStream): Boolean {
        require(input.readUnsignedByte() == CONTROL_RESULT)
        return input.readBoolean()
    }
    fun writeChat(out: DataOutputStream,snapshot: CompanionChatSnapshot) {
        val messages = snapshot.messages.takeLast(30)
        out.writeByte(CHAT_SNAPSHOT)
        out.writeUTF(snapshot.status)
        out.writeByte(messages.size)
        messages.forEach {
            out.writeUTF(it.author.take(80))
            out.writeUTF(it.text.take(500))
        }
        out.flush()
    }

    fun readChat(input: DataInputStream): CompanionChatSnapshot {
        require(input.readUnsignedByte() == CHAT_SNAPSHOT)
        val status = input.readUTF()
        require(status in CompanionChatSnapshot.STATUSES)
        val count = input.readUnsignedByte()
        require(count <= 30)
        val messages = List(count) {
            val author = input.readUTF()
            val text = input.readUTF()
            require(author.length <= 80 && text.length <= 500)
            CompanionChatMessage(author,text)
        }
        return CompanionChatSnapshot(status,messages)
    }

    fun readJpeg(input: DataInputStream): ByteArray {
        val length = input.readInt()
        require(length in 4..MAX_JPEG)
        val bytes = ByteArray(length).also(input::readFully)
        require(bytes[0].toInt() and 255 == 255 && bytes[1].toInt() and 255 == 216)
        return bytes
    }
}

/** Session identity, capabilities and status exposed to the UI; never a secret. */
internal data class CompanionPeer(val id: String,val name: String,val address: String,
    val status: String = "pending",val rttMs: Long? = null,
    val cameraAllowed: Boolean = false)

/** Independent least-privilege live roles; one camera and one monitor in this
 * milestone, optionally on the same approved device. */
internal data class CompanionLiveRoles(val cameraId: String?,val programId: String?) {
    val ids: Set<String> get() = setOfNotNull(cameraId,programId)
    fun cameraAllowed(id: String) = id == cameraId
    fun programAllowed(id: String) = id == programId
}

internal data class CompanionLiveSelection(val camera: CompanionPeer?,val program: CompanionPeer?)
