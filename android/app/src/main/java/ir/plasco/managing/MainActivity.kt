package ir.plasco.managing

import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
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
        val theme = savedTheme()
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

    override fun onStop() {
        // The PIN unlock is a session, not a setting: a phone put down for a
        // helper must show the lock again. Rotation keeps the session.
        if (!isChangingConfigurations) {
            (application as PlascoApp).container.costLock.lock()
        }
        super.onStop()
    }

    /**
     * The window re-applies the *activity theme's* bar flags on every
     * configuration change. That theme was picked at cold start, so after a live
     * theme flip its flags are stale: an app that launched dark and was switched
     * to light got white icons on the light background after a rotation.
     *
     * Re-assert the appearance from the saved app theme here, and once more on the
     * next frame because the platform's own pass runs after this callback.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val dark = isDarkTheme(newConfig)
        applyBarAppearance(dark)
        window.decorView.post { applyBarAppearance(dark) }
    }

    private fun savedTheme(): ThemeMode =
        runCatching { (application as PlascoApp).container.db.readTheme() }
            .getOrDefault(ThemeMode.System)

    /**
     * Below Android 12 an explicit app theme does not change `newConfig`'s
     * uiMode, so the saved mode decides there (and stays authoritative on newer
     * versions too). Only the «system» mode follows the phone's setting.
     */
    private fun isDarkTheme(config: Configuration): Boolean = when (savedTheme()) {
        ThemeMode.Dark -> true
        ThemeMode.Light -> false
        ThemeMode.System ->
            config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }

    private fun applyBarAppearance(dark: Boolean) {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}
