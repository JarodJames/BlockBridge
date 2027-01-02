package za.co.dumbdumbdatacenter.blockbridge.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import za.co.dumbdumbdatacenter.blockbridge.bridge.BridgeEngine
import za.co.dumbdumbdatacenter.blockbridge.bridge.BridgeRuntime
import za.co.dumbdumbdatacenter.blockbridge.bridge.BridgeState
import za.co.dumbdumbdatacenter.blockbridge.bridge.LocalNetwork
import za.co.dumbdumbdatacenter.blockbridge.bridge.ServerView
import za.co.dumbdumbdatacenter.blockbridge.data.Preset
import za.co.dumbdumbdatacenter.blockbridge.data.PresetStore
import za.co.dumbdumbdatacenter.blockbridge.data.Settings
import za.co.dumbdumbdatacenter.blockbridge.protocol.ProbeResult
import za.co.dumbdumbdatacenter.blockbridge.protocol.StatusClient

/**
 * Owns the bridge, which runs only while the app is on screen: [onAppShown] starts it and
 * [onAppHidden] stops it. Living here rather than in the activity, it survives screen rotation.
 */
class MainViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val store = PresetStore.get(app)
    private val statusClient = StatusClient()

    val presets: StateFlow<List<Preset>> = store.presets
    val settings: StateFlow<Settings> = store.settings
    val bridge: StateFlow<BridgeState> = BridgeRuntime.state

    /** Status of the home preset while the bridge is off, so the user sees it before connecting. */
    private val _homeStatus = MutableStateFlow(ServerView())
    val homeStatus: StateFlow<ServerView> = _homeStatus

    private var probeJob: Job? = null
    private var engine: BridgeEngine? = null

    /** The server to go back to when the app is shown again. Null means the home server. */
    private var lastConnected: String?
        get() = saved["last_connected"]
        set(value) { saved["last_connected"] = value }

    val home: Preset? get() = store.home

    fun startHomeProbe() {
        if (probeJob?.isActive == true) return
        probeJob = viewModelScope.launch {
            var lastHome: String? = null
            while (isActive) {
                val p = store.home
                if (!bridge.value.running && p != null) {
                    if (p.id != lastHome) _homeStatus.value = ServerView()
                    lastHome = p.id
                    _homeStatus.value = _homeStatus.value.copy(checking = true)
                    val result = withContext(Dispatchers.IO) { statusClient.probe(p.host, p.port) }
                    val now = System.currentTimeMillis()
                    _homeStatus.value = when (result) {
                        // Keep the last HTTPS answer on screen until the new one is in.
                        is ProbeResult.Online -> ServerView(
                            false, true, result.status, result.latencyMs, null, now,
                            _homeStatus.value.httpsProblem.takeIf { result.scheme == "http" },
                        )
                        is ProbeResult.Offline -> ServerView(false, false, null, null, result.reason, now)
                    }
                    if (result is ProbeResult.Online && result.scheme == "http") {
                        val problem = statusClient.httpsProblem(p.host, p.port)
                        _homeStatus.value = _homeStatus.value.copy(httpsProblem = problem)
                    }
                }
                delay(15_000)
            }
        }
    }

    fun stopHomeProbe() {
        probeJob?.cancel()
        probeJob = null
    }

    fun refreshHomeProbe() {
        stopHomeProbe()
        startHomeProbe()
    }

    /**
     * Connects as soon as the app is on screen. Without local network access it waits for the user
     * to tap Connect, so the permission question comes with a reason and not on every launch.
     */
    fun onAppShown() {
        if (engine != null || !LocalNetwork.granted(getApplication())) return
        (store.find(lastConnected) ?: store.home)?.let(::connect)
    }

    /** Android may freeze an app that is off screen at any moment, so stop cleanly instead. */
    fun onAppHidden() = stopEngine()

    fun connect(preset: Preset) {
        lastConnected = preset.id
        // Compares the whole preset, so an edited address restarts the bridge.
        if (engine?.preset == preset) return
        stopEngine()
        engine = BridgeEngine(getApplication(), preset).also { it.start() }
    }

    /** Stays off until the user connects or opens the app again, which goes back to the home server. */
    fun disconnect() {
        lastConnected = null
        stopEngine()
    }

    fun refreshRunning() = engine?.refresh()

    private fun stopEngine() {
        engine?.stop()
        engine = null
    }

    override fun onCleared() = stopEngine()

    fun setHome(id: String) {
        store.setHome(id)
        refreshHomeProbe()
    }

    fun addPreset(name: String, host: String, port: Int): Preset {
        val p = store.add(name, host, port)
        if (store.home?.id == p.id) refreshHomeProbe() // the first server becomes home: check it now
        return p
    }
    fun editPreset(id: String, name: String, host: String, port: Int) {
        val p = store.edit(id, name, host, port) ?: return
        // A running bridge restarts with the new address; the home card re-checks it.
        if (engine?.preset?.id == id) connect(p)
        if (store.home?.id == id) refreshHomeProbe()
    }
    fun deletePreset(id: String) = store.delete(id)
    fun updateSettings(change: (Settings) -> Settings) = store.update(change)
}
