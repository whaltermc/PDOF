package io.pdof.app

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import io.pdof.app.service.VmService
import io.pdof.app.ui.HomeScreen
import io.pdof.app.ui.PdofTheme
import io.pdof.app.ui.SetupScreen
import io.pdof.app.ui.ViewerScreen
import io.pdof.app.vm.Vm

class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = (application as PdofApp).prefs
        enableEdgeToEdge()
        WindowCompat.setDecorFitsSystemWindows(window, true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            PdofTheme {
                var screen by remember { mutableStateOf(Screen.Home) }
                PdofAppHost(
                    prefs = prefs,
                    screen = screen,
                    onScreen = { screen = it },
                    onStartVm = { VmService.start(this) },
                    onStopVm = { VmService.stop(this) },
                    onRestartVm = { startService(Intent(this, VmService::class.java).setAction(VmService.ACTION_RESTART)) },
                    onRequestBatteryExemption = { requestBatteryExemption() },
                    onShareFile = { file -> share(file) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        applyRotation(prefs.rotation)
    }

    override fun onDestroy() {
        super.onDestroy()
    }

    private fun applyRotation(rotation: Int) {
        requestedOrientation = when (rotation) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            2 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            3 -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            4 -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun requestBatteryExemption() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:$packageName")),
            )
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun share(file: java.io.File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, file.name)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                },
                getString(R.string.diagnostics),
            ),
        )
    }

    enum class Screen { Home, Setup, Viewer }
}

@Composable
private fun PdofAppHost(
    prefs: Prefs,
    screen: MainActivity.Screen,
    onScreen: (MainActivity.Screen) -> Unit,
    onStartVm: () -> Unit,
    onStopVm: () -> Unit,
    onRestartVm: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onShareFile: (java.io.File) -> Unit,
) {
    when (screen) {
        MainActivity.Screen.Home -> HomeScreen(
            prefs = prefs,
            onOpenSetup = { onScreen(MainActivity.Screen.Setup) },
            onOpenDesktop = { onScreen(MainActivity.Screen.Viewer) },
            onStart = onStartVm,
            onStop = onStopVm,
            onRestart = onRestartVm,
            onShareFile = onShareFile,
        )
        MainActivity.Screen.Setup -> SetupScreen(
            prefs = prefs,
            onBack = { onScreen(MainActivity.Screen.Home) },
            onRequestBatteryExemption = onRequestBatteryExemption,
        )
        MainActivity.Screen.Viewer -> ViewerScreen(
            prefs = prefs,
            onBack = { onScreen(MainActivity.Screen.Home) },
        )
    }
}
