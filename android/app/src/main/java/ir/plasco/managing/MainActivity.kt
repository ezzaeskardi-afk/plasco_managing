package ir.plasco.managing

import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.core.view.WindowCompat
import ir.plasco.managing.model.ThemeMode
import ir.plasco.managing.ui.AppRoot

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        // Choose the launch/activity theme from the *saved app theme*, before the
        // window is created. values-night alone only follows the phone's setting,
        // so a manual dark theme on a light phone flashed a bright window first.
        // One tiny settings-row read is cheap and keeps the first frame honest.
        val container = (application as PlascoApp).container
        val theme = runCatching { container.db.readTheme() }.getOrDefault(ThemeMode.System)
        when (theme) {
            ThemeMode.Dark -> setTheme(R.style.Theme_Plasco_Dark)
            ThemeMode.Light -> setTheme(R.style.Theme_Plasco_Light)
            ThemeMode.System -> Unit
        }
        super.onCreate(savedInstanceState)
        when (theme) {
            ThemeMode.Dark -> enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
                navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            )
            ThemeMode.Light -> enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            )
            ThemeMode.System -> enableEdgeToEdge()
        }
        setContent {
            // کل برنامه راست‌چین است؛ حتی اگر گوشی زبانش راست‌چین نباشد.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                AppRoot(container = container)
            }
        }
    }

    /**
     * `setApplicationNightMode()` (called when the user flips the theme) can change
     * the app's uiMode while it is running. The platform re-applies the launch
     * theme's window flags on that change, so the bar icons must be set again from
     * the *resolved* configuration. Without this, switching dark → light left white
     * status-bar icons on the light background until the next cold start.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val dark = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}
