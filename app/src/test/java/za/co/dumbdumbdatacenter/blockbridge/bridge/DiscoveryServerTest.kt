package za.co.dumbdumbdatacenter.blockbridge.bridge

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import za.co.dumbdumbdatacenter.blockbridge.protocol.DiscoveryCodec
import za.co.dumbdumbdatacenter.blockbridge.protocol.DiscoveryPacket
import za.co.dumbdumbdatacenter.blockbridge.protocol.ServerData
import za.co.dumbdumbdatacenter.blockbridge.protocol.Signal
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Drives the real UDP server over loopback, playing the console's side. */
class DiscoveryServerTest {
    private val signals = LinkedBlockingQueue<Pair<Long, Signal>>()
    private val server = DiscoveryServer(onSignal = { peer, _, s -> signals.add(peer to s) })
    private val console = DatagramSocket(0, InetAddress.getLoopbackAddress()).apply { soTimeout = 3000 }
    private val consoleId = 0x0123456789ABCDEFL
    private val port = freeUdpPort()

    private val card = ServerData(
        serverName = "Geyser", protocol = 2225, version = "1.26.60", levelName = "Jarod's Server",
        playerCount = 2, maxPlayerCount = 20, nonce = "abcd",
    )

    @After
    fun tearDown() {
        server.stop()
        console.close()
    }

    private fun send(packet: DiscoveryPacket) {
        val bytes = DiscoveryCodec.encode(packet, consoleId)
        console.send(DatagramPacket(bytes, bytes.size, InetSocketAddress(InetAddress.getLoopbackAddress(), port)))
    }

    private fun receive(): Pair<Long, DiscoveryPacket> {
        val buf = ByteArray(65535)
        val dp = DatagramPacket(buf, buf.size)
        console.receive(dp)
        val d = DiscoveryCodec.decode(dp.data, dp.length)
        return d.senderId to d.packet
    }

    @Test
    fun answersRequestsWithTheWorldCard() {
        server.setServerData(card)
        server.start(port)
        send(DiscoveryPacket.Request)
        val (sender, packet) = receive()
        assertEquals(server.networkId, sender)
        assertEquals(card, ServerData.decode((packet as DiscoveryPacket.Response).applicationData))
    }

    @Test
    fun deliversSignalsAndRepliesToTheConsole() {
        server.setServerData(card)
        server.start(port)
        // Keep-alives and messages for other hosts are ignored.
        send(DiscoveryPacket.Message(server.networkId, "Ping"))
        send(DiscoveryPacket.Message(42, "CONNECTREQUEST 7 v=0\r\n"))
        val offer = "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\ns=-\r\n" + "a=x\r\n".repeat(300) // longer than 1140 bytes
        send(DiscoveryPacket.Message(server.networkId, "CONNECTREQUEST 7 $offer"))

        val (peer, signal) = signals.poll(3, TimeUnit.SECONDS)!!
        assertEquals(consoleId, peer)
        assertEquals(Signal(Signal.OFFER, 7, offer), signal)
        assertTrue("no other signals", signals.isEmpty())

        server.sendSignal(consoleId, Signal(Signal.ANSWER, 7, "v=0\r\n"))
        val (sender, packet) = receive()
        assertEquals(server.networkId, sender)
        assertEquals(DiscoveryPacket.Message(consoleId, "CONNECTRESPONSE 7 v=0\r\n"), packet)
    }

    /** A 1.26.70 console: its offer arrives as a Reliable packet, and the answer must go back as one. */
    @Test
    fun speaksReliableToNewConsoles() {
        server.setServerData(card)
        server.start(port)
        fun sendV1(packet: DiscoveryPacket) {
            val bytes = DiscoveryCodec.encode(packet, consoleId, DiscoveryCodec.VERSION_RELIABLE)
            console.send(DatagramPacket(bytes, bytes.size, InetSocketAddress(InetAddress.getLoopbackAddress(), port)))
        }
        val offer = DiscoveryPacket.Message(server.networkId, "CONNECTREQUEST 7 v=0\r\n")
        sendV1(DiscoveryPacket.Reliable(server.networkId, 99, 1, consoleId, offer))
        assertEquals(DiscoveryPacket.Acknowledgement(consoleId, 99, 1), receive().second)
        assertEquals(Signal(Signal.OFFER, 7, "v=0\r\n"), signals.poll(3, TimeUnit.SECONDS)!!.second)

        // A repeat is acknowledged again but not handled twice.
        sendV1(DiscoveryPacket.Reliable(server.networkId, 99, 1, consoleId, offer))
        assertEquals(DiscoveryPacket.Acknowledgement(consoleId, 99, 1), receive().second)
        assertTrue(signals.poll(300, TimeUnit.MILLISECONDS) == null)

        // The answer is Reliable and repeats until acknowledged.
        server.sendSignal(consoleId, Signal(Signal.ANSWER, 7, "v=0\r\n"))
        val first = receive().second as DiscoveryPacket.Reliable
        assertEquals(DiscoveryPacket.Message(consoleId, "CONNECTRESPONSE 7 v=0\r\n"), first.message)
        assertEquals(consoleId, first.recipientId)
        assertEquals(server.networkId, first.innerSenderId)
        assertEquals(1L, first.sequence)
        assertEquals(first, receive().second) // the 100 ms repeat
        sendV1(DiscoveryPacket.Acknowledgement(server.networkId, first.nonce, first.sequence))
        Thread.sleep(150)
        console.soTimeout = 1500
        val more = generateSequence { runCatching { receive().second }.getOrNull() }.toList()
        assertTrue("repeats after the ack: ${more.size}", more.size <= 1) // one may already be in flight
    }

    @Test
    fun dropsGarbageWithoutDying() {
        server.setServerData(card)
        server.start(port)
        val junk = ByteArray(64) { it.toByte() }
        console.send(DatagramPacket(junk, junk.size, InetSocketAddress(InetAddress.getLoopbackAddress(), port)))
        send(DiscoveryPacket.Request)
        assertTrue(receive().second is DiscoveryPacket.Response)
    }

    @Test(expected = java.net.BindException::class)
    fun reportsPortInUse() {
        DatagramSocket(InetSocketAddress(port)).use {
            DiscoveryServer(onSignal = { _, _, _ -> }).start(port)
        }
    }

    private fun freeUdpPort(): Int = DatagramSocket(0).use { it.localPort }.also { ServerSocket(0).close() }
}
