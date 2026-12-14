package io.pdof.app.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import io.pdof.app.MainActivity
import io.pdof.app.PdofApp
import io.pdof.app.R
import io.pdof.app.vm.Vm
import io.pdof.app.vm.VmState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the VM alive. UML is a plain child process of this app, so without a
 * foreground service Android freezes the whole guest as soon as the app leaves
 * the foreground. The service is also the only owner of the wake lock.
 */
class VmService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wakeLock: PowerManager.WakeLock? = null
    private var observer: Job? = null

    override fun onCreate() {
        super.onCreate()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PDOF:vm")
        wakeLock?.setReferenceCounted(false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Vm.stop()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                Vm.restart(this, prefs)
                return START_STICKY
            }
            else -> startVm()
        }
        return START_STICKY
    }

    private val prefs: io.pdof.app.Prefs get() = (applicationContext as io.pdof.app.PdofApp).prefs

    private fun startVm() {
        startForegroundCompat()
        if (Vm.state.value.isBusy) return
        Vm.start(this, prefs, scope)
        observer?.cancel()
        observer = scope.launch {
            Vm.state.collect { state ->
                updateNotification(state)
                if (state is VmState.Idle || state is VmState.Error) {
                    // Give the failure time to show in the UI, then release.
                    delay(1500)
                    stopSelf()
                }
            }
        }
    }

    private fun startForegroundCompat() {
        val notification = buildNotification(Vm.state.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
        if (prefs.keepAwake && wakeLock?.isHeld != true) {
            wakeLock?.acquire()
            Log.i(TAG, "wake lock held")
        } else if (!prefs.keepAwake && wakeLock?.isHeld == true) {
            wakeLock?.release()
            Log.i(TAG, "wake lock released by setting")
        }
    }

    private fun updateNotification(state: VmState) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(state))
        if (state is VmState.Idle || state is VmState.Error) {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
    }

    private fun buildNotification(state: VmState): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, VmService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, io.pdof.app.PdofApp.CHANNEL_VM)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(state.label)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(
                Notification.Action.Builder(null, getString(R.string.stop), stop).build(),
            )
            .build()
    }

    override fun onDestroy() {
        Vm.stop()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "PdofService"
        private const val NOTIF_ID = 41
        const val ACTION_START = "io.pdof.app.START_VM"
        const val ACTION_STOP = "io.pdof.app.STOP_VM"
        const val ACTION_RESTART = "io.pdof.app.RESTART_VM"

        fun start(context: Context) {
            val intent = Intent(context, VmService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.startService(Intent(context, VmService::class.java).setAction(ACTION_STOP))
        }
    }
}
