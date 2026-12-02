package app.strap.sync

import android.content.Context
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.strap.StrapApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant

/**
 * The Quick Settings tile: tap to sync the strap; its subtitle says when it last synced. A
 * tile tap may not start a foreground service from the background, so the sync runs as an
 * expedited job ([SyncNowWorker]); the tile follows the sync while the panel is open.
 */
class SyncTile : TileService() {
    private var scope: CoroutineScope? = null
    private val app get() = application as StrapApp

    override fun onStartListening() {
        super.onStartListening()
        scope?.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { s -> s.launch { app.syncRunner.state.collect { show(it) } } }
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (app.vault.load() == null) return
        SyncNowWorker.enqueue(this)
    }

    private fun show(state: SyncState) {
        val tile = qsTile ?: return
        val busy = state is SyncState.Connecting || state is SyncState.Running
        tile.state = when {
            app.vault.load() == null -> Tile.STATE_UNAVAILABLE
            busy -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.label = "Sync strap"
        tile.subtitle = when {
            app.vault.load() == null -> "Not paired"
            busy -> "Syncing…"
            else -> app.store.lastSync()?.first?.let { "Synced " + ago(it) } ?: "Not synced yet"
        }
        tile.updateTile()
    }

    private fun ago(at: Instant): String {
        val m = Duration.between(at, Instant.now()).toMinutes()
        return when {
            m < 1 -> "just now"
            m < 60 -> "$m min ago"
            m < 24 * 60 -> "${m / 60} h ago"
            else -> "${m / (24 * 60)} d ago"
        }
    }
}

/** One full sync, as the app's Sync button runs it, from outside the app (the tile). */
class SyncNowWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        (applicationContext as StrapApp).syncRunner.run()
        return Result.success()
    }

    companion object {
        fun enqueue(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("sync_now", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<SyncNowWorker>().setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build())
        }
    }
}
