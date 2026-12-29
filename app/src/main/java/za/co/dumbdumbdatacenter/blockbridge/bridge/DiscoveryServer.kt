package za.co.dumbdumbdatacenter.blockbridge.bridge

import za.co.dumbdumbdatacenter.blockbridge.protocol.DiscoveryCodec
import za.co.dumbdumbdatacenter.blockbridge.protocol.DiscoveryPacket
import za.co.dumbdumbdatacenter.blockbridge.protocol.ProtocolException
import za.co.dumbdumbdatacenter.blockbridge.protocol.ServerData
import za.co.dumbdumbdatacenter.blockbridge.protocol.Signal
import za.co.dumbdumbdatacenter.blockbridge.protocol.toUnsignedString
import java.net.BindException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Answers LAN discovery on UDP 7551 with one world card and carries LAN signaling. Consoles
 * broadcast a Request every 2 seconds; the Response goes straight back to the sender.
 *
 * From 1.26.70 consoles send signals as Reliable packets, which must be acknowledged, and expect
 * ours the same way: repeated until they acknowledge. Older consoles get plain Messages.
 */
class DiscoveryServer(
    private val onSignal: (peerId: Long, from: InetSocketAddress, signal: Signal) -> Unit,
    private val onRequest: (from: InetSocketAddress) -> Unit = {},
) {
    private val tag = "Discovery"

    /** This phone's NetherNet network ID: random, non-zero, stable for one bridge run. */
    val networkId: Long = SecureRandom().nextLong().let { if (it == 0L) 1L else it } and Long.MAX_VALUE or (1L shl 62)

    private class Peer(val address: InetSocketAddress, val version: Long)
    private data class ReliableKey(val peerId: Long, val nonce: Long, val sequence: Long)

    @Volatile private var card: ByteArray? = null
    @Volatile private var cardSummary = ""
    private val peers = ConcurrentHashMap<Long, Peer>()
    @Volatile private var socket: DatagramSocket? = null
    private var thread: Thread? = null

    /** Our nonce for Reliable packets, and their sequence (the first is 1; consoles ignore 0). */
    private val nonce = SecureRandom().nextLong()
    private val sequence = AtomicLong()
    /** Our Reliable packets that are not acknowledged yet. */
    private val pending: MutableSet<ReliableKey> = ConcurrentHashMap.newKeySet()
    /** Reliable packets received recently, with when, so repeats are acknowledged but handled once. */
    private val received = LinkedHashMap<ReliableKey, Long>()
    @Volatile private var timer: ScheduledExecutorService? = null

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
        timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "discovery-resend").apply { isDaemon = true } }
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
        timer?.shutdownNow()
        timer = null
        peers.clear()
        pending.clear()
        synchronized(received) { received.clear() }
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
        // Like vanilla, everything but a Request from a non-zero sender locates a peer.
        if (decoded.packet !is DiscoveryPacket.Request && sender != 0L) peers[sender] = Peer(from, decoded.version)
        when (val pk = decoded.packet) {
            DiscoveryPacket.Request -> {
                val c = card
                BridgeLog.d(tag) { "Request from $from (network ${sender.toUnsignedString()})" + if (c == null) ", no card yet" else "" }
                onRequest(from)
                if (c != null) {
                    send(DiscoveryCodec.encode(DiscoveryPacket.Response(c), networkId, DiscoveryCodec.VERSION_RELIABLE), from)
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
            is DiscoveryPacket.Message -> handleMessage(sender, from, pk)
            is DiscoveryPacket.Reliable -> handleReliable(sender, decoded.version, from, pk)
            is DiscoveryPacket.Acknowledgement -> {
                if (pk.recipientId == networkId && pending.remove(ReliableKey(sender, pk.nonce, pk.sequence))) {
                    BridgeLog.d(tag) { "Ack #${pk.sequence} from $from" }
                }
            }
        }
    }

    /** Acknowledges every copy of a Reliable packet and handles its message the first time. */
    private fun handleReliable(sender: Long, version: Long, from: InetSocketAddress, pk: DiscoveryPacket.Reliable) {
        if (pk.recipientId != networkId) {
            BridgeLog.d(tag) { "Reliable packet for another host (${pk.recipientId.toUnsignedString()}) from $from" }
            return
        }
        if (version == 0L || pk.sequence == 0L) throw ProtocolException("invalid reliable packet: version $version, sequence ${pk.sequence}")
        if (pk.innerSenderId != sender) throw ProtocolException("wrapped sender ${pk.innerSenderId.toUnsignedString()} is not ${sender.toUnsignedString()}")
        val first = remember(ReliableKey(sender, pk.nonce, pk.sequence))
        send(
            DiscoveryCodec.encode(DiscoveryPacket.Acknowledgement(sender, pk.nonce, pk.sequence), networkId, DiscoveryCodec.VERSION_RELIABLE),
            from,
        )
        if (first) handleMessage(sender, from, pk.message) else BridgeLog.d(tag) { "Repeat of #${pk.sequence} from $from, acknowledged again" }
    }

    /** Records a received Reliable packet and reports whether it is new. */
    private fun remember(key: ReliableKey): Boolean = synchronized(received) {
        val now = System.currentTimeMillis()
        received.entries.removeAll { now - it.value > RECEIVED_LIFETIME_MS }
        if (key in received) return false
        if (received.size >= MAX_RECEIVED) received.remove(received.keys.first())
        received[key] = now
        true
    }

    private fun handleMessage(sender: Long, from: InetSocketAddress, pk: DiscoveryPacket.Message) {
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

    /** Sends a signal to a console that has messaged us before: reliably if it is 1.26.70 or newer. */
    fun sendSignal(peerId: Long, signal: Signal) {
        val peer = peers[peerId]
        if (peer == null) {
            BridgeLog.w(tag, "No address for console ${peerId.toUnsignedString()}, dropping ${signal.type}")
            return
        }
        val to = peer.address
        val text = signal.encode()
        val message = DiscoveryPacket.Message(peerId, text)
        if (peer.version == 0L) {
            BridgeLog.d(tag) { "-> ${peerId.toUnsignedString()} @ $to (${text.toByteArray().size} bytes): $text" }
            send(DiscoveryCodec.encode(message, networkId), to)
            return
        }
        val key = ReliableKey(peerId, nonce, sequence.incrementAndGet())
        val bytes = DiscoveryCodec.encode(
            DiscoveryPacket.Reliable(peerId, key.nonce, key.sequence, networkId, message),
            networkId,
            DiscoveryCodec.VERSION_RELIABLE,
        )
        BridgeLog.d(tag) { "-> ${peerId.toUnsignedString()} @ $to #${key.sequence} (${text.toByteArray().size} bytes): $text" }
        pending += key
        send(bytes, to)
        resend(key, bytes, to, 0)
    }

    /** Repeats a Reliable packet after each of [RESEND_DELAYS_MS] until it is acknowledged, as vanilla does. */
    private fun resend(key: ReliableKey, bytes: ByteArray, to: InetSocketAddress, attempt: Int) {
        val t = timer ?: return
        if (attempt >= RESEND_DELAYS_MS.size) {
            if (pending.remove(key)) BridgeLog.w(tag, "Console never acknowledged #${key.sequence}")
            return
        }
        try {
            t.schedule({
                if (key in pending) {
                    send(bytes, to)
                    resend(key, bytes, to, attempt + 1)
                }
            }, RESEND_DELAYS_MS[attempt], TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Stopped.
        }
    }

    private fun send(bytes: ByteArray, to: InetSocketAddress) {
        try {
            socket?.send(DatagramPacket(bytes, bytes.size, to))
        } catch (e: Exception) {
            BridgeLog.e(tag, "Send to $to failed", e)
        }
    }

    companion object {
        /** Vanilla's waits before each repeat of an unacknowledged Reliable packet. */
        private val RESEND_DELAYS_MS = longArrayOf(100, 200, 400, 500, 500, 500, 500)
        private const val RECEIVED_LIFETIME_MS = 15_000L
        private const val MAX_RECEIVED = 1024
    }
}
