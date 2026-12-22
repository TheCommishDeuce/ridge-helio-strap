package app.strap.integrations

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.response.InsertRecordsResponse
import app.strap.Phone
import app.strap.PhoneTest
import app.strap.ZONE
import app.strap.at
import app.strap.dayOfSamples
import app.strap.sync
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.lang.reflect.Proxy
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Which days are written, against a Health Connect that only notes what it is given. */
class HealthConnectTest : PhoneTest() {
    private val days = listOf("2026-09-01", "2026-09-02", "2026-09-03", "2026-09-04", "2026-09-05")
    private val now = at("2026-09-05", "22:00")
    private val phone = Phone(null).apply {
        days.forEach { d -> store.save(sync(at(d, "22:00"), samples = dayOfSamples(d)), 70) }
        runBlocking { assertNull(science.update(null)) }
    }

    /** The days each write held, one list per export; [during] runs at every write. */
    private val written = mutableListOf<MutableList<String>>()
    private var during: (String) -> Unit = {}

    private val health = HealthConnect(phone.context, phone.store, phone.science, phone.owner).apply {
        connect = { client }
        enable(LocalDate.parse("2026-09-05"))
    }

    private val client: HealthConnectClient by lazy {
        val permissions = fake<PermissionController> { name, _ -> check(name == "getGrantedPermissions"); health.permissions }
        fake<HealthConnectClient> { name, args ->
            when (name) {
                "getPermissionController" -> permissions
                "insertRecords" -> {
                    @Suppress("UNCHECKED_CAST") val records = args[0] as List<Record>
                    // The steps' id carries the day they belong to.
                    val day = records.firstNotNullOf { r -> Regex("""\d{4}-\d{2}-\d{2}""").find(r.metadata.clientRecordId!!)?.value }
                    during(day)
                    written.last() += day
                    InsertRecordsResponse(records.map { it.metadata.clientRecordId!! })
                }
                "deleteRecords" -> Unit
                else -> error(name)
            }
        }
    }

    private inline fun <reified T> fake(crossinline answer: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, args -> answer(m.name, args.orEmpty()) } as T

    /** One export: its failure and the days it wrote. */
    private fun export(): Pair<String?, List<String>> = runBlocking {
        written += mutableListOf<String>()
        health.export(now) to written.last()
    }

    @Test
    fun `an older day that changes while an export runs is written by the next one`() {
        export()
        health.touched(LocalDate.parse("2026-09-04"))
        during = { day -> if (day == "2026-09-05") health.touched(LocalDate.parse("2026-09-02")) }
        assertEquals(null to listOf("2026-09-04", "2026-09-05"), export())
        during = {}
        assertEquals(null to listOf("2026-09-02", "2026-09-03", "2026-09-04", "2026-09-05"), export())
        assertEquals(null to listOf("2026-09-05"), export(), "nothing owed: only today")
    }

    @Test
    fun `a day that changes again after this export wrote it is written once more`() {
        export()
        health.touched(LocalDate.parse("2026-09-03"))
        during = { day -> if (day == "2026-09-04") health.touched(LocalDate.parse("2026-09-03")) }
        export()
        during = {}
        assertEquals(listOf("2026-09-03", "2026-09-04", "2026-09-05"), export().second)
    }

    @Test
    fun `an export that failed leaves its days owed`() {
        export()
        health.touched(LocalDate.parse("2026-09-03"))
        during = { throw IllegalStateException("Health Connect is updating") }
        assertEquals("Health Connect is updating" to emptyList(), export())
        during = {}
        health.touched(LocalDate.parse("2026-09-05"))
        assertEquals(null to listOf("2026-09-03", "2026-09-04", "2026-09-05"), export())
    }

    @Test
    fun `turning it off forgets what was owed`() {
        export()
        health.touched(LocalDate.parse("2026-09-02"))
        health.disable()
        assertNull(health.status())
        assertEquals(null to emptyList(), export())
    }

    init {
        check(ZoneId.systemDefault().id == ZONE)
        assertNotNull(phone.owner.zones())
    }
}
