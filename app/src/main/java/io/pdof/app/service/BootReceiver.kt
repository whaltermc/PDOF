package io.pdof.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import io.pdof.app.PdofApp

/**
 * Starts the VM after the phone boots, when the user asked for that. Android
 * also blocks this until the app has the notification permission and is exempt
 * from battery optimisation; Setup asks for both.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val prefs = (context.applicationContext as PdofApp).prefs
        if (!prefs.startOnBoot) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            return // a foreground service without its notification will not start
        }
        VmService.start(context)
    }
}
