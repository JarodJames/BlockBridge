package za.co.fafo.blockbridge.ui

import android.app.Application
import android.content.Context
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import za.co.fafo.blockbridge.bridge.BridgeRuntime
import za.co.fafo.blockbridge.bridge.BridgeState
import za.co.fafo.blockbridge.bridge.ServerView
import za.co.fafo.blockbridge.data.Preset
import za.co.fafo.blockbridge.data.PresetStore
import za.co.fafo.blockbridge.data.Settings
import za.co.fafo.blockbridge.protocol.ProbeResult
import za.co.fafo.blockbridge.protocol.StatusClient
import za.co.fafo.blockbridge.service.BridgeService

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val store = PresetStore.get(app)
    private val statusClient = StatusClient()

    val presets: StateFlow<List<Preset>> = store.presets
    val settings: StateFlow<Settings> = store.settings
    val bridge: StateFlow<BridgeState> = BridgeRuntime.state

    /** Status of the home preset while the bridge is off, so the user sees it before connecting. */
    private val _homeStatus = MutableStateFlow(ServerView())
    val homeStatus: StateFlow<ServerView> = _homeStatus

    private val _batteryUnrestricted = MutableStateFlow(true)
    val batteryUnrestricted: StateFlow<Boolean> = _batteryUnrestricted

    private var probeJob: Job? = null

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
                        is ProbeResult.Online -> ServerView(false, true, result.status, result.latencyMs, null, now)
                        is ProbeResult.Offline -> ServerView(false, false, null, null, result.reason, now)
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

    fun connect(context: Context, preset: Preset) = BridgeService.start(context, preset.id)
    fun disconnect(context: Context) = BridgeService.stop(context)
    fun refreshRunning(context: Context) = bridge.value.preset?.let { BridgeService.refresh(context, it.id) }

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
        store.edit(id, name, host, port) ?: return
        // A running bridge restarts with the new address; the home card re-checks it.
        if (bridge.value.running && bridge.value.preset?.id == id) BridgeService.start(getApplication(), id)
        if (store.home?.id == id) refreshHomeProbe()
    }
    fun deletePreset(id: String) = store.delete(id)
    fun updateSettings(change: (Settings) -> Settings) = store.update(change)

    fun checkBattery(context: Context) {
        val pm = context.getSystemService(PowerManager::class.java)
        _batteryUnrestricted.value = pm.isIgnoringBatteryOptimizations(context.packageName)
    }
}
