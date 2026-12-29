package za.co.dumbdumbdatacenter.blockbridge.protocol

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/** One Bedrock game packet: its ID and payload (without the header). */
class Frame(val id: Int, val payload: ByteArray) {
    override fun toString() = "Frame(id=$id, ${payload.size} bytes)"
}

/**
 * Bedrock packet IDs used by the hand-off. Names follow Mojang's bedrock-protocol-docs.
 */
object PacketId {
    const val LOGIN = 1
    const val PLAY_STATUS = 2
    const val RESOURCE_PACKS_INFO = 6
    const val RESOURCE_PACK_STACK = 7
    const val RESOURCE_PACK_CLIENT_RESPONSE = 8
    const val START_GAME = 11
    const val REQUEST_CHUNK_RADIUS = 69
    const val CHUNK_RADIUS_UPDATED = 70
    const val TRANSFER = 85
    const val SET_LOCAL_PLAYER_AS_INITIALISED = 113
    const val CLIENT_CACHE_STATUS = 129
    const val NETWORK_SETTINGS = 143
    const val PLAYER_AUTH_INPUT = 144
    const val CREATIVE_CONTENT = 145
    const val ITEM_REGISTRY = 162
    const val REQUEST_NETWORK_SETTINGS = 193
    const val JIGSAW_STRUCTURE_DATA = 313
    const val VOXEL_SHAPES = 337
}

/**
 * A NetherNet message carries one Bedrock batch: varuint-length-prefixed packets, with no 0xFE
 * prefix and no encryption (DTLS already protects it). After NetworkSettings every batch starts
 * with a compression byte: 0x00 raw deflate, 0xFF none.
 */
object BatchCodec {
    const val COMPRESSION_THRESHOLD = 256
    const val MAX_BATCH_SIZE = 4 shl 20

    fun encode(frames: List<Frame>, compressed: Boolean): ByteArray {
        val body = ByteWriter()
        for (f in frames) {
            val pk = ByteWriter().varuint32(f.id.toLong()).bytes(f.payload).toByteArray() // sub-client IDs are 0
            body.varuint32(pk.size.toLong()).bytes(pk)
        }
        val plain = body.toByteArray()
        if (!compressed) return plain
        if (plain.size < COMPRESSION_THRESHOLD) return byteArrayOf(0xff.toByte()) + plain
        return byteArrayOf(0) + deflate(plain)
    }

    fun decode(data: ByteArray, compressed: Boolean): List<Frame> {
        var plain = data
        if (compressed) {
            if (data.isEmpty()) throw ProtocolException("empty batch")
            plain = when (data[0].toInt() and 0xff) {
                0xff -> data.copyOfRange(1, data.size)
                0x00 -> inflate(data.copyOfRange(1, data.size))
                else -> throw ProtocolException("unsupported compression ${data[0].toInt() and 0xff}")
            }
        }
        val r = ByteReader(plain)
        val frames = ArrayList<Frame>()
        while (r.remaining > 0) {
            val len = r.varuint32()
            if (len == 0L || len > r.remaining) throw ProtocolException("bad packet length $len")
            val pk = ByteReader(r.bytes(len.toInt()))
            val header = pk.varuint32()
            frames += Frame((header and 0x3ff).toInt(), pk.rest())
        }
        return frames
    }

    private fun deflate(plain: ByteArray): ByteArray {
        val d = Deflater(6, true)
        try {
            d.setInput(plain)
            d.finish()
            val out = ByteArrayOutputStream(plain.size / 2 + 16)
            val buf = ByteArray(8192)
            while (!d.finished()) out.write(buf, 0, d.deflate(buf))
            return out.toByteArray()
        } finally {
            d.end()
        }
    }

    private fun inflate(compressed: ByteArray): ByteArray {
        val inf = Inflater(true)
        try {
            inf.setInput(compressed)
            val out = ByteArrayOutputStream(compressed.size * 3 + 16)
            val buf = ByteArray(8192)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                out.write(buf, 0, n)
                if (out.size() > MAX_BATCH_SIZE) throw ProtocolException("batch too large")
            }
            return out.toByteArray()
        } catch (e: DataFormatException) {
            throw ProtocolException("inflate: ${e.message}", e)
        } finally {
            inf.end()
        }
    }
}

/**
 * NetherNet data channel messages are prefixed with one byte that counts the segments still to
 * come. A message bigger than the peer's max-message-size is split, the counter going down to 0.
 */
object Segments {
    /** vanilla's a=max-message-size (256 KiB) minus the counter byte. */
    const val DEFAULT_MAX_SEGMENT = 262143

    fun split(message: ByteArray, maxSegment: Int = DEFAULT_MAX_SEGMENT): List<ByteArray> {
        require(maxSegment > 0)
        val total = if (message.isEmpty()) 1 else (message.size - 1) / maxSegment + 1
        if (total > 256) throw ProtocolException("message of ${message.size} bytes needs $total segments")
        return (0 until total).map { i ->
            val start = i * maxSegment
            val end = minOf(message.size, start + maxSegment)
            byteArrayOf((total - 1 - i).toByte()) + message.copyOfRange(start, end)
        }
    }
}

/** Reassembles segmented messages. Not thread-safe; feed it from one thread. */
class SegmentAssembler(private val maxMessage: Int = 4 shl 20) {
    private val pending = ByteArrayOutputStream()
    private var left = 0

    /** Returns a complete message, or null while more segments are expected. */
    fun accept(segment: ByteArray): ByteArray? {
        if (segment.size < 2) throw ProtocolException("segment too short")
        val remaining = segment[0].toInt() and 0xff
        if (left > 0 && left - 1 != remaining) {
            throw ProtocolException("invalid segment counter: expected ${left - 1}, got $remaining")
        }
        if (pending.size() + segment.size - 1 > maxMessage) throw ProtocolException("message too large")
        left = remaining
        pending.write(segment, 1, segment.size - 1)
        if (left > 0) return null
        return pending.toByteArray().also { pending.reset() }
    }
}

/**
 * The Transfer packet's payload: where the console should go next. From protocol 2259 (1.26.70)
 * the packet ends with an optional "Server Transfer Settings" struct, written here as absent.
 */
fun transferPayload(host: String, port: Int, protocol: Int = Templates.RECORDED_PROTOCOL): ByteArray = ByteWriter()
    .string(host)
    .u16le(port)
    .bool(false) // reload world
    .bool(false) // no gathering join info
    .apply { if (protocol >= Templates.PROTOCOL_26_70) bool(false) } // no transfer UI options
    .toByteArray()

/**
 * A deliberately tiny Bedrock "server": just enough of the login sequence for a console to believe
 * it joined a world, then a Transfer to the real server. Sending the Transfer any earlier is
 * silently ignored by the console. The Login packet is never parsed or stored: the real server
 * authenticates the player after the transfer.
 *
 * Ported from FlowLabsWorks/NetherNetProxy's serveTransfer (MIT).
 */
class HandoffHandshake(
    private val host: String,
    private val port: Int,
    private val listener: Listener = object : Listener {},
) {
    interface Listener {
        fun onPacketIn(frame: Frame) {}
        fun onPacketOut(frame: Frame) {}
        fun onClientProtocol(protocol: Int) {}
        fun onStage(stage: String) {}
    }

    var compressed = false
        private set

    /** The protocol the console announced in RequestNetworkSettings; picks the packet layouts. */
    var clientProtocol = Templates.RECORDED_PROTOCOL
        private set

    /** True once the Transfer packet has been produced. */
    var transferred = false
        private set

    /** Handles one complete incoming message and returns the messages to send back, in order. */
    fun onMessage(message: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        fun send(vararg frames: Frame) {
            frames.forEach(listener::onPacketOut)
            out += BatchCodec.encode(frames.toList(), compressed)
        }
        for (f in BatchCodec.decode(message, compressed)) {
            if (f.id != PacketId.PLAYER_AUTH_INPUT) listener.onPacketIn(f)
            when (f.id) {
                PacketId.REQUEST_NETWORK_SETTINGS -> {
                    if (f.payload.size >= 4) {
                        clientProtocol = ByteReader(f.payload).u32be().toInt()
                        listener.onClientProtocol(clientProtocol)
                    }
                    // Sent in the old, uncompressed format; compression applies to everything after it.
                    send(Frame(PacketId.NETWORK_SETTINGS, Templates.networkSettings(clientProtocol)))
                    compressed = true
                    listener.onStage("network settings")
                }
                PacketId.LOGIN -> {
                    send(Frame(PacketId.PLAY_STATUS, Templates.PLAY_STATUS_LOGIN_SUCCESS))
                    send(Frame(PacketId.RESOURCE_PACKS_INFO, Templates.RESOURCE_PACKS_INFO))
                    listener.onStage("login")
                }
                PacketId.RESOURCE_PACK_CLIENT_RESPONSE -> {
                    if (f.payload.isEmpty()) throw ProtocolException("empty resource pack response")
                    // varuint status: 0 refused, 1 send packs, 2 all packs downloaded, 3 stack finished.
                    when (f.payload[0].toInt()) {
                        0 -> throw ProtocolException("console refused resource packs")
                        3 -> {
                            send(
                                Frame(PacketId.JIGSAW_STRUCTURE_DATA, Templates.JIGSAW_STRUCTURE_DATA),
                                Frame(PacketId.VOXEL_SHAPES, Templates.VOXEL_SHAPES),
                                Frame(PacketId.START_GAME, Templates.START_GAME),
                                Frame(PacketId.ITEM_REGISTRY, Templates.ITEM_REGISTRY),
                            )
                            listener.onStage("start game")
                        }
                        else -> {
                            send(Frame(PacketId.RESOURCE_PACK_STACK, Templates.RESOURCE_PACK_STACK))
                            listener.onStage("resource packs")
                        }
                    }
                }
                PacketId.REQUEST_CHUNK_RADIUS -> {
                    send(
                        Frame(PacketId.CHUNK_RADIUS_UPDATED, Templates.CHUNK_RADIUS_UPDATED),
                        Frame(PacketId.PLAY_STATUS, Templates.PLAY_STATUS_SPAWN),
                        Frame(PacketId.CREATIVE_CONTENT, Templates.CREATIVE_CONTENT),
                    )
                    listener.onStage("spawn")
                }
                PacketId.SET_LOCAL_PLAYER_AS_INITIALISED -> {
                    if (!transferred) {
                        send(Frame(PacketId.TRANSFER, transferPayload(host, port, clientProtocol)))
                        transferred = true
                        listener.onStage("transfer")
                    }
                }
            }
        }
        return out
    }
}
