package app.strap

import android.app.Application
import app.strap.api.ApiClient
import app.strap.api.BackupServer
import app.strap.api.LocalReader
import app.strap.api.Reader
import app.strap.integrations.Dawarich
import app.strap.integrations.ExerciseNames
import app.strap.integrations.HealthConnect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import app.strap.integrations.OpenGymSync
import app.strap.pairing.KeyVault
import app.strap.store.LocalStore
import app.strap.sync.AlarmKeeper
import app.strap.sync.Background
import app.strap.sync.Owner
import app.strap.sync.PhoneScience
import app.strap.sync.Restore
import app.strap.sync.SyncRunner
import app.strap.sync.ZoneLog

/** Process-wide singletons. Small enough that a DI framework would be ceremony. */
class StrapApp : Application() {
    val store: LocalStore by lazy { LocalStore(this) }
    val vault: KeyVault by lazy { KeyVault(this) }
    val alarms: AlarmKeeper by lazy { AlarmKeeper(this) }
    val background: Background by lazy { Background(this) }
    val zones: ZoneLog by lazy { ZoneLog(this) }

    /** The owner's openGym sessions (D41) and Dawarich tracks (D42), when connected in Settings. */
    val openGym: OpenGymSync by lazy { OpenGymSync(store, vault) }
    val exerciseNames: ExerciseNames by lazy { ExerciseNames(this) { openGym.customNames() } }
    val dawarich: Dawarich by lazy { Dawarich(vault) }
    val weather: app.strap.integrations.Weather by lazy { app.strap.integrations.Weather(this) }
    val visibility: app.strap.ui.settings.Visibility by lazy { app.strap.ui.settings.Visibility(this) }
    val unitChoice: app.strap.ui.settings.UnitChoice by lazy { app.strap.ui.settings.UnitChoice(this) }

    /** Ridge's days written to Health Connect (D45), when turned on in Settings. */
    val healthConnect: HealthConnect by lazy { HealthConnect(this, store, science, owner) }
    private val exports = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Writes what is owed to Health Connect, off the caller's thread. */
    fun exportHealth() {
        exports.launch { healthConnect.export() }
    }

    /** The backup server, if one is set up (D34: it is optional). */
    val server: () -> BackupServer? = { vault.loadServer()?.let(::ApiClient) }
    val owner: Owner by lazy { Owner(store, server, zones) }
    val science: PhoneScience by lazy { PhoneScience(store, server, owner) }
    val restore: Restore by lazy { Restore(store, server, owner, science).also { r -> science.backfill = r::backfill } }

    /** What the screens read: the numbers this phone works out (D34). */
    fun reader(): Reader = LocalReader(science, store, owner, openGym, dawarich)

    /** Set up with no server (D34 S5): the phone keeps everything itself. */
    val withoutServer: Boolean get() = store.metaValue(NO_SERVER) == "1"

    fun setUpWithoutServer() {
        store.setMetaValue(NO_SERVER, "1")
        owner.ensureBaseZone()
    }

    override fun onCreate() {
        super.onCreate()
        zones.record() // a backstop for a change the broadcast missed (D31)
        background.scheduleBackup(vault.loadServer() != null)
        science.onDerived = { from -> healthConnect.touched(from); exportHealth() }
        // An openGym session added, edited or deleted changes the workouts Health Connect gets (D44, D53).
        openGym.onChanged = { at -> healthConnect.touched((owner.zones()?.dateOf(at) ?: at.atZone(java.time.ZoneId.systemDefault()).toLocalDate())); exportHealth() }
        restore // wires the one-time backfill of the server's history into the science
        app.strap.ui.widget.WidgetUpdater.watch(this)
        app.strap.ui.shell.Shortcut.publish(this)
    }
    val syncRunner: SyncRunner by lazy { SyncRunner(this, store, vault, alarms) }

    private companion object {
        const val NO_SERVER = "set_up_without_server"
    }
}
