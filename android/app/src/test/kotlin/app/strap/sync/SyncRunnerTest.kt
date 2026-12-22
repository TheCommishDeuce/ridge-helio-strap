package app.strap.sync

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import app.strap.FakeKeyStore
import app.strap.PhoneTest
import app.strap.StrapApp
import app.strap.pairing.Pairing
import app.strap.pairing.ServerLink
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The real app object with a strap paired, and the Nearby devices permission as each test sets it. */
class SyncRunnerTest : PhoneTest() {
    private val system = shadowOf(RuntimeEnvironment.getApplication())

    /** Not started: its onCreate schedules WorkManager jobs, which the tests do without. */
    private val app: StrapApp = StrapApp().also { app ->
        val base = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = app
        }
        ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java).apply { isAccessible = true }.invoke(app, base)
    }

    @Before
    fun pair() {
        FakeKeyStore.install()
        app.syncRunner // reads the last battery as it is made, before a test breaks the store
        app.vault.save(assertNotNull(Pairing.parse("AA:BB:CC:DD:EE:FF", "00112233445566778899aabbccddeeff")))
    }

    @After
    fun close() = app.store.close()

    @Test
    fun `a sync without the Nearby devices permission says so and starts no service`() = runBlocking {
        system.denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        SyncService.start(app)
        assertNull(system.nextStartedService, "Android ends an app that starts the service without the permission")
        val ended = withTimeout(10_000) { app.syncRunner.state.filterIsInstance<SyncState.Finished>().first() }
        assertContains(assertNotNull(ended.failure), "Nearby devices permission is off")
    }

    @Test
    fun `nothing connects without the permission, whoever asks`() = runBlocking {
        system.denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        val job = app.syncRunner.strapJob { error("it connected") }
        assertNull(job.value)
        assertContains(assertNotNull(job.failure), "Nearby devices permission is off")
        assertContains(assertNotNull(app.syncRunner.collect()?.failure), "Nearby devices permission is off")
    }

    @Test
    fun `with the permission the service carries the sync`() {
        system.grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        SyncService.start(app)
        assertEquals(SyncService::class.java.name, system.nextStartedService?.component?.className)
    }

    @Test
    fun `an error inside a sync is told as that error, not as a busy strap`() = runBlocking {
        app.store.writableDatabase.execSQL("DROP TABLE meta")
        val ended = assertNotNull(app.syncRunner.collect(), "null says the strap was busy")
        assertContains(assertNotNull(ended.failure), "The sync failed: no such table")
        assertTrue(ended.background)
        assertEquals<SyncState>(ended, app.syncRunner.state.value)
    }

    @Test
    fun `an error inside a backup ends it with that error`() = runBlocking {
        app.vault.saveServer(assertNotNull(ServerLink.parse("https://ridge.example.com", "a".repeat(64))))
        app.store.writableDatabase.execSQL("DROP TABLE meta")
        assertContains(assertNotNull(app.syncRunner.backupNow()), "The backup failed: no such table")
        assertEquals<SyncState>(app.syncRunner.state.value, assertNotNull(app.syncRunner.state.value as? SyncState.Finished))
    }
}
