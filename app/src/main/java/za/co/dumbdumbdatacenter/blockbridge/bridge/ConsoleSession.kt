package za.co.dumbdumbdatacenter.blockbridge.bridge

import org.webrtc.CandidatePairChangeEvent
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SessionDescription
import za.co.dumbdumbdatacenter.blockbridge.protocol.Candidate
import za.co.dumbdumbdatacenter.blockbridge.protocol.Frame
import za.co.dumbdumbdatacenter.blockbridge.protocol.HandoffHandshake
import za.co.dumbdumbdatacenter.blockbridge.protocol.ProtocolException
import za.co.dumbdumbdatacenter.blockbridge.protocol.Sdp
import za.co.dumbdumbdatacenter.blockbridge.protocol.SegmentAssembler
import za.co.dumbdumbdatacenter.blockbridge.protocol.Segments
import za.co.dumbdumbdatacenter.blockbridge.protocol.Signal
import za.co.dumbdumbdatacenter.blockbridge.protocol.toUnsignedString
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** How the answer's ICE candidates reach the console. */
enum class AnswerMode {
    /** Candidates inside the answer SDP, as NetherNetProxy does (proven on Xbox 26.60). */
    INLINE,
    /** Answer without candidates, then one CANDIDATEADD each, as vanilla hosts do. */
    TRICKLE,
    /** Both: inline candidates and CANDIDATEADD messages. */
    BOTH,
}

data class SessionOptions(val answerMode: AnswerMode = AnswerMode.INLINE, val resendAnswer: Boolean = false)

data class HandoffTarget(val host: String, val port: Int)

/**
 * One console joining the phone's LAN world:
 *
 *  CONNECTREQUEST → libwebrtc answer (trimmed to fit a LAN message) → ICE/DTLS/SCTP →
 *  ReliableDataChannel → minimal Bedrock login ([HandoffHandshake]) → Transfer → hang up.
 *
 * Everything runs on the session's own thread; libwebrtc callbacks are posted onto it.
 */
class ConsoleSession(
    val peerId: Long,
    val connectionId: Long,
    private val offerSdp: String,
    private val factory: PeerConnectionFactory,
    private val target: HandoffTarget,
    private val options: SessionOptions,
    private val sendSignal: (Signal) -> Unit,
    private val events: Events,
) {
    interface Events {
        fun onChanged(session: ConsoleSession)
        fun onFinished(session: ConsoleSession)
    }

    enum class Stage(val label: String) {
        NEGOTIATING("answering"),
        CONNECTING("connecting"),
        HANDSHAKE("joining"),
        TRANSFERRED("sent to server"),
        FAILED("failed"),
    }

    val id = "${peerId.toUnsignedString().takeLast(6)}/${connectionId.toUnsignedString().takeLast(6)}"
    private val tag = "Console $id"
    val startedAt = System.currentTimeMillis()

    @Volatile var stage = Stage.NEGOTIATING
        private set
    @Volatile var detail: String = "received join request"
        private set
    @Volatile var consoleAddress: String? = null
        private set
    @Volatile var clientProtocol: Int? = null
        private set
    @Volatile var failure: String? = null
        private set
    @Volatile var finished = false
        private set

    private val exec = ScheduledThreadPoolExecutor(1) { Thread(it, "console-$id").apply { isDaemon = true } }.apply {
        executeExistingDelayedTasksAfterShutdownPolicy = false
        continueExistingPeriodicTasksAfterShutdownPolicy = false
    }

    private var pc: PeerConnection? = null
    private val channels = ArrayList<DataChannel>()
    private var reliable: DataChannel? = null
    private var handshake: HandoffHandshake? = null
    private val assembler = SegmentAssembler()
    private var maxSegment = Segments.DEFAULT_MAX_SEGMENT

    private var remoteSet = false
    private val pendingRemote = ArrayList<String>()
    private val localCandidates = ArrayList<String>()
    private var gatheringDone = false
    private var answerSdp: String? = null
    private var answerSentText: String? = null
    private var answerReadyAt = 0L
    private var answerResends = 0
    private var iceConnected = false
    private var timeout: ScheduledFuture<*>? = null

    // -- public API (any thread) --------------------------------------------------------------

    fun start() = post {
        timeout = exec.schedule({ fail("timed out while ${stage.label} ($detail)", Signal.ERR_NEGOTIATION_TIMEOUT) }, SESSION_TIMEOUT_S, TimeUnit.SECONDS)
        val info = Sdp.parseOffer(offerSdp)
        BridgeLog.i(tag, "Join request: setup=${info.setup}, identity=${if (info.hasIdentity) "yes" else "none (expected on LAN)"}, inline candidates=${info.inlineCandidates.size}")
        BridgeLog.d(tag) { "Offer SDP:\n$offerSdp" }
        info.problems().takeIf { it.isNotEmpty() }?.let {
            fail("unusable offer: ${it.joinToString()}", Signal.ERR_FAILED_TO_SET_REMOTE_DESCRIPTION)
            return@post
        }
        info.maxMessageSize?.let { maxSegment = (minOf(it, Segments.DEFAULT_MAX_SEGMENT + 1) - 1).coerceAtLeast(1024) }

        val peer = factory.createPeerConnection(WebRtc.rtcConfig(), observer)
        if (peer == null) {
            fail("could not create a WebRTC connection", Signal.ERR_FAILED_TO_CREATE_PEER_CONNECTION)
            return@post
        }
        pc = peer
        peer.setRemoteDescription(
            SdpCallbacks(onSet = { post(::onRemoteSet) }, onError = { e -> post { fail("offer rejected by WebRTC: $e", Signal.ERR_FAILED_TO_SET_REMOTE_DESCRIPTION) } }),
            SessionDescription(SessionDescription.Type.OFFER, offerSdp),
        )
    }

    fun addRemoteCandidate(candidate: String) = post {
        BridgeLog.d(tag) { "Remote candidate: $candidate" }
        if (remoteSet) addCandidate(candidate) else pendingRemote += candidate
    }

    /** The console reported an error or the bridge is stopping. */
    fun abort(reason: String) = post { fail(reason, null) }

    /** A repeated CONNECTREQUEST for the same connection: answer again if we already have one. */
    fun onDuplicateOffer() = post {
        val text = answerSentText ?: return@post
        BridgeLog.d(tag) { "Repeated join request, sending the answer again" }
        sendSignal(Signal(Signal.ANSWER, connectionId, text))
    }

    // -- negotiation ---------------------------------------------------------------------------

    private fun onRemoteSet() {
        val peer = pc ?: return
        remoteSet = true
        pendingRemote.forEach(::addCandidate)
        pendingRemote.clear()
        peer.createAnswer(
            SdpCallbacks(
                onCreated = { sdp -> post { setLocal(sdp) } },
                onError = { e -> post { fail("could not create an answer: $e", Signal.ERR_FAILED_TO_CREATE_ANSWER) } },
            ),
            MediaConstraints(),
        )
    }

    private fun setLocal(sdp: SessionDescription) {
        val peer = pc ?: return
        peer.setLocalDescription(
            SdpCallbacks(
                onSet = {
                    post {
                        answerSdp = sdp.description
                        answerReadyAt = System.currentTimeMillis()
                        detail = "gathering candidates"
                        exec.schedule({ post(::sendAnswerIfReady) }, GATHER_WAIT_MS, TimeUnit.MILLISECONDS)
                    }
                },
                onError = { e -> post { fail("could not apply the answer: $e", Signal.ERR_FAILED_TO_CREATE_ANSWER) } },
            ),
            sdp,
        )
    }

    private fun addCandidate(candidate: String) {
        val ok = pc?.addIceCandidate(IceCandidate("0", 0, candidate)) ?: false
        if (!ok) BridgeLog.d(tag) { "libwebrtc did not take remote candidate: $candidate" }
    }

    private fun sendAnswerIfReady() {
        if (answerSentText != null || stage == Stage.FAILED) return
        val sdp = answerSdp ?: return
        val usable = Sdp.lanCandidates(localCandidates)
        val waited = System.currentTimeMillis() - answerReadyAt
        if (usable.isEmpty()) {
            if (waited < MAX_GATHER_WAIT_MS) {
                exec.schedule({ post(::sendAnswerIfReady) }, 250, TimeUnit.MILLISECONDS)
                return
            }
            fail("no usable Wi-Fi address on this phone (is it connected to the console's network?)", Signal.ERR_ICE)
            return
        }
        if (!gatheringDone && waited < GATHER_WAIT_MS) {
            exec.schedule({ post(::sendAnswerIfReady) }, GATHER_WAIT_MS - waited + 10, TimeUnit.MILLISECONDS)
            return
        }
        val text = Sdp.compactAnswer(sdp, usable, inline = options.answerMode != AnswerMode.TRICKLE)
        val size = text.toByteArray().size
        if (size > Sdp.MAX_LAN_ANSWER_BYTES) BridgeLog.w(tag, "Answer is $size bytes; consoles may drop LAN messages over 1140")
        BridgeLog.i(tag, "Answering with ${usable.size} candidate(s) [${usable.mapNotNull { Candidate.parse(it)?.let { c -> "${c.address}:${c.port}" } }.joinToString()}], $size bytes, mode ${options.answerMode}")
        BridgeLog.d(tag) { "Answer SDP:\n$text" }
        answerSentText = text
        sendSignal(Signal(Signal.ANSWER, connectionId, text))
        if (options.answerMode != AnswerMode.INLINE) {
            usable.forEach { sendSignal(Signal(Signal.CANDIDATE, connectionId, it)) }
        }
        setStage(Stage.CONNECTING, "waiting for the console to connect")
        if (options.resendAnswer) exec.schedule({ post(::maybeResendAnswer) }, RESEND_AFTER_MS, TimeUnit.MILLISECONDS)
    }

    private fun maybeResendAnswer() {
        val text = answerSentText ?: return
        if (iceConnected || stage != Stage.CONNECTING || answerResends >= 2) return
        answerResends++
        BridgeLog.i(tag, "No connection yet, resending answer (${answerResends}/2)")
        sendSignal(Signal(Signal.ANSWER, connectionId, text))
        exec.schedule({ post(::maybeResendAnswer) }, RESEND_AFTER_MS, TimeUnit.MILLISECONDS)
    }

    // -- data channels ------------------------------------------------------------------------

    private fun onChannel(dc: DataChannel) {
        channels += dc
        val label = dc.label()
        BridgeLog.d(tag) { "Data channel '$label' (${dc.state()})" }
        dc.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                val state = dc.state()
                post {
                    BridgeLog.d(tag) { "Data channel '$label' is $state" }
                    if (label == RELIABLE && state == DataChannel.State.OPEN) onReliableOpen(dc)
                }
            }

            override fun onMessage(buffer: DataChannel.Buffer) {
                val bytes = ByteArray(buffer.data.remaining()).also { buffer.data.get(it) }
                post { onData(label, bytes) }
            }
        })
        if (label == RELIABLE && dc.state() == DataChannel.State.OPEN) onReliableOpen(dc)
    }

    private fun onReliableOpen(dc: DataChannel) {
        if (reliable != null) return
        reliable = dc
        setStage(Stage.HANDSHAKE, "console opened the game channel")
        handshake = HandoffHandshake(target.host, target.port, object : HandoffHandshake.Listener {
            override fun onPacketIn(frame: Frame) = BridgeLog.d(tag) { "pkt in  id=${frame.id} ${frame.payload.size} bytes" }
            override fun onPacketOut(frame: Frame) = BridgeLog.d(tag) { "pkt out id=${frame.id} ${frame.payload.size} bytes" }
            override fun onClientProtocol(protocol: Int) {
                clientProtocol = protocol
                BridgeLog.i(tag, "Console speaks protocol $protocol")
            }
            override fun onStage(stage: String) {
                detail = stage
                events.onChanged(this@ConsoleSession)
            }
        })
    }

    private fun onData(label: String, bytes: ByteArray) {
        if (stage == Stage.FAILED || finished) return
        if (label != RELIABLE) {
            BridgeLog.d(tag) { "Ignored ${bytes.size} bytes on '$label'" }
            return
        }
        val hs = handshake ?: return
        val channel = reliable ?: return
        try {
            val message = assembler.accept(bytes) ?: return
            for (out in hs.onMessage(message)) {
                for (segment in Segments.split(out, maxSegment)) {
                    if (!channel.sendBinary(segment)) BridgeLog.w(tag, "Data channel refused a ${segment.size}-byte message")
                }
            }
        } catch (e: ProtocolException) {
            fail("game handshake failed: ${e.message}", null)
            return
        }
        if (hs.transferred && stage != Stage.TRANSFERRED) {
            setStage(Stage.TRANSFERRED, "sent to ${target.host}:${target.port}")
            BridgeLog.i(tag, "Console${consoleAddress?.let { " at $it" } ?: ""} sent to ${target.host}:${target.port}")
            timeout?.cancel(false)
            // Give the console time to act on the Transfer before hanging up.
            exec.schedule({ post { finish() } }, LINGER_AFTER_TRANSFER_MS, TimeUnit.MILLISECONDS)
        }
    }

    // -- lifecycle ----------------------------------------------------------------------------

    private fun setStage(s: Stage, d: String) {
        stage = s
        detail = d
        events.onChanged(this)
    }

    private fun fail(reason: String, errorCode: Int?) {
        if (finished || stage == Stage.FAILED || stage == Stage.TRANSFERRED) {
            if (!finished && stage == Stage.TRANSFERRED) finish()
            return
        }
        failure = reason
        BridgeLog.w(tag, "Join failed: $reason")
        if (errorCode != null && stage.ordinal < Stage.HANDSHAKE.ordinal) {
            sendSignal(Signal(Signal.ERROR, connectionId, errorCode.toString()))
        }
        stage = Stage.FAILED
        detail = reason
        finish()
    }

    private fun finish() {
        if (finished) return
        finished = true
        timeout?.cancel(false)
        val peer = pc
        pc = null
        try {
            peer?.close()
            channels.forEach {
                it.unregisterObserver()
                it.dispose()
            }
            channels.clear()
            peer?.dispose()
        } catch (e: Exception) {
            BridgeLog.e(tag, "Error while closing", e)
        }
        events.onFinished(this)
        exec.shutdown()
    }

    private fun post(block: () -> Unit) {
        try {
            exec.execute {
                try {
                    block()
                } catch (e: Exception) {
                    BridgeLog.e(tag, "Unexpected error", e)
                    fail("internal error: ${e.message}", Signal.ERR_FAILED_TO_CREATE_PEER_CONNECTION)
                }
            }
        } catch (_: RejectedExecutionException) {
            // Session already finished.
        }
    }

    private val observer = object : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState) =
            BridgeLog.d(tag) { "Signaling state $state" }

        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
            BridgeLog.d(tag) { "ICE $state" }
            post {
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED -> {
                        if (!iceConnected) BridgeLog.i(tag, "Console reached the phone (ICE connected)")
                        iceConnected = true
                        if (stage == Stage.CONNECTING) setStage(Stage.CONNECTING, "setting up encryption")
                    }
                    PeerConnection.IceConnectionState.FAILED ->
                        fail("the console could not reach this phone (ICE failed): check that both are on the same Wi-Fi without client isolation", Signal.ERR_ICE)
                    else -> Unit
                }
            }
        }

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
            BridgeLog.d(tag) { "Connection $newState" }
            if (newState == PeerConnection.PeerConnectionState.FAILED) post { fail("secure connection failed (DTLS)", Signal.ERR_ICE) }
        }

        override fun onIceConnectionReceivingChange(receiving: Boolean) =
            BridgeLog.d(tag) { "ICE receiving=$receiving" }

        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
            BridgeLog.d(tag) { "Gathering $state" }
            if (state == PeerConnection.IceGatheringState.COMPLETE) post {
                gatheringDone = true
                sendAnswerIfReady()
            }
        }

        override fun onIceCandidate(candidate: IceCandidate) {
            post {
                BridgeLog.d(tag) { "Local candidate: ${candidate.sdp}" }
                localCandidates += candidate.sdp
                // Trickle late candidates if the answer is already out.
                if (answerSentText != null && options.answerMode != AnswerMode.INLINE && Sdp.lanCandidates(listOf(candidate.sdp)).isNotEmpty()) {
                    sendSignal(Signal(Signal.CANDIDATE, connectionId, candidate.sdp))
                }
            }
        }

        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}

        override fun onSelectedCandidatePairChanged(event: CandidatePairChangeEvent) {
            val address = Candidate.parse(event.remote.sdp)?.address
            BridgeLog.d(tag) { "Selected pair: local ${event.local.sdp} / remote ${event.remote.sdp}" }
            if (address != null) post {
                consoleAddress = address
                events.onChanged(this@ConsoleSession)
            }
        }

        override fun onAddStream(stream: MediaStream) {}
        override fun onRemoveStream(stream: MediaStream) {}
        override fun onDataChannel(dc: DataChannel) = post { onChannel(dc) }
        override fun onRenegotiationNeeded() {}
    }

    companion object {
        const val RELIABLE = "ReliableDataChannel"
        private const val SESSION_TIMEOUT_S = 45L
        /** How long to let libwebrtc gather before answering, unless it finishes sooner. */
        private const val GATHER_WAIT_MS = 1500L
        private const val MAX_GATHER_WAIT_MS = 5000L
        private const val RESEND_AFTER_MS = 2000L
        private const val LINGER_AFTER_TRANSFER_MS = 3000L
    }
}
