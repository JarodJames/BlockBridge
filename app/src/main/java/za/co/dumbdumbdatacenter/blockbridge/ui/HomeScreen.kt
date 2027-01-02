package za.co.dumbdumbdatacenter.blockbridge.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import za.co.dumbdumbdatacenter.blockbridge.R
import za.co.dumbdumbdatacenter.blockbridge.bridge.ConsoleSession
import za.co.dumbdumbdatacenter.blockbridge.bridge.ConsoleView
import za.co.dumbdumbdatacenter.blockbridge.bridge.ServerView
import za.co.dumbdumbdatacenter.blockbridge.data.Preset
import za.co.dumbdumbdatacenter.blockbridge.protocol.stripFormatting

@Composable
fun HomeScreen(vm: MainViewModel, modifier: Modifier, onConnect: (Preset) -> Unit) {
    val bridge by vm.bridge.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val presets by vm.presets.collectAsStateWithLifecycle()
    val homeStatus by vm.homeStatus.collectAsStateWithLifecycle()

    val home = presets.firstOrNull { it.id == settings.homeId } ?: presets.firstOrNull()
    val shown = if (bridge.running) bridge.preset ?: home else home
    val server = if (bridge.running) bridge.server else homeStatus
    var adding by remember { mutableStateOf(false) }

    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Block Bridge", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "Shows your server in Minecraft's Worlds list on consoles connected to this Wi-Fi.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (shown == null) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Add your server", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Enter the address and port of the Bedrock server the consoles should join. " +
                            "The server must accept NetherNet (WebRTC) connections, for example Geyser with " +
                            "transport: nethernet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Button(onClick = { adding = true }, modifier = Modifier.fillMaxWidth().height(72.dp)) {
                Text("Add server", style = MaterialTheme.typography.titleLarge)
            }
        } else {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        if (bridge.running) "BRIDGING" else "HOME SERVER",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(shown.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text("${shown.host}:${shown.port}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    ServerStatusBlock(server, onRefresh = {
                        if (bridge.running) vm.refreshRunning() else vm.refreshHomeProbe()
                    })
                }
            }

            server.httpsProblem?.let { Notice(it.message(shown.host), error = true) }

            if (bridge.running) {
                OutlinedButton(
                    onClick = { vm.disconnect() },
                    modifier = Modifier.fillMaxWidth().height(72.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Disconnect", style = MaterialTheme.typography.titleLarge) }
            } else {
                Button(onClick = { onConnect(shown) }, modifier = Modifier.fillMaxWidth().height(72.dp)) {
                    Text("Connect", style = MaterialTheme.typography.titleLarge)
                }
            }
        }

        bridge.bridgeError?.let { Notice(it, error = true) }
        if (bridge.running && !bridge.network.onWifi) {
            Notice("This phone is not on Wi-Fi. The console must be on the same network as the phone (the same Wi-Fi, or this phone's hotspot).", error = false)
        }
        if (bridge.running && bridge.consoles.isEmpty() && bridge.recent.firstOrNull()?.stage == ConsoleSession.Stage.TRANSFERRED) {
            Notice("Sent to the server. You can close Block Bridge now, or keep it open if another console is joining.", error = false)
        }

        if (bridge.running) ConsolesCard(bridge.consoles, bridge.recent, bridge.consolesLooking, bridge.handedOff, bridge.network.ipv4)

        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("On the console", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("1. Connect it to the same Wi-Fi as this phone.", style = MaterialTheme.typography.bodyMedium)
                Text("2. Minecraft → Play → Worlds → ${shown?.name ?: "your server"}.", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "3. Keep Block Bridge open until the console has joined. The game loads briefly, then moves to the real server by itself. After that you can close the app; gameplay does not go through this phone.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        PrivacyPolicyLink(Modifier.align(Alignment.CenterHorizontally))
    }

    if (adding) ServerDialog(onDismiss = { adding = false }, onSave = { n, h, p -> vm.addPreset(n, h, p); adding = false })
}

/** Google Play requires the policy to be reachable from inside the app. */
@Composable
private fun PrivacyPolicyLink(modifier: Modifier) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val url = stringResource(R.string.privacy_policy_url)
    TextButton(
        onClick = {
            try {
                uriHandler.openUri(url)
            } catch (_: Exception) { // no browser on the phone
                Toast.makeText(context, url, Toast.LENGTH_LONG).show()
            }
        },
        modifier = modifier,
    ) { Text(stringResource(R.string.privacy_policy)) }
}

@Composable
private fun ServerStatusBlock(server: ServerView, onRefresh: () -> Unit) {
    val dark = isSystemInDarkTheme()
    val (color, label) = when {
        server.online == null -> StatusColors.pending to "Checking server…"
        server.online == false -> (if (dark) StatusColors.offlineDark else StatusColors.offline) to "Server offline"
        // Not green: most consoles are up to date, and those can't join.
        server.httpsProblem != null -> (if (dark) StatusColors.warningDark else StatusColors.warning) to "Online, HTTPS problem"
        else -> (if (dark) StatusColors.onlineDark else StatusColors.online) to "Server online"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.titleMedium, color = color, modifier = Modifier.weight(1f))
        TextButton(onClick = onRefresh) { Text("Check now") }
    }
    val s = server.status
    if (s != null && server.online == true) {
        Detail("MOTD", stripFormatting(s.name).ifBlank { "—" })
        Detail("Version", "${s.version.ifBlank { "?" }} (protocol ${s.protocol})")
        Detail("Players", "${s.players} / ${s.maxPlayers}")
        server.latencyMs?.let { Detail("Latency", "$it ms (status check)") }
    }
    server.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun Detail(label: String, value: String) {
    Row {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(88.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Notice(text: String, error: Boolean) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Text(
            text,
            Modifier.padding(16.dp),
            color = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun ConsolesCard(active: List<ConsoleView>, recent: List<ConsoleView>, looking: List<String>, handedOff: Int, phoneIp: String?) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Consoles", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Detail("Joining", active.size.toString())
            Detail("On LAN list", if (looking.isEmpty()) "none seen yet" else looking.joinToString())
            Detail("Sent", "$handedOff to the server")
            phoneIp?.let { Detail("This phone", it) }
            (active + recent).take(6).forEach { c ->
                val color = when (c.stage) {
                    ConsoleSession.Stage.FAILED -> MaterialTheme.colorScheme.error
                    ConsoleSession.Stage.TRANSFERRED -> MaterialTheme.colorScheme.primary
                    else -> Color.Unspecified
                }
                Text(
                    "${c.address ?: "console"} · ${c.stage.label}: ${c.detail}",
                    style = MaterialTheme.typography.bodySmall,
                    color = color,
                )
            }
        }
    }
}
