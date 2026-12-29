package za.co.dumbdumbdatacenter.blockbridge.bridge

import android.content.Context
import org.webrtc.DataChannel
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription

/** One libwebrtc factory for the whole process; creating it loads the native library. */
object WebRtc {
    @Volatile private var factory: PeerConnectionFactory? = null

    fun factory(context: Context): PeerConnectionFactory = factory ?: synchronized(this) {
        factory ?: run {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions(),
            )
            val options = PeerConnectionFactory.Options().apply {
                // A console on the LAN can only reach the phone over Wi-Fi (or the phone's hotspot).
                networkIgnoreMask = PeerConnectionFactory.Options.ADAPTER_TYPE_CELLULAR or
                    PeerConnectionFactory.Options.ADAPTER_TYPE_VPN or
                    PeerConnectionFactory.Options.ADAPTER_TYPE_LOOPBACK
            }
            PeerConnectionFactory.builder().setOptions(options).createPeerConnectionFactory()
        }.also { factory = it }
    }

    /** No STUN or TURN: the console and the phone are on the same network. */
    fun rtcConfig(): PeerConnection.RTCConfiguration = PeerConnection.RTCConfiguration(emptyList()).apply {
        sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
        rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
        tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED
        continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        candidateNetworkPolicy = PeerConnection.CandidateNetworkPolicy.ALL
        keyType = PeerConnection.KeyType.ECDSA
    }
}

/** SdpObserver with lambdas; libwebrtc calls these on its signaling thread. */
class SdpCallbacks(
    private val onCreated: (SessionDescription) -> Unit = {},
    private val onSet: () -> Unit = {},
    private val onError: (String) -> Unit,
) : SdpObserver {
    override fun onCreateSuccess(sdp: SessionDescription) = onCreated(sdp)
    override fun onSetSuccess() = onSet()
    override fun onCreateFailure(error: String?) = onError(error ?: "unknown error")
    override fun onSetFailure(error: String?) = onError(error ?: "unknown error")
}

fun DataChannel.sendBinary(bytes: ByteArray): Boolean =
    send(DataChannel.Buffer(java.nio.ByteBuffer.wrap(bytes), true))
