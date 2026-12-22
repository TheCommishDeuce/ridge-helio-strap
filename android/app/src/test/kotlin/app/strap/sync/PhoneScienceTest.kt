package app.strap.sync

import app.strap.FakeServer
import app.strap.Phone
import app.strap.PhoneTest
import app.strap.ZONE
import app.strap.at
import app.strap.day
import app.strap.dayOfSamples
import app.strap.sync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Test
import strap.science.Derived
import strap.science.Profile
import strap.science.Zones
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PhoneScienceTest : PhoneTest() {
    private val zones = Zones(ZONE)

    /** The strap's data for [days], each day synced the evening it was recorded. */
    private fun Phone.synced(vararg days: String) = days.forEach { d -> store.save(sync(at(d, "22:00"), samples = dayOfSamples(d)), 70) }

    /** A row no derive pass writes: it survives exactly when its day is not worked out again. */
    private fun Phone.mark(vararg days: String) = days.forEach { store.derived.put(Derived(day(it), "test_mark", 1.0)) }

    private fun Phone.marked(d: String) = store.derived.get(day(d), "test_mark") != null

    @Test
    fun `without a server the era starts with the first data`() {
        val phone = Phone(null)
        assertNull(phone.science.era(zones))
        phone.synced("2026-09-03", "2026-09-04")
        phone.store.restoreSamples(listOf(Triple("hr", at("2026-09-01").toEpochMilli(), 60.0)))
        assertEquals(day("2026-09-01"), phone.science.era(zones))
    }

    @Test
    fun `beside a server the era starts two days after the first sync, until the history is copied`() {
        val phone = Phone(FakeServer())
        phone.store.restoreSamples(listOf(Triple("hr", at("2026-08-01").toEpochMilli(), 60.0))) // the old app's, pushed by the server's import
        phone.synced("2026-09-03", "2026-09-04")
        assertEquals(day("2026-09-05"), phone.science.era(zones))
        phone.store.setMetaValue(Restore.BACKFILLED, "1")
        assertEquals(day("2026-08-01"), phone.science.era(zones))
    }

    @Test
    fun `a restored phone works out its whole history`() {
        val phone = Phone(FakeServer())
        phone.store.restoreSamples(listOf(Triple("hr", at("2026-08-01").toEpochMilli(), 60.0)))
        phone.synced("2026-09-03")
        phone.store.setMetaValue(Restore.RESTORED, "1")
        assertEquals(day("2026-08-01"), phone.science.era(zones))
    }

    @Test
    fun `a sync that brings only known workouts again works out no earlier day`() = runTest {
        val phone = Phone(null)
        val run = strap.protocol.model.Workout(at("2026-09-02", "18:00"), 1, 1800, 300, 140, 160, 110)
        phone.synced("2026-09-01", "2026-09-02", "2026-09-03", "2026-09-04")
        phone.store.save(sync(at("2026-09-04", "22:05"), workouts = listOf(run)), 70)
        assertNull(phone.science.catchUp())
        val told = mutableListOf<LocalDate?>()
        phone.science.onDerived = { told += it }
        phone.mark("2026-09-02", "2026-09-03", "2026-09-04")

        phone.store.save(sync(at("2026-09-04", "23:00"), samples = listOf(strap.protocol.model.Sample(at("2026-09-04", "22:30"), strap.protocol.model.Metric.HR, 61.0)),
            workouts = listOf(run)), 70)
        assertNull(phone.science.catchUp())
        assertEquals(listOf<LocalDate?>(day("2026-09-04")), told, "Health Connect is told how far back to write")
        assertTrue(phone.marked("2026-09-02") && phone.marked("2026-09-03"))
        assertTrue(!phone.marked("2026-09-04"))
    }

    @Test
    fun `an update works out the days from the earliest one touched`() = runTest {
        val phone = Phone(null)
        phone.synced("2026-09-01", "2026-09-02", "2026-09-03", "2026-09-04")
        assertNull(phone.science.update(null))
        assertEquals(day("2026-09-04"), phone.store.derivedThrough())
        assertNotNull(phone.store.derived.get(day("2026-09-01"), "steps_total"))
        val version = phone.science.version.value

        phone.mark("2026-09-01", "2026-09-02", "2026-09-03", "2026-09-04")
        phone.synced("2026-09-05")
        assertNull(phone.science.update(at("2026-09-03", "08:00")))
        assertTrue(phone.marked("2026-09-01") && phone.marked("2026-09-02"))
        assertTrue(!phone.marked("2026-09-03") && !phone.marked("2026-09-04"))
        assertEquals(day("2026-09-05"), phone.store.derivedThrough())
        assertEquals(version + 1, phone.science.version.value)
    }

    @Test
    fun `a changed profile or weight works out the whole era again`() = runTest {
        val phone = Phone(null)
        phone.synced("2026-09-01", "2026-09-02", "2026-09-03")
        phone.science.update(null)

        phone.mark("2026-09-01", "2026-09-02")
        phone.owner.setProfile(Profile(180f, "m", LocalDate.parse("1990-01-01"), 1))
        phone.science.update(at("2026-09-03"))
        assertTrue(!phone.marked("2026-09-01") && !phone.marked("2026-09-02"))

        phone.mark("2026-09-01")
        phone.science.update(at("2026-09-03"))
        assertTrue(phone.marked("2026-09-01"), "nothing changed: only the touched day")

        phone.owner.add("weight", 75.0, null, at("2026-09-02"))
        phone.science.update(at("2026-09-03"))
        assertTrue(!phone.marked("2026-09-01"))
    }

    @Test
    fun `an update says why it cannot run yet`() = runTest {
        val server = FakeServer().apply { down = true }
        val phone = Phone(server)
        assertEquals("the owner's data is not copied yet: Could not reach the server.", phone.science.update(null))
        server.down = false
        assertEquals("no data yet", phone.science.update(null))
    }

    @Test
    fun `a sync's data is caught up from where it starts, and nothing new derives nothing`() = runTest {
        val phone = Phone(null)
        phone.synced("2026-09-01", "2026-09-02", "2026-09-03")
        assertNull(phone.science.update(null))
        assertNull(phone.store.underivedFrom())

        phone.mark("2026-09-01", "2026-09-02", "2026-09-03")
        assertNull(phone.science.catchUp())
        assertTrue(phone.marked("2026-09-01") && phone.marked("2026-09-03"), "nothing new: nothing derived")

        phone.store.save(sync(at("2026-09-04", "09:00"), samples = dayOfSamples("2026-09-03").takeLast(10).map { it.copy(value = it.value + 1) }), 70)
        assertEquals(at("2026-09-03", "23:10"), phone.store.underivedFrom())
        assertNull(phone.science.catchUp())
        assertTrue(phone.marked("2026-09-02") && !phone.marked("2026-09-03"))
        assertNull(phone.store.underivedFrom())
    }

    @Test
    fun `a derive the process never got to runs on first use`() = runTest {
        val phone = Phone(null)
        phone.synced("2026-09-01", "2026-09-02")
        phone.science.update(null)
        phone.mark("2026-09-01", "2026-09-02")
        phone.synced("2026-09-03") // stored, then the app was killed before it derived

        val restarted = PhoneScience(phone.store, { null }, phone.owner)
        restarted.at(day("2026-09-03"))
        assertTrue(phone.marked("2026-09-02"))
        assertNotNull(phone.store.derived.get(day("2026-09-03"), "steps_total"))
    }

    @Test
    fun `the screens read the recent window, or one loaded for an older day`() = runTest {
        val phone = Phone(null)
        phone.synced("2026-06-01", "2026-09-01")
        phone.science.update(at("2026-09-01")) // the first derive works out the whole era
        phone.science.update(at("2026-09-01", "13:00"))
        val today = java.time.LocalDate.now(java.time.ZoneId.of(ZONE))
        val recent = phone.science.at(today)
        assertTrue(recent.data.samples("hr", at("2026-06-01", "00:00"), at("2026-06-02", "00:00")).isEmpty(), "June is outside today's window")
        val june = phone.science.at(day("2026-06-01"))
        assertEquals(144, june.data.samples("hr", at("2026-06-01", "00:00"), at("2026-06-02", "00:00")).size)
        assertTrue(phone.science.at(day("2026-06-01")) === june, "kept for the next read of that day")
        val range = phone.science.over(day("2026-06-01"), day("2026-06-01"))
        assertEquals(144, range.data.samples("hr", at("2026-06-01", "00:00"), at("2026-06-02", "00:00")).size)
    }

    /** A phone with data every tenth day of the last 120, worked out, then once more for today as a sync does. */
    private suspend fun lived(): Pair<Phone, LocalDate> {
        val phone = Phone(null)
        val today = LocalDate.now(java.time.ZoneId.of(ZONE))
        phone.synced(*(12L downTo 0L).map { today.minusDays(it * 10).toString() }.toTypedArray())
        phone.science.update(null)
        phone.science.update(at(today.toString(), "00:30"))
        return phone to today
    }

    @Test
    fun `the last week and the evening before it need no window of their own`() = runTest {
        val (phone, today) = lived()
        val recent = phone.science.at(today)
        for (d in 1L..7L) assertSame(recent, phone.science.at(today.minusDays(d)), "$d days back")
        assertSame(recent, phone.science.over(today.minusDays(6), today))
    }

    @Test
    fun `every read around an older day shares one window, asked for together or not`() = runBlocking {
        val (phone, today) = lived()
        val day = today.minusDays(40)
        val reads: List<suspend () -> strap.science.Science> = listOf(
            { phone.science.over(day, day) }, { phone.science.at(day) }, { phone.science.at(day.minusDays(1)) },
            { phone.science.over(day.minusDays(6), day) }, { phone.science.at(day.plusDays(3)) },
        )
        val got = withContext(Dispatchers.Default) { reads.map { async { it() } }.awaitAll() }
        got.forEachIndexed { i, s -> assertSame(got[0], s, "read $i loaded its own") }
        assertEquals(144, got[0].data.samples("hr", at(day.toString(), "00:00"), at(day.plusDays(1).toString(), "00:00")).size)
    }

    @Test
    fun `an older window outlives a derive that did not reach it, not one that did`() = runTest {
        val (phone, today) = lived()
        val day = today.minusDays(60)
        val before = phone.science.at(day)
        phone.synced(today.toString())
        assertNull(phone.science.update(at(today.toString(), "00:30")))
        assertSame(before, phone.science.at(day))
        // Data for a day inside the window, read through a day the derive's own window starts too late for.
        val late = day.plusDays(5)
        phone.store.save(sync(at(late.toString(), "22:00"), samples = dayOfSamples(late.toString(), 5)), 70)
        assertNull(phone.science.catchUp())
        val after = phone.science.at(late.minusDays(1))
        assertNotSame(before, after)
        assertEquals(288, after.data.samples("hr", at(late.toString(), "00:00"), at(late.plusDays(1).toString(), "00:00")).size)
    }

    @Test
    fun `the workout list is the workouts without the samples`() = runTest {
        val (phone, today) = lived()
        val day = today.minusDays(50)
        fun t(time: String) = at(day.toString(), time)
        phone.store.save(sync(t("22:00"), workouts = listOf("08:00" to 1, "12:00" to 9, "18:00" to 52).map { (time, sport) ->
            strap.protocol.model.Workout(t(time), sport, 3000, 300, 120, 150, 90)
        }), 70)
        phone.owner.setProfile(Profile(180f, "m", day("1990-05-01"), 2))
        val vault = app.strap.pairing.KeyVault(phone.context)
        val api = app.strap.api.LocalReader(phone.science, phone.store, phone.owner, app.strap.integrations.OpenGymSync(phone.store, vault), app.strap.integrations.Dawarich(vault))
        phone.owner.hideWorkout(api.workouts(day, day).single { it.start == t("08:00") })
        phone.owner.editWorkout(api.workouts(day, day).single { it.start == t("12:00") }, 9, t("12:10"), t("12:40"))
        phone.owner.addSession(52, t("20:00"), t("21:00"))
        phone.science.catchUp()
        val full = api.workouts(day, day)
        val list = api.workoutList(day, day)
        assertEquals(listOf(t("20:00"), t("18:00"), t("12:10")), list.map { it.start })
        assertEquals(full.map { Triple(it.start, it.sport, it.durationS) }, list.map { Triple(it.start, it.sport, it.durationS) })
        assertTrue(api.workoutList(day.plusDays(1), today).isEmpty())
    }
}
