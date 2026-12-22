package app.strap.sync

import android.os.Looper
import app.strap.PhoneTest
import kotlinx.coroutines.CompletableDeferred
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncServiceTest : PhoneTest() {
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun `a second start leaves the running sync alone`() {
        val controller = Robolectric.buildService(SyncService::class.java).create()
        val service = controller.get()
        val end = CompletableDeferred<Unit>()
        var runs = 0
        var finished = 0
        service.work = { runs++; end.await(); finished++ }

        controller.startCommand(0, 1)
        controller.startCommand(0, 2)
        idle()
        assertEquals(1, runs)
        assertFalse(shadowOf(service).isStoppedBySelf, "the second start stopped the service under the sync")

        end.complete(Unit)
        idle()
        assertEquals(1, finished)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `a start after the sync ended runs another`() {
        val controller = Robolectric.buildService(SyncService::class.java).create()
        var runs = 0
        controller.get().work = { runs++ }
        controller.startCommand(0, 1)
        idle()
        controller.startCommand(0, 2)
        idle()
        assertEquals(2, runs)
    }
}
