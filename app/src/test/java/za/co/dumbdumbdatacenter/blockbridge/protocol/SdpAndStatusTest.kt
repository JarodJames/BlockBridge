package za.co.dumbdumbdatacenter.blockbridge.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SdpAndStatusTest {
    /** Shaped like the offer in df-mc/nethernet-spec (vanilla client), without a=identity. */
    private val offer = listOf(
        "v=0",
        "o=- 5409540788318613651 2 IN IP4 127.0.0.1",
        "s=-",
        "t=0 0",
        "a=group:BUNDLE 0",
        "a=extmap-allow-mixed",
        "a=msid-semantic: WMS",
        "m=application 9 UDP/DTLS/SCTP webrtc-datachannel",
        "c=IN IP4 0.0.0.0",
        "a=ice-ufrag:+2gl",
        "a=ice-pwd:OXZ0pVwJ7mWdD+Qr9VhoTSUO",
        "a=ice-options:trickle",
        "a=fingerprint:sha-256 6A:2C:0E:1E:5B:97:21:7C:26:94:80:01:3B:6F:2D:DA:9E:AF:3E:E2:6F:0B:67:40:8E:9F:4D:2A:B6:91:31:40",
        "a=setup:actpass",
        "a=mid:0",
        "a=sctp-port:5000",
        "a=max-message-size:262144",
    ).joinToString("\r\n", postfix = "\r\n")

    @Test
    fun parsesVanillaShapedOffer() {
        val info = Sdp.parseOffer(offer)
        assertEquals(emptyList<String>(), info.problems())
        assertEquals("+2gl", info.ufrag)
        assertEquals("actpass", info.setup)
        assertEquals(262144, info.maxMessageSize)
        assertFalse(info.hasIdentity)
        assertEquals(1, info.fingerprints.size)
    }

    @Test
    fun detectsIdentityAndBrokenOffers() {
        assertTrue(Sdp.parseOffer(offer + "a=identity:eyJ...\r\n").hasIdentity)
        assertTrue(Sdp.parseOffer("v=0\r\n").problems().isNotEmpty())
    }

    @Test
    fun parsesCandidatesInBothForms() {
        val c = Candidate.parse("candidate:1234 1 udp 2122260223 192.168.1.20 50000 typ host generation 0 ufrag +2gl network-id 1 network-cost 10")
        assertNotNull(c)
        assertEquals("192.168.1.20", c!!.address)
        assertEquals(50000, c.port)
        assertEquals("host", c.type)
        assertTrue(c.isPrivateIpv4)
        assertNotNull(Candidate.parse("a=candidate:1 1 UDP 1 10.0.0.2 1 typ srflx raddr 0.0.0.0 rport 0"))
        assertNull(Candidate.parse("a=ice-ufrag:abc"))
        assertNull(Candidate.parse("candidate:broken"))
    }

    @Test
    fun keepsOnlyUsableLanCandidatesPrivateFirst() {
        val all = listOf(
            "candidate:1 1 udp 2122260223 100.64.3.4 40000 typ host generation 0",
            "candidate:2 1 udp 2122194687 192.168.1.20 40001 typ host generation 0",
            "candidate:3 1 tcp 1518280447 192.168.1.20 9 typ host tcptype active",
            "candidate:4 1 udp 2122129151 fe80::1 40002 typ host",
            "candidate:5 1 udp 2122129151 127.0.0.1 40003 typ host",
            "candidate:6 1 udp 1686052607 41.13.2.9 50000 typ srflx raddr 192.168.1.20 rport 40001",
            "candidate:7 1 udp 41885439 1.2.3.4 3478 typ relay raddr 41.13.2.9 rport 50000",
            "candidate:2 1 udp 2122194687 192.168.1.20 40001 typ host generation 0",
        )
        val kept = Sdp.lanCandidates(all, max = 3)
        assertEquals(3, kept.size)
        assertTrue(kept[0].contains("192.168.1.20 40001"))
        assertTrue(kept.none { it.contains("tcp") || it.contains("fe80") || it.contains("127.0.0.1") || it.contains("relay") })
    }

    @Test
    fun compactAnswerInlinesCandidatesAndFitsLanLimit() {
        val answer = offer.replace("a=setup:actpass", "a=setup:active") +
            "a=candidate:9 1 udp 1 172.17.0.1 9 typ host\r\n" // whatever libwebrtc put there is replaced
        val cands = listOf("candidate:2 1 udp 2122194687 192.168.1.20 40001 typ host generation 0")
        val out = Sdp.compactAnswer(answer, cands)
        val lines = Sdp.lines(out)
        assertTrue(lines.contains("a=candidate:2 1 udp 2122194687 192.168.1.20 40001 typ host generation 0"))
        assertTrue(lines.contains("a=end-of-candidates"))
        assertFalse(out.contains("172.17.0.1"))
        // Candidates come straight after the media connection line.
        assertEquals("c=IN IP4 0.0.0.0", lines[lines.indexOfFirst { it.startsWith("a=candidate") } - 1])
        assertTrue(out.toByteArray().size <= Sdp.MAX_LAN_ANSWER_BYTES)
        assertTrue(out.endsWith("\r\n"))
    }

    @Test
    fun compactAnswerDropsCandidatesUntilItFits() {
        val many = (1..20).map { "candidate:$it 1 udp 2122194687 192.168.1.$it 4000$it typ host generation 0 ufrag abcd network-id 1 network-cost 10" }
        val out = Sdp.compactAnswer(offer, many)
        assertTrue(out.toByteArray().size <= Sdp.MAX_LAN_ANSWER_BYTES)
        assertTrue(out.contains("192.168.1.1 "))
    }

    @Test
    fun trickleModeLeavesCandidatesOut() {
        val out = Sdp.compactAnswer(offer, listOf("candidate:2 1 udp 1 192.168.1.20 40001 typ host"), inline = false)
        assertFalse(out.contains("a=candidate"))
        assertFalse(out.contains("end-of-candidates"))
    }

    @Test
    fun parsesGeyserStatusJson() {
        val s = ServerStatus.parse("""{"name":"§aJarod's §lServer","protocol":2225,"version":"1.26.60","level":"Geyser","players":3,"maxPlayers":20,"gameType":0}""")
        assertEquals(2225, s.protocol)
        assertEquals(3, s.players)
        assertEquals(20, s.maxPlayers)
        assertEquals("Jarod's Server", stripFormatting(s.name))
    }

    @Test(expected = ProtocolException::class)
    fun rejectsNonJsonStatus() {
        ServerStatus.parse("<html>")
    }
}
