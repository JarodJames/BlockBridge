package za.co.fafo.blockbridge.bridge

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import za.co.fafo.blockbridge.protocol.DiscoveryCodec
import za.co.fafo.blockbridge.protocol.DiscoveryPacket
import za.co.fafo.blockbridge.protocol.ServerData
import za.co.fafo.blockbridge.protocol.Signal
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
