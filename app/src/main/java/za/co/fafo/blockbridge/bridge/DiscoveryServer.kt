package za.co.fafo.blockbridge.bridge

import za.co.fafo.blockbridge.protocol.DiscoveryCodec
import za.co.fafo.blockbridge.protocol.DiscoveryPacket
import za.co.fafo.blockbridge.protocol.ProtocolException
import za.co.fafo.blockbridge.protocol.ServerData
import za.co.fafo.blockbridge.protocol.Signal
import za.co.fafo.blockbridge.protocol.toUnsignedString
import java.net.BindException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Answers LAN discovery on UDP 7551 with one world card and carries LAN signaling. Consoles
 * broadcast a Request every 2 seconds; the Response goes straight back to the sender.
 */
class DiscoveryServer(
    private val onSignal: (peerId: Long, from: InetSocketAddress, signal: Signal) -> Unit,
    private val onRequest: (from: InetSocketAddress) -> Unit = {},
) {
    private val tag = "Discovery"

    /** This phone's NetherNet network ID: random, non-zero, stable for one bridge run. */
    val networkId: Long = SecureRandom().nextLong().let { if (it == 0L) 1L else it } and Long.MAX_VALUE or (1L shl 62)

    @Volatile private var card: ByteArray? = null
    @Volatile private var cardSummary = ""
    private val peers = ConcurrentHashMap<Long, InetSocketAddress>()
    @Volatile private var socket: DatagramSocket? = null
    private var thread: Thread? = null

    fun setServerData(data: ServerData) {
        card = data.encode()
        cardSummary = "'${data.levelName}' / '${data.serverName}' ${data.version} (${data.protocol}) ${data.playerCount}/${data.maxPlayerCount}"
    }

    /** @throws BindException when another app (Minecraft, Bedrock Together...) already holds the port. */
    fun start(port: Int = DiscoveryCodec.PORT) {
        val s = DatagramSocket(null).apply {
            reuseAddress = true
            broadcast = true
            bind(InetSocketAddress(port))
        }
        socket = s
        BridgeLog.i(tag, "Listening on UDP $port as network ${networkId.toUnsignedString()}")
        thread = Thread({ loop(s) }, "discovery").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        socket?.close()
        socket = null
        thread = null
        peers.clear()
    }

    private fun loop(s: DatagramSocket) {
        val buf = ByteArray(65535)
        while (!s.isClosed) {
            val dp = DatagramPacket(buf, buf.size)
            try {
                s.receive(dp)
            } catch (e: SocketException) {
                if (!s.isClosed) BridgeLog.e(tag, "Socket error", e)
                return
            } catch (e: Exception) {
                BridgeLog.e(tag, "Receive failed", e)
                continue
            }
            val from = InetSocketAddress(dp.address, dp.port)
            try {
                handle(dp.data.copyOf(dp.length), from)
            } catch (e: ProtocolException) {
                BridgeLog.d(tag) { "Dropped ${dp.length}-byte packet from $from: ${e.message}" }
            } catch (e: Exception) {
                BridgeLog.e(tag, "Error handling packet from $from", e)
            }
        }
    }

    private fun handle(data: ByteArray, from: InetSocketAddress) {
        val decoded = DiscoveryCodec.decode(data)
        val sender = decoded.senderId
        if (sender == networkId) return
        when (val pk = decoded.packet) {
            DiscoveryPacket.Request -> {
                val c = card
                BridgeLog.d(tag) { "Request from $from (network ${sender.toUnsignedString()})" + if (c == null) ", no card yet" else "" }
                onRequest(from)
                if (c != null) {
                    send(DiscoveryCodec.encode(DiscoveryPacket.Response(c), networkId), from)
                    BridgeLog.d(tag) { "Response to $from: $cardSummary" }
                }
            }
            is DiscoveryPacket.Response -> BridgeLog.d(tag) {
                val name = try {
                    ServerData.decode(pk.applicationData).let { "'${it.levelName}' by '${it.serverName}'" }
                } catch (e: ProtocolException) {
                    "(${pk.applicationData.size} bytes, ${e.message})"
                }
                "Another host on the LAN answered: $name from $from"
            }
            is DiscoveryPacket.Message -> {
                if (sender != 0L) peers[sender] = from
                if (pk.recipientId != networkId) {
                    BridgeLog.d(tag) { "Message for another host (${pk.recipientId.toUnsignedString()}) from $from" }
                    return
                }
                if (pk.data.isEmpty() || pk.data == "Ping") {
                    BridgeLog.d(tag) { "Keep-alive '${pk.data}' from $from" }
                    return
                }
                val signal = Signal.parse(pk.data)
                BridgeLog.d(tag) { "<- ${sender.toUnsignedString()} @ $from: ${pk.data}" }
                onSignal(sender, from, signal)
            }
        }
    }

    /** Sends a signal to a console that has messaged us before. */
    fun sendSignal(peerId: Long, signal: Signal) {
        val to = peers[peerId]
        if (to == null) {
            BridgeLog.w(tag, "No address for console ${peerId.toUnsignedString()}, dropping ${signal.type}")
            return
        }
        val text = signal.encode()
        BridgeLog.d(tag) { "-> ${peerId.toUnsignedString()} @ $to (${text.toByteArray().size} bytes): $text" }
        send(DiscoveryCodec.encode(DiscoveryPacket.Message(peerId, text), networkId), to)
    }

    private fun send(bytes: ByteArray, to: InetSocketAddress) {
        try {
            socket?.send(DatagramPacket(bytes, bytes.size, to))
        } catch (e: Exception) {
            BridgeLog.e(tag, "Send to $to failed", e)
        }
    }
}
