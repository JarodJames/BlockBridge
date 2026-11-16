package za.co.fafo.blockbridge.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import za.co.fafo.blockbridge.R
import za.co.fafo.blockbridge.bridge.BridgeLog
import za.co.fafo.blockbridge.bridge.LocalNetwork
import za.co.fafo.blockbridge.data.Preset

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    /** The preset to start once the permission questions are answered. */
    private var pendingConnect: Preset? = null
    private var showBatteryDialog by mutableStateOf(false)
    private var showLocalNetworkDialog by mutableStateOf(false)

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.POST_NOTIFICATIONS] == false) {
            BridgeLog.w("UI", "Notification permission denied; the bridge still runs, without a visible notification")
        }
        val preset = pendingConnect
        pendingConnect = null
        if (!LocalNetwork.granted(this)) {
            BridgeLog.w("UI", "Local network permission denied; consoles can't reach the phone")
            showLocalNetworkDialog = true
            return@registerForActivityResult
        }
        preset?.let { startBridge(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            BlockBridgeTheme {
                var tab by rememberSaveable { mutableIntStateOf(0) }
                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            listOf(
                                Triple("Home", R.drawable.ic_tab_home, 0),
                                Triple("Servers", R.drawable.ic_tab_servers, 1),
                                Triple("Debug", R.drawable.ic_tab_debug, 2),
                            ).forEach { (label, icon, index) ->
                                NavigationBarItem(
                                    selected = tab == index,
                                    onClick = { tab = index },
                                    icon = { Icon(painterResource(icon), contentDescription = null) },
                                    label = { Text(label) },
                                )
                            }
                        }
                    },
                ) { padding ->
                    val modifier = Modifier.padding(padding)
                    when (tab) {
                        0 -> HomeScreen(vm, modifier, onConnect = ::connect, onAllowBattery = ::openBatterySettings)
                        1 -> ServersScreen(vm, modifier, onConnect = { connect(it); tab = 0 })
                        else -> DebugScreen(vm, modifier)
                    }
                }
                if (showBatteryDialog) {
                    AlertDialog(
                        onDismissRequest = { showBatteryDialog = false },
                        title = { Text("Keep running in the background?") },
                        text = {
                            Text(
                                "Many phones (Samsung, Xiaomi and others) freeze background apps while the screen is " +
                                    "off, and consoles would stop seeing the server. Allow Block Bridge to ignore battery " +
                                    "optimisation so it keeps answering. On Samsung, also add it to \"Never sleeping apps\"; " +
                                    "on Xiaomi, turn on Autostart (see the README).",
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = { showBatteryDialog = false; openBatterySettings() }) { Text("Allow") }
                        },
                        dismissButton = { TextButton(onClick = { showBatteryDialog = false }) { Text("Not now") } },
                    )
                }
                if (showLocalNetworkDialog) {
                    AlertDialog(
                        onDismissRequest = { showLocalNetworkDialog = false },
                        title = { Text("Allow local network access") },
                        text = {
                            Text(
                                "Consoles find and join the server through this phone over your Wi-Fi, and Android " +
                                    "blocks that unless Block Bridge may use the local network. In Settings, open " +
                                    "Permissions > Nearby devices and choose Allow, then tap Connect again.",
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = { showLocalNetworkDialog = false; openAppSettings() }) { Text("Open settings") }
                        },
                        dismissButton = { TextButton(onClick = { showLocalNetworkDialog = false }) { Text("Cancel") } },
                    )
                }
            }
        }
        // Only on a fresh launch, so rotating the screen does not reconnect.
        if (savedInstanceState == null) handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        vm.checkBattery(this)
        vm.startHomeProbe()
    }

    override fun onPause() {
        vm.stopHomeProbe()
        super.onPause()
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == ACTION_CONNECT_HOME) {
            BridgeLog.i("UI", "Launcher shortcut: connect home server")
            // With no server added yet, the shortcut just opens the app on the Home tab.
            vm.home?.let { connect(it) }
        }
    }

    private fun connect(preset: Preset) {
        val missing = buildList {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (!LocalNetwork.granted(this@MainActivity)) add(LocalNetwork.PERMISSION)
        }
        if (missing.isNotEmpty()) {
            pendingConnect = preset
            permissions.launch(missing.toTypedArray())
            return
        }
        startBridge(preset)
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
    }

    private fun startBridge(preset: Preset) {
        vm.connect(this, preset)
        vm.checkBattery(this)
        if (!vm.batteryUnrestricted.value && !vm.settings.value.batteryPromptShown) {
            vm.updateSettings { it.copy(batteryPromptShown = true) }
            showBatteryDialog = true
        }
    }

    // The app's core function is answering consoles while the screen is off, and OEM battery managers
    // freeze it otherwise. Asked once after the first Connect; the user can decline.
    @SuppressLint("BatteryLife")
    private fun openBatterySettings() {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:$packageName".toUri())
        try {
            startActivity(direct)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    companion object {
        const val ACTION_CONNECT_HOME = "za.co.fafo.blockbridge.action.CONNECT_HOME"
    }
}
