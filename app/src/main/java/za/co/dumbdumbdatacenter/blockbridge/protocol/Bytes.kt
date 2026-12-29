package za.co.dumbdumbdatacenter.blockbridge.protocol

import java.io.ByteArrayOutputStream

/** Thrown for any malformed input from the network. Never crashes the bridge; the packet is dropped. */
class ProtocolException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Little-endian writer with Bedrock's varint flavours. */
class ByteWriter(initial: Int = 64) {
    private val out = ByteArrayOutputStream(initial)

    val size: Int get() = out.size()

    fun u8(v: Int) = apply { out.write(v and 0xff) }
    fun bool(v: Boolean) = u8(if (v) 1 else 0)
    fun u16le(v: Int) = apply { u8(v); u8(v ushr 8) }
    fun u32le(v: Long) = apply { for (i in 0 until 4) u8((v ushr (8 * i)).toInt()) }
    fun u64le(v: Long) = apply { for (i in 0 until 8) u8((v ushr (8 * i)).toInt()) }
    fun bytes(b: ByteArray) = apply { out.write(b) }
    fun zeros(n: Int) = apply { repeat(n) { out.write(0) } }

    fun varuint32(value: Long) = apply {
        var v = value and 0xffffffffL
        while (v >= 0x80) {
            u8(((v and 0x7f) or 0x80).toInt())
            v = v ushr 7
        }
        u8(v.toInt())
    }

    /** Zig-zag encoded varint32, as Bedrock and go-nethernet write ints in ServerData. */
    fun varint32(v: Int) = varuint32(((v shl 1) xor (v shr 31)).toLong() and 0xffffffffL)

    fun string(s: String) = apply {
        val b = s.toByteArray(Charsets.UTF_8)
        varuint32(b.size.toLong())
        bytes(b)
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

/** Little-endian reader over a byte array, with bounds checks that raise [ProtocolException]. */
class ByteReader(private val data: ByteArray, private var pos: Int = 0, private val end: Int = data.size) {
    val remaining: Int get() = end - pos
    val position: Int get() = pos

    private fun need(n: Int) {
        if (n < 0 || remaining < n) throw ProtocolException("unexpected end of data (need $n, have $remaining)")
    }

    fun u8(): Int {
        need(1)
        return data[pos++].toInt() and 0xff
    }

    fun bool(): Boolean = u8() != 0
    fun u16le(): Int = u8() or (u8() shl 8)
    fun u32le(): Long {
        var v = 0L
        for (i in 0 until 4) v = v or (u8().toLong() shl (8 * i))
        return v
    }

    fun u64le(): Long {
        var v = 0L
        for (i in 0 until 8) v = v or (u8().toLong() shl (8 * i))
        return v
    }

    fun u32be(): Long {
        var v = 0L
        for (i in 0 until 4) v = (v shl 8) or u8().toLong()
        return v
    }

    fun bytes(n: Int): ByteArray {
        need(n)
        return data.copyOfRange(pos, pos + n).also { pos += n }
    }

    fun skip(n: Int) {
        need(n)
        pos += n
    }

    fun rest(): ByteArray = bytes(remaining)

    fun varuint32(): Long {
        var v = 0L
        var shift = 0
        while (shift < 35) {
            val b = u8()
            v = v or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) return v and 0xffffffffL
            shift += 7
        }
        throw ProtocolException("varuint32 did not terminate after 5 bytes")
    }

    fun varint32(): Int {
        val u = varuint32().toInt()
        return (u ushr 1) xor -(u and 1)
    }

    fun string(): String {
        val len = varuint32()
        if (len > remaining) throw ProtocolException("string length $len exceeds remaining $remaining bytes")
        return String(bytes(len.toInt()), Charsets.UTF_8)
    }
}

object Hex {
    private val digits = "0123456789abcdef".toCharArray()

    fun encode(b: ByteArray): String {
        val out = CharArray(b.size * 2)
        b.forEachIndexed { i, v ->
            out[2 * i] = digits[(v.toInt() shr 4) and 0xf]
            out[2 * i + 1] = digits[v.toInt() and 0xf]
        }
        return String(out)
    }

    fun decode(s: String): ByteArray {
        val clean = s.filterNot { it.isWhitespace() }
        if (clean.length % 2 != 0) throw ProtocolException("odd-length hex")
        return ByteArray(clean.length / 2) { i ->
            val hi = Character.digit(clean[2 * i], 16)
            val lo = Character.digit(clean[2 * i + 1], 16)
            if (hi < 0 || lo < 0) throw ProtocolException("invalid hex digit")
            ((hi shl 4) or lo).toByte()
        }
    }
}

/** NetherNet IDs are unsigned 64-bit numbers carried in a Long. */
fun Long.toUnsignedString(): String = java.lang.Long.toUnsignedString(this)
