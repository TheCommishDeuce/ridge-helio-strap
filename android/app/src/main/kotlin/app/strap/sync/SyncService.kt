package app.strap.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.strap.StrapApp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Keeps the process alive while a sync holds the strap. Started for one sync and stops
 * itself when it ends; the connection is owned by [SyncRunner], not by this service. A start
 * while one runs (a double tap, the shortcut beside sync-on-open) rides on that sync: stopping
 * for it would take the running sync down with the service.
 */
class SyncService : LifecycleService() {
    private var sync: Job? = null
    private var lastStart = 0

    /** What a start runs; the tests put their own here. */
    internal var work: suspend () -> Unit = { (application as StrapApp).syncRunner.run() }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        lastStart = startId
        if (sync?.isActive != true) sync = lifecycleScope.launch {
            work()
            // By the newest start: one that is on its way keeps the service, and runs its own sync.
            stopSelf(lastStart)
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Strap sync", NotificationManager.IMPORTANCE_LOW))
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Syncing strap")
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "sync"
        private const val NOTIFICATION_ID = 1

        fun start(context: Context) {
            // Without the Nearby devices permission Android ends an app that starts this service.
            // The sync runs without it then, and says what is missing.
            if (mayReachStrap(context)) context.startForegroundService(Intent(context, SyncService::class.java))
            else (context.applicationContext as StrapApp).syncRunner.runBare()
        }
    }
}
