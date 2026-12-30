package panko.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import panko.app.ui.PankoRoot
import panko.app.ui.theme.PankoTheme
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { startService() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val theme = vm.settings.collectAsStateWithLifecycle().value.theme
            val dark = when (theme) { "LIGHT" -> false; "DARK" -> true; else -> androidx.compose.foundation.isSystemInDarkTheme() }
            // status-bar icons follow Panko's own theme, not the phone's: dark icons on the light theme and vice versa
            androidx.compose.runtime.DisposableEffect(dark) {
                val style = androidx.activity.SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose {}
            }
            val setupDone = vm.settings.collectAsStateWithLifecycle().value.setupDone
            val animations = vm.settings.collectAsStateWithLifecycle().value.animations
            PankoTheme(dark) {
                androidx.compose.runtime.CompositionLocalProvider(panko.app.ui.components.LocalAnimations provides animations) {
                    // a new install gets the intro and the setup wizard first; they ask for permissions as they go
                    androidx.compose.animation.Crossfade(setupDone, animationSpec = panko.app.ui.components.motion(androidx.compose.animation.core.tween()), label = "setup") { done ->
                        if (done) PankoRoot(vm) else panko.app.ui.FirstRun(vm, onFinished = ::startService)
                    }
                }
            }
        }
        if (vm.prefs.setupDone) {
            val need = neededPermissions()
            if (need.isEmpty()) startService() else permissions.launch(need.toTypedArray())
        }
    }

    override fun onResume() {
        super.onResume()
        vm.onResume()
    }

    private fun neededPermissions(): List<String> {
        val p = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) { p += Manifest.permission.BLUETOOTH_SCAN; p += Manifest.permission.BLUETOOTH_CONNECT }
        else p += Manifest.permission.ACCESS_FINE_LOCATION
        if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.POST_NOTIFICATIONS
        return p.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    }

    private fun startService() = (application as PankoApp).startRingService()
}
