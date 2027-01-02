package za.co.dumbdumbdatacenter.blockbridge.bridge

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import za.co.dumbdumbdatacenter.blockbridge.data.Preset
import za.co.dumbdumbdatacenter.blockbridge.data.PresetStore
import za.co.dumbdumbdatacenter.blockbridge.protocol.HttpsProblem
import za.co.dumbdumbdatacenter.blockbridge.protocol.ProbeResult
import za.co.dumbdumbdatacenter.blockbridge.protocol.ServerData
import za.co.dumbdumbdatacenter.blockbridge.protocol.ServerStatus
import za.co.dumbdumbdatacenter.blockbridge.protocol.StatusClient
import za.co.dumbdumbdatacenter.blockbridge.protocol.Templates
import za.co.dumbdumbdatacenter.blockbridge.protocol.stripFormatting
import java.net.BindException
import java.net.Inet4Address
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap

data class ServerView(
    val checking: Boolean = true,
    val online: Boolean? = null,
    val status: ServerStatus? = null,
    val latencyMs: Long? = null,
    val error: String? = null,
    val checkedAt: Long = 0,
    /** Set while the server is online but consoles that only accept HTTPS can't join it. */
    val httpsProblem: HttpsProblem? = null,
)

data class ConsoleView(
    val id: String,
    val address: String?,
    val stage: ConsoleSession.Stage,
    val detail: String,
    val at: Long,
)

data class NetworkView(val onWifi: Boolean = true, val ipv4: String? = null)

data class BridgeState(
    val running: Boolean = false,
    val preset: Preset? = null,
    /** Problems that stop consoles from seeing or joining the phone, e.g. port 7551 in use. */
    val bridgeError: String? = null,
    val server: ServerView = ServerView(),
    /** Consoles being handed off right now. */
    val consoles: List<ConsoleView> = emptyList(),
    /** The last finished hand-offs, newest first. */
    val recent: List<ConsoleView> = emptyList(),
    val handedOff: Int = 0,
    /** Consoles that asked for LAN games in the last few seconds (by IP). */
    val consolesLooking: List<String> = emptyList(),
    val network: NetworkView = NetworkView(),
)

/** What the UI observes. Only one bridge runs at a time. */
object BridgeRuntime {
    val state = MutableStateFlow(BridgeState())
}

/**
 * Runs one bridge for one preset: advertises it on the LAN, hands joining consoles off to the
 * server, and keeps checking the server's status. Owned by [za.co.dumbdumbdatacenter.blockbridge.ui.MainViewModel],
 * which runs it only while the app is on screen. Use a new engine for every start.
 */
class BridgeEngine(private val context: Context, val preset: Preset) {
    private val tag = "Bridge"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = PresetStore.get(context)
    private val statusClient = StatusClient()
    private val nonce = ServerData.newNonce()
    private val seen = ConcurrentHashMap<String, Long>()
    private var multicastLock: WifiManager.MulticastLock? = null
    @Volatile private var stopped = false

    private val handoffs: HandoffManager = HandoffManager(
        factory = { WebRtc.factory(context) },
        target = { HandoffTarget(preset.host, preset.port) },
        options = { store.settings.value.let { SessionOptions(it.answerMode, it.resendAnswer) } },
        sendSignal = { peer, signal -> discovery.sendSignal(peer, signal) },
        listener = object : HandoffManager.Listener {
            override fun onSessionChanged(session: ConsoleSession) {
                if (!session.finished) liveSessions[session.id] = session
                publishSessions(null)
            }

            override fun onSessionFinished(session: ConsoleSession) {
                liveSessions.remove(session.id)
                publishSessions(session)
            }
        },
    )

    private val discovery = DiscoveryServer(
        onSignal = { peer, _, signal -> handoffs.onSignal(peer, signal) },
        onRequest = { from -> seen[from.address.hostAddress ?: from.toString()] = System.currentTimeMillis() },
    )

    private val liveSessions = ConcurrentHashMap<String, ConsoleSession>()

    fun start() {
        BridgeRuntime.state.value = BridgeState(running = true, preset = preset)
        acquireMulticastLock()
        BridgeLog.i(tag, "Starting for ${preset.name} (${preset.host}:${preset.port})")
        discovery.setServerData(card(null))
        scope.launch { bindLoop() }
        scope.launch { statusLoop() }
        scope.launch {
            // Apply a version override from the Debug tab straight away, not at the next status poll.
            store.settings.map { it.cardVersion.trim() }.distinctUntilChanged().drop(1).collect { v ->
                BridgeLog.i(tag, if (v.isEmpty()) "World card version: from the server again" else "World card version overridden: '$v'")
                discovery.setServerData(card(BridgeRuntime.state.value.server.status))
            }
        }
        scope.launch {
            var hadAccess: Boolean? = null
            while (isActive) {
                hadAccess = checkLocalNetwork(hadAccess)
                updateNetwork()
                pruneSeen()
                delay(2000)
            }
        }
        scope.launch {
            try {
                WebRtc.factory(context)
            } catch (t: Throwable) {
                BridgeLog.e(tag, "WebRTC failed to load", t)
                updateState { it.copy(bridgeError = "WebRTC failed to load on this phone: ${t.message}") }
            }
        }
    }

    fun stop() {
        BridgeLog.i(tag, "Stopping")
        synchronized(BridgeRuntime) {
            stopped = true
            BridgeRuntime.state.value = BridgeState()
        }
        scope.cancel()
        handoffs.closeAll()
        discovery.stop()
        multicastLock?.let { if (it.isHeld) it.release() }
        multicastLock = null
    }

    /**
     * Changes the shared state unless this engine has been stopped. A status check or hand-off that
     * is still finishing after [stop] must not write into the state of the engine that follows.
     */
    private fun updateState(change: (BridgeState) -> BridgeState) = synchronized(BridgeRuntime) {
        if (!stopped) BridgeRuntime.state.update(change)
    }

    /** Without it many phones drop Wi-Fi broadcasts, which is how consoles look for LAN games. */
    private fun acquireMulticastLock() {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java) ?: return
        multicastLock = wifi.createMulticastLock("BlockBridge:lan").apply { setReferenceCounted(false); acquire() }
    }

    /** Checks the server now instead of waiting for the next poll. */
    fun refresh() {
        scope.launch { probe() }
    }

    private suspend fun bindLoop() {
        var warned = false
        while (scope.isActive) {
            try {
                discovery.start()
                // Stopped while binding: let go of the port, or the next engine can't have it.
                if (stopped) {
                    discovery.stop()
                    return
                }
                // Clear only our own port error; a WebRTC load error must stay visible.
                updateState { s -> s.copy(bridgeError = s.bridgeError?.takeUnless { it.contains("7551") }) }
                return
            } catch (e: BindException) {
                setBridgeError("UDP port 7551 is in use by another app on this phone. Close Minecraft or Bedrock Together and it will retry.", warned)
            } catch (e: SocketException) {
                setBridgeError("Can't open UDP port 7551: ${e.message}", warned)
            }
            warned = true
            delay(5000)
        }
    }

    /** Shows or clears the missing-permission error when access changes. Returns the current access. */
    private fun checkLocalNetwork(previous: Boolean?): Boolean {
        val granted = LocalNetwork.granted(context)
        if (granted == previous) return granted
        if (granted) {
            if (previous == false) BridgeLog.i(tag, "Local network access granted")
            updateState { s -> s.copy(bridgeError = s.bridgeError?.takeUnless { it == LocalNetwork.MISSING_MESSAGE }) }
        } else {
            setBridgeError(LocalNetwork.MISSING_MESSAGE, quiet = false)
        }
        return granted
    }

    private fun setBridgeError(message: String, quiet: Boolean) {
        if (!quiet) BridgeLog.e(tag, message)
        updateState { it.copy(bridgeError = message) }
    }

    private suspend fun statusLoop() {
        while (scope.isActive) {
            val online = probe()
            delay(if (online) 15_000 else 5_000)
        }
    }

    private suspend fun probe(): Boolean {
        val result = statusClient.probe(preset.host, preset.port)
        val now = System.currentTimeMillis()
        val previous = BridgeRuntime.state.value.server
        when (result) {
            is ProbeResult.Online -> {
                discovery.setServerData(card(result.status))
                if (previous.online != true) BridgeLog.i(tag, "Server online: ${stripFormatting(result.status.name)} ${result.status.version}, ${result.status.players}/${result.status.maxPlayers} players, ${result.latencyMs} ms (${result.scheme})")
                BridgeLog.d(tag) { "Status ${result.status} in ${result.latencyMs} ms" }
                // Keep the last HTTPS answer on screen until the new one is in.
                val known = previous.httpsProblem.takeIf { result.scheme == "http" }
                updateState { it.copy(server = ServerView(false, true, result.status, result.latencyMs, null, now, known)) }
                if (result.scheme == "http") checkHttps(known)
            }
            is ProbeResult.Offline -> {
                if (previous.error != result.reason) BridgeLog.w(tag, "Server check failed: ${result.reason}")
                // Keep advertising with the last known card: the console can still be handed off
                // once the server is back, and the user sees the problem on screen.
                updateState { it.copy(server = ServerView(false, false, previous.status, null, result.reason, now)) }
            }
        }
        return result is ProbeResult.Online
    }

    /** The server answered on plain HTTP, which consoles on 1.26.70 or newer refuse. */
    private suspend fun checkHttps(known: HttpsProblem?) {
        val problem = statusClient.httpsProblem(preset.host, preset.port)
        if (problem != null && problem != known) BridgeLog.w(tag, problem.message(preset.host))
        updateState { s -> if (s.server.online == true) s.copy(server = s.server.copy(httpsProblem = problem)) else s }
    }

    /**
     * The world card consoles see, laid out like a vanilla host's. The title is the preset name; the
     * line below it the server's MOTD. The Debug tab can override the advertised version.
     */
    private fun card(s: ServerStatus?) = ServerData(
        serverName = s?.let { ServerData.cleanServerName(it.name) }?.takeIf { it.isNotEmpty() } ?: preset.address,
        protocol = s?.protocol?.takeIf { it > 0 } ?: Templates.RECORDED_PROTOCOL,
        version = store.settings.value.cardVersion.trim().takeIf { it.isNotEmpty() }
            ?: ServerData.vanillaVersion(s?.version?.takeIf { it.isNotBlank() } ?: Templates.RECORDED_VERSION),
        levelName = preset.name,
        gameType = s?.gameType ?: ServerData.GAME_TYPE_SURVIVAL,
        playerCount = s?.players ?: 0,
        maxPlayerCount = s?.maxPlayers?.takeIf { it > 0 } ?: 20,
        nonce = nonce,
    )

    private fun publishSessions(finished: ConsoleSession?) {
        val live = liveSessions.values.sortedBy { it.startedAt }.map { it.view() }
        updateState { s ->
            val recent = if (finished != null) (listOf(finished.view()) + s.recent).take(10) else s.recent
            val handed = s.handedOff + if (finished?.stage == ConsoleSession.Stage.TRANSFERRED) 1 else 0
            s.copy(consoles = live, recent = recent, handedOff = handed)
        }
    }

    private fun ConsoleSession.view() = ConsoleView(id, consoleAddress, stage, detail, startedAt)

    private fun pruneSeen() {
        val cutoff = System.currentTimeMillis() - 6000
        seen.entries.removeIf { it.value < cutoff }
        val looking = seen.keys.sorted()
        if (looking != BridgeRuntime.state.value.consolesLooking) {
            updateState { it.copy(consolesLooking = looking) }
        }
    }

    private fun updateNetwork() {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        val net = cm.activeNetwork
        val caps = net?.let { cm.getNetworkCapabilities(it) }
        val onWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
        val ip = net?.takeIf { onWifi }?.let { cm.getLinkProperties(it) }
            ?.linkAddresses
            ?.map { it.address }
            ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            ?.hostAddress
        val view = NetworkView(onWifi, ip)
        if (view != BridgeRuntime.state.value.network) updateState { it.copy(network = view) }
    }
}
