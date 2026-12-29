package za.co.dumbdumbdatacenter.blockbridge.bridge

import org.webrtc.PeerConnectionFactory
import za.co.dumbdumbdatacenter.blockbridge.protocol.Signal
import za.co.dumbdumbdatacenter.blockbridge.protocol.toUnsignedString
import java.util.concurrent.ConcurrentHashMap

/** Routes LAN signals to per-console sessions and keeps count of them. */
class HandoffManager(
    private val factory: () -> PeerConnectionFactory,
    private val target: () -> HandoffTarget,
    private val options: () -> SessionOptions,
    private val sendSignal: (peerId: Long, Signal) -> Unit,
    private val listener: Listener,
) {
    interface Listener {
        fun onSessionChanged(session: ConsoleSession)
        fun onSessionFinished(session: ConsoleSession)
    }

    private data class Key(val peer: Long, val connection: Long)

    private val sessions = ConcurrentHashMap<Key, ConsoleSession>()
    private val tag = "Handoff"

    val activeCount: Int get() = sessions.size

    fun onSignal(peerId: Long, signal: Signal) {
        val key = Key(peerId, signal.connectionId)
        when (signal.type) {
            Signal.OFFER -> {
                sessions[key]?.let {
                    it.onDuplicateOffer()
                    return
                }
                // A console retrying with a new connection replaces its stuck attempt.
                sessions.filterKeys { it.peer == peerId }.values.forEach { it.abort("replaced by a new join request") }
                if (sessions.size >= MAX_CONCURRENT) {
                    BridgeLog.w(tag, "Too many consoles joining at once, refusing ${peerId.toUnsignedString()}")
                    sendSignal(peerId, Signal(Signal.ERROR, signal.connectionId, Signal.ERR_FAILED_TO_CREATE_PEER_CONNECTION.toString()))
                    return
                }
                val t = target()
                val session = ConsoleSession(
                    peerId = peerId,
                    connectionId = signal.connectionId,
                    offerSdp = signal.data,
                    factory = factory(),
                    target = t,
                    options = options(),
                    sendSignal = { sendSignal(peerId, it) },
                    events = object : ConsoleSession.Events {
                        override fun onChanged(session: ConsoleSession) = listener.onSessionChanged(session)
                        override fun onFinished(session: ConsoleSession) {
                            sessions.remove(key, session)
                            listener.onSessionFinished(session)
                        }
                    },
                )
                sessions[key] = session
                BridgeLog.i(tag, "Console ${peerId.toUnsignedString()} is joining (connection ${signal.connectionId.toUnsignedString()}), target ${t.host}:${t.port}")
                listener.onSessionChanged(session)
                session.start()
            }
            Signal.CANDIDATE -> sessions[key]?.addRemoteCandidate(signal.data)
                ?: BridgeLog.d(tag) { "Candidate for unknown connection ${signal.connectionId.toUnsignedString()}" }
            Signal.ERROR -> {
                val code = Signal.errorCode(signal.data)
                BridgeLog.w(tag, "Console ${peerId.toUnsignedString()} reported error $code${errorName(code)}")
                sessions[key]?.abort("console reported error $code${errorName(code)}")
            }
            Signal.ANSWER -> BridgeLog.d(tag) { "Unexpected answer from ${peerId.toUnsignedString()} (we only host)" }
        }
    }

    /**
     * Ends every join in progress. Consoles that already got their Transfer are left to hang up by
     * themselves a few seconds later, so closing the app right then doesn't cut the hand-off short.
     */
    fun closeAll() {
        sessions.values.filter { it.stage != ConsoleSession.Stage.TRANSFERRED }.forEach { it.abort("bridge stopped") }
    }

    private fun errorName(code: Int?): String = when (code) {
        2 -> " (negotiation timeout)"
        5 -> " (ICE)"
        13 -> " (could not use our answer)"
        14 -> " (timed out waiting for our answer)"
        15 -> " (timed out waiting for accept)"
        37 -> " (identity not allowed)"
        else -> ""
    }

    companion object {
        const val MAX_CONCURRENT = 4
    }
}
