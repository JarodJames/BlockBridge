package za.co.dumbdumbdatacenter.blockbridge.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BedrockTest {
    @Test
    fun batchRoundTripsUncompressedAndCompressed() {
        val frames = listOf(Frame(1, byteArrayOf(1, 2, 3)), Frame(PacketId.START_GAME, Templates.START_GAME))
        for (compressed in listOf(false, true)) {
            val decoded = BatchCodec.decode(BatchCodec.encode(frames, compressed), compressed)
            assertEquals(frames.map { it.id }, decoded.map { it.id })
            frames.zip(decoded).forEach { (a, b) -> assertArrayEquals(a.payload, b.payload) }
        }
    }

    @Test
    fun smallCompressedBatchUsesNoneAndLargeUsesDeflate() {
        val small = BatchCodec.encode(listOf(Frame(2, ByteArray(4))), true)
        assertEquals(0xff, small[0].toInt() and 0xff)
        val large = BatchCodec.encode(listOf(Frame(2, ByteArray(1000))), true)
        assertEquals(0x00, large[0].toInt())
        assertTrue("1000 zero bytes must shrink", large.size < 100)
    }

    @Test
    fun uncompressedBatchLayout() {
        // varuint length 4, then header varuint 143 (0x8f 0x01), then payload 0xAA 0xBB
        assertArrayEquals(byteArrayOf(4, 0x8f.toByte(), 1, 0xAA.toByte(), 0xBB.toByte()),
            BatchCodec.encode(listOf(Frame(143, byteArrayOf(0xAA.toByte(), 0xBB.toByte()))), false))
    }

    @Test
    fun decodeRejectsGarbage() {
        listOf(byteArrayOf(5, 1), byteArrayOf(0)).forEach {
            try {
                BatchCodec.decode(it, false)
                throw AssertionError("expected failure")
            } catch (_: ProtocolException) {
            }
        }
        try {
            BatchCodec.decode(byteArrayOf(0x01, 0x00), true)
            throw AssertionError("expected failure")
        } catch (_: ProtocolException) {
        }
    }

    @Test
    fun transferPayloadLayout() {
        val want = byteArrayOf(21) + "minecraft.fa-fo.co.za".toByteArray() + byteArrayOf(0xBC.toByte(), 0x4A, 0, 0) // 19132 = 0x4ABC, little-endian
        assertArrayEquals(want, transferPayload("minecraft.fa-fo.co.za", 19132))
    }

    @Test
    fun segmentsSplitAndReassemble() {
        val msg = ByteArray(25) { it.toByte() }
        val segs = Segments.split(msg, 10)
        assertEquals(listOf(2, 1, 0), segs.map { it[0].toInt() })
        val asm = SegmentAssembler()
        assertNull(asm.accept(segs[0]))
        assertNull(asm.accept(segs[1]))
        assertArrayEquals(msg, asm.accept(segs[2]))
        // A small message is a single segment with counter 0.
        assertEquals(1, Segments.split(byteArrayOf(1, 2), 10).size)
    }

    @Test
    fun assemblerRejectsBrokenPromise() {
        val asm = SegmentAssembler()
        asm.accept(byteArrayOf(2, 1))
        try {
            asm.accept(byteArrayOf(0, 1))
            throw AssertionError("expected failure")
        } catch (_: ProtocolException) {
        }
    }

    @Test
    fun startGameTemplateCarriesTransferName() {
        val s = String(Templates.START_GAME, Charsets.ISO_8859_1)
        assertTrue(s.contains("transfer"))
        assertFalse(s.contains("survival"))
        assertTrue(s.contains(Templates.RECORDED_VERSION))
    }

    /** Plays the console's side of a 26.60 join and checks the bridge answers like NetherNetProxy. */
    @Test
    fun handshakeEndsWithTransfer() {
        val stages = ArrayList<String>()
        var lastProtocol = 0
        val hs = HandoffHandshake("minecraft.fa-fo.co.za", 19132, object : HandoffHandshake.Listener {
            override fun onStage(stage: String) { stages += stage }
            override fun onClientProtocol(protocol: Int) { lastProtocol = protocol }
        })

        fun console(id: Int, payload: ByteArray = ByteArray(0)) =
            hs.onMessage(BatchCodec.encode(listOf(Frame(id, payload)), hs.compressed))

        fun ids(out: List<ByteArray>) = out.flatMap { BatchCodec.decode(it, true) }.map { it.id }

        // RequestNetworkSettings is answered uncompressed.
        val ns = console(PacketId.REQUEST_NETWORK_SETTINGS, byteArrayOf(0, 0, 0x08, 0xB1.toByte()))
        assertEquals(listOf(PacketId.NETWORK_SETTINGS), BatchCodec.decode(ns.single(), false).map { it.id })
        assertTrue(hs.compressed)
        assertEquals(2225, lastProtocol)

        assertEquals(listOf(PacketId.PLAY_STATUS, PacketId.RESOURCE_PACKS_INFO), ids(console(PacketId.LOGIN, ByteArray(500))))
        assertEquals(emptyList<Int>(), ids(console(PacketId.CLIENT_CACHE_STATUS, byteArrayOf(0))))
        assertEquals(listOf(PacketId.RESOURCE_PACK_STACK), ids(console(PacketId.RESOURCE_PACK_CLIENT_RESPONSE, byteArrayOf(2, 0, 0))))
        assertEquals(
            listOf(PacketId.JIGSAW_STRUCTURE_DATA, PacketId.VOXEL_SHAPES, PacketId.START_GAME, PacketId.ITEM_REGISTRY),
            ids(console(PacketId.RESOURCE_PACK_CLIENT_RESPONSE, byteArrayOf(3, 0))),
        )
        assertEquals(
            listOf(PacketId.CHUNK_RADIUS_UPDATED, PacketId.PLAY_STATUS, PacketId.CREATIVE_CONTENT),
            ids(console(PacketId.REQUEST_CHUNK_RADIUS, byteArrayOf(0x20, 0))),
        )
        assertFalse(hs.transferred)
        val transfer = console(PacketId.SET_LOCAL_PLAYER_AS_INITIALISED, byteArrayOf(1))
        val frame = transfer.flatMap { BatchCodec.decode(it, true) }.single()
        assertEquals(PacketId.TRANSFER, frame.id)
        assertArrayEquals(transferPayload("minecraft.fa-fo.co.za", 19132), frame.payload)
        assertTrue(hs.transferred)
        assertEquals(listOf("network settings", "login", "resource packs", "start game", "spawn", "transfer"), stages)
        // A 26.60 console gets the 2225 layouts.
        assertEquals(10, BatchCodec.decode(ns.single(), false).single().payload.size)
    }

    /** A 26.70 console (protocol 2259) needs the SCTP byte in NetworkSettings and the UI-options flag in Transfer. */
    @Test
    fun handshakeSpeaks2259() {
        val hs = HandoffHandshake("minecraft.fa-fo.co.za", 19132)
        fun console(id: Int, payload: ByteArray = ByteArray(0)) =
            hs.onMessage(BatchCodec.encode(listOf(Frame(id, payload)), hs.compressed))

        val ns = console(PacketId.REQUEST_NETWORK_SETTINGS, byteArrayOf(0, 0, 0x08, 0xD3.toByte())) // 2259
        assertEquals(2259, hs.clientProtocol)
        assertArrayEquals(Templates.NETWORK_SETTINGS + byteArrayOf(0), BatchCodec.decode(ns.single(), false).single().payload)

        val frame = console(PacketId.SET_LOCAL_PLAYER_AS_INITIALISED, byteArrayOf(1)).flatMap { BatchCodec.decode(it, true) }.single()
        assertArrayEquals(transferPayload("minecraft.fa-fo.co.za", 19132) + byteArrayOf(0), frame.payload)
    }
}
