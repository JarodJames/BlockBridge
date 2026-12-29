package za.co.dumbdumbdatacenter.blockbridge.protocol

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/*
 * NetherNet LAN discovery (UDP 7551), as implemented by go-nethernet's `discovery` package and
 * CloudburstMC's NetherNetDiscovery (the library Geyser uses). See docs/PROTOCOL_FINDINGS.md.
 *
 *   datagram = HMAC-SHA256(key, payload) || AES-256-ECB-PKCS7(key, payload)
 *   key      = SHA-256(uint64 LE 0xdeadbeef)
 *   payload  = u16le length | u16le id | u64le senderId | u64le version | body
 *
 * version is 0 before 1.26.70 and 1 from it. 1.26.70 also wraps signals in Reliable (id 3),
 * answered by Acknowledgement (id 4): see df-mc/go-nethernet discovery/reliable.go.
 */

// AES-ECB is what Minecraft uses for LAN discovery; it is a wire format here, not a security choice.
@android.annotation.SuppressLint("GetInstance")
object DiscoveryCrypto {
    /** SHA-256 of 0xdeadbeef as a little-endian uint64 (vanilla's "application ID"). */
    val KEY: ByteArray = MessageDigest.getInstance("SHA-256")
        .digest(byteArrayOf(0xef.toByte(), 0xbe.toByte(), 0xad.toByte(), 0xde.toByte(), 0, 0, 0, 0))

    private val keySpec = SecretKeySpec(KEY, "AES")

    // Java's "PKCS5Padding" is PKCS#7 for AES's 16-byte blocks.
    fun encrypt(plain: ByteArray): ByteArray =
        Cipher.getInstance("AES/ECB/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, keySpec) }.doFinal(plain)

    fun decrypt(cipherText: ByteArray): ByteArray = try {
        Cipher.getInstance("AES/ECB/PKCS5Padding").apply { init(Cipher.DECRYPT_MODE, keySpec) }.doFinal(cipherText)
    } catch (e: Exception) {
        throw ProtocolException("decrypt failed: ${e.message}", e)
    }

    fun checksum(payload: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(KEY, "HmacSHA256")) }.doFinal(payload)
}

sealed class DiscoveryPacket {
    abstract val id: Int

    /** Broadcast by a console looking for LAN worlds. */
    data object Request : DiscoveryPacket() {
        override val id = 0
    }

    /** A host's world card. [applicationData] is normally a [ServerData]. */
    class Response(val applicationData: ByteArray) : DiscoveryPacket() {
        override val id = 1
        override fun toString() = "Response(${applicationData.size} bytes)"
    }

    /** A signaling message for [recipientId], whose [data] is a [Signal] in text form. */
    data class Message(val recipientId: Long, val data: String) : DiscoveryPacket() {
        override val id = 2
    }

    /**
     * 1.26.70+: a [Message] the sender repeats until it gets an [Acknowledgement] with the same
     * [nonce] and [sequence]. [innerSenderId] is the sender ID in the wrapped message's header.
     */
    data class Reliable(
        val recipientId: Long,
        val nonce: Long,
        val sequence: Long,
        val innerSenderId: Long,
        val message: Message,
    ) : DiscoveryPacket() {
        override val id = 3
    }

    /** 1.26.70+: the answer to every [Reliable], repeats included. [recipientId] is its sender. */
    data class Acknowledgement(val recipientId: Long, val nonce: Long, val sequence: Long) : DiscoveryPacket() {
        override val id = 4
    }
}

/** [version] is the sender's discovery version: 0 before 1.26.70, 1 from it. */
class DecodedDiscovery(val senderId: Long, val packet: DiscoveryPacket, val version: Long = 0)

object DiscoveryCodec {
    const val PORT = 7551

    /** The header version vanilla writes since 1.26.70. Older peers write 0 and ignore it. */
    const val VERSION_RELIABLE = 1L

    /** Vanilla declares at most this much message data, but sends all of it. */
    const val MAX_DECLARED_MESSAGE_DATA = 1140

    /** Decrypted size of a Message before its data: 2+2+8+8 header, 8 recipient, 4 length. */
    const val MESSAGE_HEADER_LENGTH = 32

    private const val HEADER_LENGTH = 20 // length + id + sender + version
    private const val MAC_LENGTH = 32

    /** Encrypts and signs one packet. [version] 0 is the pre-1.26.70 layout (zero bytes). */
    fun encode(packet: DiscoveryPacket, senderId: Long, version: Long = 0): ByteArray {
        val payload = payload(packet, senderId, version)
        return DiscoveryCrypto.checksum(payload) + DiscoveryCrypto.encrypt(payload)
    }

    /** The decrypted payload: u16 length prefix, header, body. */
    internal fun payload(packet: DiscoveryPacket, senderId: Long, version: Long): ByteArray {
        val body = ByteWriter()
        body.u16le(packet.id).u64le(senderId).u64le(version)
        var length: Int
        when (packet) {
            DiscoveryPacket.Request -> length = body.size + 2
            is DiscoveryPacket.Response -> {
                val hex = Hex.encode(packet.applicationData).toByteArray(Charsets.US_ASCII)
                body.u32le(hex.size.toLong()).bytes(hex)
                length = body.size + 2
            }
            is DiscoveryPacket.Message -> {
                val data = packet.data.toByteArray(Charsets.UTF_8)
                val declared = minOf(data.size, MAX_DECLARED_MESSAGE_DATA)
                body.u64le(packet.recipientId).u32le(declared.toLong()).bytes(data)
                length = MESSAGE_HEADER_LENGTH + declared
            }
            is DiscoveryPacket.Reliable -> {
                body.u64le(packet.recipientId).u64le(packet.nonce).u64le(packet.sequence)
                    .bytes(payload(packet.message, packet.innerSenderId, version))
                length = body.size + 2
            }
            is DiscoveryPacket.Acknowledgement -> {
                body.u64le(packet.recipientId).u64le(packet.nonce).u64le(packet.sequence)
                length = body.size + 2
            }
        }
        return ByteWriter(body.size + 2).u16le(length).bytes(body.toByteArray()).toByteArray()
    }

    /** Decrypts and verifies one datagram. Throws [ProtocolException] for anything malformed. */
    fun decode(datagram: ByteArray, length: Int = datagram.size): DecodedDiscovery {
        if (length < MAC_LENGTH + 16 || (length - MAC_LENGTH) % 16 != 0) {
            throw ProtocolException("invalid datagram length $length")
        }
        val mac = datagram.copyOfRange(0, MAC_LENGTH)
        val payload = DiscoveryCrypto.decrypt(datagram.copyOfRange(MAC_LENGTH, length))
        if (!MessageDigest.isEqual(mac, DiscoveryCrypto.checksum(payload))) {
            throw ProtocolException("checksum mismatch")
        }
        return decodePayload(payload)
    }

    private fun decodePayload(payload: ByteArray): DecodedDiscovery {
        if (payload.size < HEADER_LENGTH) throw ProtocolException("payload too short (${payload.size})")
        val r = ByteReader(payload)
        // Vanilla counts the whole payload (inclusive); older senders exclude the 2 length bytes.
        // Either is accepted, but a payload shorter than it claims is dropped, as vanilla does.
        val declared = r.u16le()
        if (payload.size < declared) throw ProtocolException("payload ${payload.size} shorter than declared $declared")
        val id = r.u16le()
        val sender = r.u64le()
        val version = r.u64le()
        val packet = when (id) {
            0 -> DiscoveryPacket.Request
            1 -> {
                r.u32le() // nested length: vanilla ignores it and reads to the end
                DiscoveryPacket.Response(Hex.decode(String(r.rest(), Charsets.US_ASCII)))
            }
            2 -> readMessage(r)
            3 -> {
                val recipient = r.u64le()
                val nonce = r.u64le()
                val sequence = r.u64le()
                val inner = decodePayload(r.rest())
                val message = inner.packet as? DiscoveryPacket.Message
                    ?: throw ProtocolException("reliable packet wraps packet id ${inner.packet.id}")
                DiscoveryPacket.Reliable(recipient, nonce, sequence, inner.senderId, message)
            }
            4 -> DiscoveryPacket.Acknowledgement(r.u64le(), r.u64le(), r.u64le())
            else -> throw ProtocolException("unknown discovery packet id $id")
        }
        return DecodedDiscovery(sender, packet, version)
    }

    private fun readMessage(r: ByteReader): DiscoveryPacket.Message {
        val recipient = r.u64le()
        r.u32le() // declared data length, capped at 1140: the data runs to the end
        return DiscoveryPacket.Message(recipient, String(r.rest(), Charsets.UTF_8))
    }
}

/** The "world card" shown in the console's LAN list. Layout version 7 (Bedrock 1.26.x). */
data class ServerData(
    val serverName: String,
    val protocol: Int,
    val version: String,
    val levelName: String,
    val gameType: Int = GAME_TYPE_SURVIVAL,
    val playerCount: Int,
    val maxPlayerCount: Int,
    val editorWorld: Boolean = false,
    val hardcore: Boolean = false,
    val acceptsOnlineAuth: Boolean = true,
    val acceptsSelfSignedAuth: Boolean = true,
    val nonce: String,
    /** 4 = LAN used as the signaling channel for NetherNet. */
    val connectionType: Int = CONNECTION_TYPE_LAN,
) {
    fun encode(): ByteArray = ByteWriter()
        .u8(VERSION)
        .string(serverName)
        .varint32(protocol)
        .string(version)
        .string(levelName)
        .varint32(playerCount)
        .varint32(maxPlayerCount)
        .varint32(gameType)
        .bool(editorWorld)
        .bool(hardcore)
        .bool(acceptsOnlineAuth)
        .bool(acceptsSelfSignedAuth)
        .string(nonce)
        .varint32(connectionType)
        .toByteArray()

    companion object {
        const val VERSION = 7
        const val GAME_TYPE_SURVIVAL = 0
        const val GAME_TYPE_CREATIVE = 1
        const val GAME_TYPE_ADVENTURE = 2
        const val CONNECTION_TYPE_LAN = 4

        /**
         * Vanilla hosts advertise their version as "1.26.63"; Geyser reports "26.63". PC clients
         * list either, but a PS4 on 26.62 ignored the short form, so cards always use the long one.
         */
        fun vanillaVersion(version: String): String {
            val v = version.trim()
            return if (Regex("""\d+(\.\d+)+""").matches(v) && !v.startsWith("1.")) "1.$v" else v
        }

        /** A server name as a vanilla host would send it: no § codes, no wrapping quotes. */
        fun cleanServerName(name: String): String {
            val s = stripFormatting(name).trim()
            return if (s.length >= 2 && s.first() == '"' && s.last() == '"') s.substring(1, s.length - 1).trim() else s
        }

        /** 16 lowercase hex digits, the same length as a vanilla host's nonce. */
        fun newNonce(random: java.util.Random = java.security.SecureRandom()): String =
            Hex.encode(ByteArray(8).also { random.nextBytes(it) })

        fun decode(data: ByteArray): ServerData {
            val r = ByteReader(data)
            val v = r.u8()
            if (v != VERSION) throw ProtocolException("ServerData version $v, expected $VERSION")
            val name = r.string()
            val protocol = r.varint32()
            val version = r.string()
            val level = r.string()
            val players = r.varint32()
            val max = r.varint32()
            val gameType = r.varint32()
            val editor = r.bool()
            val hardcore = r.bool()
            val online = r.bool()
            val selfSigned = r.bool()
            val nonce = r.string()
            val connectionType = r.varint32()
            if (r.remaining != 0) throw ProtocolException("${r.remaining} unread bytes in ServerData")
            return ServerData(name, protocol, version, level, gameType, players, max, editor, hardcore, online, selfSigned, nonce, connectionType)
        }
    }
}
