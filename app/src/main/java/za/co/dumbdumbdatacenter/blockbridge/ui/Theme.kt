package za.co.dumbdumbdatacenter.blockbridge.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val Light = lightColorScheme(
    primary = Color(0xFF2E7D32),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC8E6C9),
    onPrimaryContainer = Color(0xFF0B3D0F),
    secondary = Color(0xFF5D6F55),
    background = Color(0xFFF6F8F2),
    surface = Color(0xFFF6F8F2),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF8BD18F),
    onPrimary = Color(0xFF00390A),
    primaryContainer = Color(0xFF1B5E20),
    onPrimaryContainer = Color(0xFFC8E6C9),
    secondary = Color(0xFFBCCDB2),
    background = Color(0xFF121411),
    surface = Color(0xFF121411),
)

@Composable
fun BlockBridgeTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> {
            val ctx = LocalContext.current
            if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        }
        dark -> Dark
        else -> Light
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

/** Status colours that read in both themes. */
object StatusColors {
    val online = Color(0xFF2E7D32)
    val onlineDark = Color(0xFF8BD18F)
    val offline = Color(0xFFC62828)
    val offlineDark = Color(0xFFFF8A80)
    val warning = Color(0xFF8A5000)
    val warningDark = Color(0xFFFFB95C)
    val pending = Color(0xFF9E9E9E)
}
