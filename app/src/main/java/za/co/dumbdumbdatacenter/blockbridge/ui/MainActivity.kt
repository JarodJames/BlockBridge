package za.co.dumbdumbdatacenter.blockbridge.ui

import android.content.Intent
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import za.co.dumbdumbdatacenter.blockbridge.R
import za.co.dumbdumbdatacenter.blockbridge.bridge.BridgeLog
import za.co.dumbdumbdatacenter.blockbridge.bridge.LocalNetwork
import za.co.dumbdumbdatacenter.blockbridge.data.Preset

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    /** The preset to start once the permission question is answered. */
    private var pendingConnect: Preset? = null
    private var showLocalNetworkDialog by mutableStateOf(false)

    private val localNetworkPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        val preset = pendingConnect
        pendingConnect = null
        if (!LocalNetwork.granted(this)) {
            BridgeLog.w("UI", "Local network permission denied; consoles can't reach the phone")
            showLocalNetworkDialog = true
            return@registerForActivityResult
        }
        preset?.let(vm::connect)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            BlockBridgeTheme {
                // A phone that locks itself would stop the bridge while a console is joining.
                val bridge by vm.bridge.collectAsStateWithLifecycle()
                val view = LocalView.current
                DisposableEffect(view, bridge.running) {
                    view.keepScreenOn = bridge.running
                    onDispose { view.keepScreenOn = false }
                }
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
                        0 -> HomeScreen(vm, modifier, onConnect = ::connect)
                        1 -> ServersScreen(vm, modifier, onConnect = { connect(it); tab = 0 })
                        else -> DebugScreen(vm, modifier)
                    }
                }
                if (showLocalNetworkDialog) {
                    AlertDialog(
                        onDismissRequest = { showLocalNetworkDialog = false },
                        title = { Text("Allow local network access") },
                        text = {
                            Text(
                                "Consoles find and join the server through this phone over your Wi-Fi, and Android " +
                                    "blocks that unless Block Bridge may use the local network. In Settings, open " +
                                    "Permissions > Nearby devices and choose Allow, then come back to connect.",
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

    override fun onStart() {
        super.onStart()
        vm.onAppShown()
    }

    // onStop, not onPause: a dialog, the share sheet or split screen leaves the app visible.
    override fun onStop() {
        if (!isChangingConfigurations) vm.onAppHidden()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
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
        if (!LocalNetwork.granted(this)) {
            pendingConnect = preset
            localNetworkPermission.launch(LocalNetwork.PERMISSION)
            return
        }
        vm.connect(preset)
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
    }

    companion object {
        const val ACTION_CONNECT_HOME = "za.co.dumbdumbdatacenter.blockbridge.action.CONNECT_HOME"
    }
}
