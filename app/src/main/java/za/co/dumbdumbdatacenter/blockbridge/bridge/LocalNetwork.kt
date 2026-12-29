package za.co.dumbdumbdatacenter.blockbridge.bridge

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Android 17 (API 37) blocks all traffic to and from local network addresses, in both directions,
 * for apps targeting API 37 unless they hold ACCESS_LOCAL_NETWORK (the "Nearby devices" group).
 * Without it, LAN discovery packets are silently dropped while internet traffic still works.
 * https://developer.android.com/privacy-and-security/local-network-permission
 */
object LocalNetwork {
    const val PERMISSION = Manifest.permission.ACCESS_LOCAL_NETWORK

    const val MISSING_MESSAGE =
        "Local network access is off, so consoles can't see this phone. Open Block Bridge and allow " +
            "\"Nearby devices\", or turn it on in Settings > Apps > Block Bridge > Permissions."

    /** Whether the permission exists on this Android version and has to be asked for. */
    val required: Boolean get() = Build.VERSION.SDK_INT >= 37

    fun granted(context: Context): Boolean =
        !required || ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED
}
