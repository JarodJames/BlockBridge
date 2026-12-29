package za.co.dumbdumbdatacenter.blockbridge.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import za.co.dumbdumbdatacenter.blockbridge.BuildConfig
import za.co.dumbdumbdatacenter.blockbridge.bridge.AnswerMode
import za.co.dumbdumbdatacenter.blockbridge.bridge.BridgeLog

@Composable
fun DebugScreen(vm: MainViewModel, modifier: Modifier) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val version by BridgeLog.version.collectAsStateWithLifecycle()
    val lines = remember(version) { BridgeLog.snapshot().asReversed().take(400) }
    val context = LocalContext.current

    LazyColumn(
        modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text("Debug", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
            Text("Block Bridge ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SwitchRow(
                        "Debug logging",
                        "Logs every discovery and signaling message (full SDP), every game packet and WebRTC state. Turn on before testing with a console, then share the log.",
                        settings.debug,
                    ) { on -> vm.updateSettings { it.copy(debug = on) } }
                    Text("How the answer's ICE candidates are sent", style = MaterialTheme.typography.titleSmall)
                    AnswerMode.entries.forEach { mode ->
                        Row(
                            Modifier.fillMaxWidth().selectable(settings.answerMode == mode) { vm.updateSettings { it.copy(answerMode = mode) } },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = settings.answerMode == mode, onClick = null)
                            Column(Modifier.padding(start = 8.dp)) {
                                Text(mode.name.lowercase().replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    when (mode) {
                                        AnswerMode.INLINE -> "In the answer (default, works on Xbox)"
                                        AnswerMode.TRICKLE -> "As separate CANDIDATEADD messages, like vanilla hosts"
                                        AnswerMode.BOTH -> "Both of the above"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    SwitchRow(
                        "Resend the answer",
                        "Sends the answer again after 2 and 4 seconds if the console has not connected. Try this if joins time out on a busy Wi-Fi.",
                        settings.resendAnswer,
                    ) { on -> vm.updateSettings { it.copy(resendAnswer = on) } }
                    var cardVersion by rememberSaveable { mutableStateOf(settings.cardVersion) }
                    Text("World card version", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "The game version the LAN list entry claims, sent exactly as typed (e.g. 1.26.62). Consoles may hide worlds newer than their own version. Leave blank to use the server's. Applies straight away.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = cardVersion,
                        onValueChange = { v ->
                            cardVersion = v
                            vm.updateSettings { it.copy(cardVersion = v) }
                        },
                        placeholder = { Text("From the server") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("The answer settings apply to the next console that joins.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val file = BridgeLog.exportForSharing("${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    if (file == null) {
                        Toast.makeText(context, "No log yet", Toast.LENGTH_SHORT).show()
                    } else {
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.logs", file)
                        val send = Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_STREAM, uri)
                            .putExtra(Intent.EXTRA_SUBJECT, "Block Bridge log")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        context.startActivity(Intent.createChooser(send, "Share log"))
                    }
                }) { Text("Share log") }
                OutlinedButton(onClick = { BridgeLog.clear() }) { Text("Clear") }
            }
        }
        item { Text("Newest first", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(lines) { line ->
            Text(
                line.format(),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                color = when (line.level) {
                    BridgeLog.Level.ERROR -> MaterialTheme.colorScheme.error
                    BridgeLog.Level.WARN -> MaterialTheme.colorScheme.tertiary
                    BridgeLog.Level.DEBUG -> MaterialTheme.colorScheme.onSurfaceVariant
                    BridgeLog.Level.INFO -> MaterialTheme.colorScheme.onSurface
                },
            )
        }
    }
}

@Composable
private fun SwitchRow(title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
