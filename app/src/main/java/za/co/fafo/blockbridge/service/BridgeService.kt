package za.co.fafo.blockbridge.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import za.co.fafo.blockbridge.R
import za.co.fafo.blockbridge.bridge.BridgeEngine
import za.co.fafo.blockbridge.bridge.BridgeLog
import za.co.fafo.blockbridge.bridge.BridgeState
import za.co.fafo.blockbridge.data.PresetStore
import za.co.fafo.blockbridge.protocol.stripFormatting
import za.co.fafo.blockbridge.ui.MainActivity

/**
 * Keeps the bridge alive while the phone is locked or another app is in front:
 * a connectedDevice foreground service with a persistent notification, a partial wake lock,
 * Wi-Fi locks (high-perf, plus low-latency on API 29+) and a multicast lock so LAN broadcasts
 * keep arriving. START_REDELIVER_INTENT brings it back on the same preset if the system kills it.
 */
class BridgeService : Service() {
    private val tag = "Service"
    private var engine: BridgeEngine? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var notifyJob: Job? = null

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var lowLatencyLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            BridgeLog.i(tag, "Stop requested")
            stopBridge()
            return START_NOT_STICKY
        }
        val store = PresetStore.get(this)
        val presetId = intent?.getStringExtra(EXTRA_PRESET) ?: store.lastRunning ?: store.home?.id
        val preset = store.find(presetId) ?: store.home
        if (preset == null) {
            // No server to bridge (all deleted). startForegroundService still requires a
            // startForeground call before stopping, or Android crashes the app.
            startInForeground(buildNotification(BridgeState()))
            stopBridge()
            return START_NOT_STICKY
        }
        if (flags and START_FLAG_REDELIVERY != 0) BridgeLog.i(tag, "Restarted by the system, resuming ${preset.name}")

        startInForeground(buildNotification(BridgeState(running = true, preset = preset)))
        acquireLocks()

        // Compares the whole preset, so an edited address restarts the engine.
        if (engine?.preset != preset) {
            engine?.stop()
            store.lastRunning = preset.id
            engine = BridgeEngine(applicationContext, preset).also { it.start() }
        } else if (intent?.action == ACTION_REFRESH) {
            engine?.refresh()
        }
        watchState()
        return START_REDELIVER_INTENT
    }

    private fun startInForeground(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        } catch (e: Exception) {
            // Android 12+ refuses to start a foreground service from the background in some cases.
            BridgeLog.e(tag, "Could not start in the foreground", e)
            stopSelf()
        }
    }

    @OptIn(kotlinx.coroutines.FlowPreview::class) // sample(): one notification update per second at most
    private fun watchState() {
        if (notifyJob != null) return
        val nm = getSystemService(NotificationManager::class.java)
        notifyJob = scope.launch {
            engine?.state
                ?.sample(1000)
                ?.map { it to notificationText(it) }
                ?.distinctUntilChanged { a, b -> a.second == b.second }
                ?.collect { (state, _) ->
                    if (state.running) nm.notify(NOTIFICATION_ID, buildNotification(state))
                }
        }
    }

    @SuppressLint("WakelockTimeout") // Held for as long as the user keeps the bridge on; released on Stop.
    private fun acquireLocks() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BlockBridge:bridge")
                .apply { setReferenceCounted(false); acquire() }
        }
        val wifi = applicationContext.getSystemService(WifiManager::class.java) ?: return
        if (wifiLock == null) {
            @Suppress("DEPRECATION") // still honoured on many OEM builds; low-latency covers API 29+
            wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "BlockBridge:wifi")
                .apply { setReferenceCounted(false); acquire() }
        }
        if (lowLatencyLock == null && Build.VERSION.SDK_INT >= 29) {
            lowLatencyLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "BlockBridge:wifi-ll")
                .apply { setReferenceCounted(false); acquire() }
        }
        if (multicastLock == null) {
            multicastLock = wifi.createMulticastLock("BlockBridge:lan").apply { setReferenceCounted(false); acquire() }
        }
        BridgeLog.d(tag) { "Locks held: wake, wifi high-perf${if (Build.VERSION.SDK_INT >= 29) ", wifi low-latency" else ""}, multicast" }
    }

    private fun releaseLocks() {
        listOf(wakeLock, wifiLock, lowLatencyLock).forEach {
            try {
                when (it) {
                    is PowerManager.WakeLock -> if (it.isHeld) it.release()
                    is WifiManager.WifiLock -> if (it.isHeld) it.release()
                }
            } catch (_: Exception) {
            }
        }
        multicastLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLock = null
        lowLatencyLock = null
        multicastLock = null
    }

    private fun stopBridge() {
        engine?.stop()
        engine = null
        PresetStore.get(this).lastRunning = null
        releaseLocks()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        engine?.stop()
        engine = null
        releaseLocks()
        scope.cancel()
        super.onDestroy()
    }

    private fun buildNotification(state: BridgeState): Notification {
        ensureChannel(this)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, BridgeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val (title, text) = notificationText(state)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, getString(R.string.stop), stop)
            .build()
    }

    companion object {
        const val ACTION_START = "za.co.fafo.blockbridge.action.START"
        const val ACTION_STOP = "za.co.fafo.blockbridge.action.STOP"
        const val ACTION_REFRESH = "za.co.fafo.blockbridge.action.REFRESH"
        const val EXTRA_PRESET = "preset"
        private const val CHANNEL_ID = "bridge"
        private const val NOTIFICATION_ID = 1

        fun start(context: Context, presetId: String) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, BridgeService::class.java).setAction(ACTION_START).putExtra(EXTRA_PRESET, presetId),
            )
        }

        fun stop(context: Context) {
            context.startService(Intent(context, BridgeService::class.java).setAction(ACTION_STOP))
        }

        fun refresh(context: Context, presetId: String) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, BridgeService::class.java).setAction(ACTION_REFRESH).putExtra(EXTRA_PRESET, presetId),
            )
        }

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, context.getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW)
                        .apply { description = context.getString(R.string.notification_channel_desc); setShowBadge(false) },
                )
            }
        }

        /** Title and body of the persistent notification. */
        fun notificationText(state: BridgeState): Pair<String, String> {
            val name = state.preset?.name ?: "Block Bridge"
            val title = "Bridging $name"
            val parts = ArrayList<String>()
            state.bridgeError?.let { return title to it }
            val server = state.server
            when {
                server.checking && server.online == null -> parts += "Checking server…"
                server.online == true -> {
                    val s = server.status
                    parts += "Online"
                    if (s != null) {
                        stripFormatting(s.name).trim().takeIf { it.isNotEmpty() }?.let { parts += it }
                        parts += "${s.players}/${s.maxPlayers} players"
                        if (s.version.isNotBlank()) parts += s.version
                    }
                    server.latencyMs?.let { parts += "$it ms" }
                }
                else -> parts += "Offline: ${server.error ?: "server not responding"}"
            }
            val consoles = state.consoles.size
            parts += when {
                consoles > 0 -> "$consoles console${if (consoles == 1) "" else "s"} joining"
                state.consolesLooking.isNotEmpty() -> "${state.consolesLooking.size} console${if (state.consolesLooking.size == 1) "" else "s"} on the LAN list"
                else -> "No consoles yet"
            }
            if (state.handedOff > 0) parts += "${state.handedOff} sent to server"
            if (!state.network.onWifi) parts += "Phone is not on Wi-Fi"
            return title to parts.joinToString(" · ")
        }
    }
}
