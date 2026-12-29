package za.co.dumbdumbdatacenter.blockbridge.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Vectors:
 *  - ServerData bytes are copied from go-nethernet discovery/server_data_test.go.
 *  - Sealed packets were produced independently with .NET's AES-ECB/PKCS7 and HMACSHA256
 *    (System.Security.Cryptography), following go-nethernet's Marshal layout.
 *  - Behavioural cases mirror go-nethernet discovery/packet_test.go.
 */
class DiscoveryTest {
    private fun hex(s: String) = Hex.decode(s)

    @Test
    fun keyIsSha256OfLittleEndianDeadbeef() {
        assertEquals("eed4c37861936c6ebb91ab9d195c1b489de46362d3bb8e30d8aab08bf217e6f3", Hex.encode(DiscoveryCrypto.KEY))
    }

    @Test
    fun encodesRequestExactlyLikeIndependentImplementation() {
        val sealed = DiscoveryCodec.encode(DiscoveryPacket.Request, 0x1020304050607080L)
        assertEquals(REQUEST_SEALED, Hex.encode(sealed))
    }

    @Test
    fun encodesMessageExactlyLikeIndependentImplementation() {
        val sealed = DiscoveryCodec.encode(DiscoveryPacket.Message(2, "Ping"), 1)
        assertEquals(MESSAGE_SEALED, Hex.encode(sealed))
    }

    @Test
    fun decodesIndependentVectors() {
        val req = DiscoveryCodec.decode(hex(REQUEST_SEALED))
        assertEquals(0x1020304050607080L, req.senderId)
        assertTrue(req.packet is DiscoveryPacket.Request)

        val msg = DiscoveryCodec.decode(hex(MESSAGE_SEALED))
        assertEquals(1L, msg.senderId)
        assertEquals(DiscoveryPacket.Message(2, "Ping"), msg.packet)
    }

    @Test
    fun rejectsTamperedChecksumAndCiphertext() {
        val good = hex(REQUEST_SEALED)
        for (index in listOf(0, 40)) {
            val bad = good.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertThrows { DiscoveryCodec.decode(bad) }
        }
        assertThrows { DiscoveryCodec.decode(good.copyOf(good.size - 1)) }
        assertThrows { DiscoveryCodec.decode(ByteArray(10)) }
    }

    @Test
    fun acceptsInclusiveAndLegacyExclusiveLength() {
        for (length in listOf(20, 18)) {
            val decoded = DiscoveryCodec.decode(seal(requestPayload(0x1020304050607080L, length)))
            assertTrue(decoded.packet is DiscoveryPacket.Request)
            assertEquals(0x1020304050607080L, decoded.senderId)
        }
    }

    @Test
    fun rejectsPayloadShorterThanDeclared() {
        assertThrows { DiscoveryCodec.decode(seal(requestPayload(1, 21))) }
    }

    @Test
    fun capsDeclaredMessageLengthButSendsAllData() {
        val data = "a".repeat(DiscoveryCodec.MAX_DECLARED_MESSAGE_DATA + 100)
        val sealed = DiscoveryCodec.encode(DiscoveryPacket.Message(2, data), 1)
        val payload = DiscoveryCrypto.decrypt(sealed.copyOfRange(32, sealed.size))
        val r = ByteReader(payload)
        assertEquals(DiscoveryCodec.MESSAGE_HEADER_LENGTH + DiscoveryCodec.MAX_DECLARED_MESSAGE_DATA, r.u16le())
        r.skip(2 + 8 + 8 + 8)
        assertEquals(DiscoveryCodec.MAX_DECLARED_MESSAGE_DATA.toLong(), r.u32le())
        assertEquals(data, String(r.rest()))
        assertEquals(DiscoveryPacket.Message(2, data), DiscoveryCodec.decode(sealed).packet)
    }

    @Test
    fun ignoresNestedLengthsLikeVanilla() {
        val message = raw(2) { it.u64le(2).u32le(0xffff).bytes("Ping".toByteArray()) }
        assertEquals(DiscoveryPacket.Message(2, "Ping"), DiscoveryCodec.decode(message).packet)

        val response = raw(1) { it.u32le(2).bytes("0a0b0c".toByteArray()) }
        val pk = DiscoveryCodec.decode(response).packet as DiscoveryPacket.Response
        assertArrayEquals(byteArrayOf(0x0a, 0x0b, 0x0c), pk.applicationData)
    }

    @Test
    fun readsMessageDataPastDeclaredLength() {
        val declared = "CONNECTREQUEST 1 v=0\r\n"
        val rest = "a=candidate:1 1 udp 1 192.168.1.2 50000 typ host\r\n"
        val pk = raw(2) { it.u64le(2).u32le(declared.length.toLong()).bytes((declared + rest).toByteArray()) }
        assertEquals(declared + rest, (DiscoveryCodec.decode(pk).packet as DiscoveryPacket.Message).data)
    }

    @Test
    fun responseRoundTripsHexEncodedServerData() {
        val card = goServerData().encode()
        val sealed = DiscoveryCodec.encode(DiscoveryPacket.Response(card), 42)
        val decoded = DiscoveryCodec.decode(sealed)
        assertEquals(42L, decoded.senderId)
        assertArrayEquals(card, (decoded.packet as DiscoveryPacket.Response).applicationData)
        // On the wire the card is hex text.
        val payload = DiscoveryCrypto.decrypt(sealed.copyOfRange(32, sealed.size))
        assertEquals(Hex.encode(card), String(payload.copyOfRange(24, payload.size)))
    }

    @Test
    fun unsignedSenderIdsSurvive() {
        val id = -2L // 0xFFFFFFFFFFFFFFFE
        val decoded = DiscoveryCodec.decode(DiscoveryCodec.encode(DiscoveryPacket.Request, id))
        assertEquals(id, decoded.senderId)
        assertEquals("18446744073709551614", decoded.senderId.toUnsignedString())
    }

    @Test
    fun serverDataMatchesGoNethernetVector() {
        val want = byteArrayOf(0x07) + bytes(0x06) + "server".toByteArray() + bytes(0x8A, 0x22) +
            bytes(0x07) + "1.26.50".toByteArray() + bytes(0x05) + "world".toByteArray() +
            bytes(0x02, 0x10, 0x04, 0x00, 0x01, 0x01, 0x01, 0x05) + "nonce".toByteArray() + bytes(0x08)
        assertArrayEquals(want, goServerData().encode())
    }

    @Test
    fun serverDataDecodesGoNethernetVector() {
        val bytes = byteArrayOf(0x07) + bytes(0x06) + "server".toByteArray() + bytes(0x8A, 0x22) +
            bytes(0x07) + "1.26.50".toByteArray() + bytes(0x05) + "world".toByteArray() +
            bytes(0x02, 0x10, 0x04, 0x00, 0x01, 0x01, 0x00, 0x05) + "nonce".toByteArray() + bytes(0x08)
        val d = ServerData.decode(bytes)
        assertEquals("server", d.serverName)
        assertEquals("world", d.levelName)
        assertEquals(2181, d.protocol)
        assertEquals("1.26.50", d.version)
        assertEquals(1, d.playerCount)
        assertEquals(8, d.maxPlayerCount)
        assertEquals(ServerData.GAME_TYPE_ADVENTURE, d.gameType)
        assertFalse(d.editorWorld)
        assertTrue(d.hardcore)
        assertTrue(d.acceptsOnlineAuth)
        assertFalse(d.acceptsSelfSignedAuth)
        assertEquals("nonce", d.nonce)
        assertEquals(4, d.connectionType)
    }

    @Test
    fun serverDataRejectsWrongVersionAndTrailingBytes() {
        val good = goServerData().encode()
        assertThrows { ServerData.decode(byteArrayOf(6) + good.copyOfRange(1, good.size)) }
        assertThrows { ServerData.decode(good + byteArrayOf(0)) }
    }

    @Test
    fun serverDataAllowsLongNames() {
        val long = goServerData().copy(serverName = "s".repeat(300), levelName = "l".repeat(300))
        assertEquals(long, ServerData.decode(long.encode()))
    }

    // --- helpers ---------------------------------------------------------------------------

    private fun goServerData() = ServerData(
        serverName = "server", protocol = 2181, version = "1.26.50", levelName = "world",
        gameType = ServerData.GAME_TYPE_ADVENTURE, playerCount = 1, maxPlayerCount = 8,
        hardcore = true, acceptsOnlineAuth = true, acceptsSelfSignedAuth = true, nonce = "nonce", connectionType = 4,
    )

    @Test
    fun encodesCardLikeVanillaHost() {
        // Captured with scripts/lan-probe.ps1 from Minecraft for Windows 1.26.63 hosting a LAN
        // world (the host's name replaced with "Host"); a PS4 on 26.62 counted this card.
        val vanilla = "0704486f7374e22207312e32362e3633084d7920576f726c64021000000001011031656363613136383132333033653966" + "08"
        val card = ServerData("Host", 2225, "1.26.63", "My World", ServerData.GAME_TYPE_SURVIVAL, 1, 8, nonce = "1ecca16812303e9f")
        assertEquals(vanilla, Hex.encode(card.encode()))
        assertEquals(card, ServerData.decode(hex(vanilla)))
    }

    @Test
    fun versionIsWrittenTheVanillaWay() {
        assertEquals("1.26.63", ServerData.vanillaVersion("26.63"))
        assertEquals("1.26.63", ServerData.vanillaVersion(" 1.26.63 "))
        assertEquals("1.26.130", ServerData.vanillaVersion("26.130"))
        assertEquals("1.21.2", ServerData.vanillaVersion("1.21.2"))
        assertEquals("beta", ServerData.vanillaVersion("beta"))
        assertEquals("26", ServerData.vanillaVersion("26"))
    }

    @Test
    fun serverNameLosesQuotesAndFormatting() {
        assertEquals("A Minecraft Server", ServerData.cleanServerName("\"A Minecraft Server\""))
        assertEquals("Golden Server", ServerData.cleanServerName("§aGolden §lServer"))
        assertEquals("say \"hi\" there", ServerData.cleanServerName("say \"hi\" there"))
        assertEquals("\"", ServerData.cleanServerName("\""))
    }

    @Test
    fun nonceIsSixteenLowercaseHexDigits() {
        val n = ServerData.newNonce()
        assertTrue(n, Regex("[0-9a-f]{16}").matches(n))
    }

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    /** A 1.26.70 Reliable packet built by hand from go-nethernet's layout, then decoded and re-encoded. */
    @Test
    fun reliableAndAcknowledgementFollowGoNethernetLayout() {
        val data = "CONNECTREQUEST 9 " + "a=x\r\n".repeat(300) // longer than the 1140 declared cap
        val inner = ByteWriter().u16le(2).u64le(77).u64le(1).u64le(5).u32le(1140).bytes(data.toByteArray()).toByteArray()
        val innerPayload = ByteWriter().u16le(DiscoveryCodec.MESSAGE_HEADER_LENGTH + 1140).bytes(inner).toByteArray()
        val outer = ByteWriter().u16le(3).u64le(77).u64le(1).u64le(5).u64le(0x1122L).u64le(1).bytes(innerPayload).toByteArray()
        val payload = ByteWriter().u16le(outer.size + 2).bytes(outer).toByteArray()

        val decoded = DiscoveryCodec.decode(seal(payload))
        assertEquals(77L, decoded.senderId)
        assertEquals(1L, decoded.version)
        assertEquals(DiscoveryPacket.Reliable(5, 0x1122L, 1, 77, DiscoveryPacket.Message(5, data)), decoded.packet)
        assertArrayEquals(payload, DiscoveryCodec.payload(decoded.packet, 77, 1))

        val ack = DiscoveryCodec.payload(DiscoveryPacket.Acknowledgement(77, 0x1122L, 1), 5, 1)
        assertArrayEquals(ByteWriter().u16le(44).u16le(4).u64le(5).u64le(1).u64le(77).u64le(0x1122L).u64le(1).toByteArray(), ack)
        assertEquals(DiscoveryPacket.Acknowledgement(77, 0x1122L, 1), DiscoveryCodec.decode(seal(ack)).packet)

        // A Reliable packet may only wrap a Message.
        val wrapsRequest = ByteWriter().u16le(3).u64le(77).u64le(1).u64le(5).u64le(1).u64le(1)
            .bytes(requestPayload(77, 20)).toByteArray()
        assertThrows { DiscoveryCodec.decode(seal(ByteWriter().u16le(wrapsRequest.size + 2).bytes(wrapsRequest).toByteArray())) }
    }

    private fun seal(payload: ByteArray) = DiscoveryCrypto.checksum(payload) + DiscoveryCrypto.encrypt(payload)

    private fun requestPayload(sender: Long, length: Int) =
        ByteWriter().u16le(length).u16le(0).u64le(sender).zeros(8).toByteArray()

    private fun raw(id: Int, write: (ByteWriter) -> Unit): ByteArray {
        val body = ByteWriter().u16le(id).u64le(1).zeros(8).also(write).toByteArray()
        return seal(ByteWriter().u16le(body.size).bytes(body).toByteArray())
    }

    private fun assertThrows(block: () -> Unit) {
        try {
            block()
        } catch (e: ProtocolException) {
            return
        }
        fail("expected ProtocolException")
    }

    companion object {
        const val REQUEST_SEALED =
            "97d071a52b2d0f54bcff1803d9ab46407e1d29825955dafdbba1151fe6f2869c" +
                "a86c78374760bc7f49cfbae4f0108606ff0f8709e13bf6858e2051c321db615e"
        const val MESSAGE_SEALED =
            "f28394451cad185b64e375df5786a8689338003894e1738d3c4216dd5d7ba185" +
                "bd726527264f98761c76c47eaff33a57a60bbf7a408efc45e06647cd5dd4b300f6e54f3232ce647d5a67a5feb79dec84"
    }
}
