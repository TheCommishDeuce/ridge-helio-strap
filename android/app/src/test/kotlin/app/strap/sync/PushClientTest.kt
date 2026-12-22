package app.strap.sync

import app.strap.Http
import app.strap.Phone
import app.strap.PhoneTest
import app.strap.at
import app.strap.night
import app.strap.pairing.ServerLink
import app.strap.store.LocalStore
import app.strap.sync
import org.json.JSONObject
import org.junit.Test
import strap.protocol.model.DailyTotals
import strap.protocol.model.Metric
import strap.protocol.model.Sample
import strap.protocol.model.SleepSession
import strap.protocol.model.Workout
import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The upload against a real HTTP server, with syncs that store new rows while one is on. */
class PushClientTest : PhoneTest() {
    private val t0 = at("2026-09-10", "08:00")

    private fun reading(at: Instant, steps: Long) = sync(at, totals = DailyTotals(steps, steps, 10, at))

    private fun Phone.waiting(table: String) = store.unpushedCounts().getValue(table)

    private fun Phone.push(h: Http) = PushClient(store, zones, owner) {}.push(ServerLink(h.url, "x"))

    private fun count(body: String, kind: String) = JSONObject(body).optJSONArray(kind)?.length() ?: 0

    @Test
    fun `more records than the server takes at once go in pieces`() {
        val phone = Phone()
        repeat(401) { phone.store.save(reading(t0.plusSeconds(it * 60L), 100L + it), 80) }
        val sizes = mutableListOf<Int>()
        Http { _, body ->
            count(body, "daily_totals").let { if (it > 0) sizes += it }
            (if (count(body, "daily_totals") > 400) 422 else 200) to "{}"
        }.use { h ->
            val out = phone.push(h)
            assertNull(out.failure)
            assertEquals(401, out.records)
        }
        assertEquals(listOf(400, 1), sizes)
        assertEquals(0, phone.waiting("daily_totals"))
    }

    @Test
    fun `a reading stored during the upload is sent too`() {
        val phone = Phone()
        phone.store.save(reading(t0, 100), 80)
        val sent = mutableListOf<Long>()
        Http { _, body ->
            val totals = JSONObject(body).optJSONArray("daily_totals")
            for (i in 0 until (totals?.length() ?: 0)) sent += totals!!.getJSONObject(i).getLong("steps")
            if (sent.size == 1) phone.store.save(reading(t0.plusSeconds(600), 200), 80)
            200 to "{}"
        }.use { h -> assertNull(phone.push(h).failure) }
        assertEquals(listOf(100L, 200L), sent)
        assertEquals(0, phone.waiting("daily_totals"))
    }

    @Test
    fun `a record rewritten during its upload is sent again`() {
        val phone = Phone()
        phone.store.save(reading(t0, 100), 80)
        val sent = mutableListOf<Long>()
        Http { _, body ->
            JSONObject(body).optJSONArray("daily_totals")?.takeIf { it.length() > 0 }?.let { sent += it.getJSONObject(0).getLong("steps") }
            if (sent.size == 1) phone.store.save(reading(t0, 150), 80)
            200 to "{}"
        }.use { h -> assertNull(phone.push(h).failure) }
        assertEquals(listOf(100L, 150L), sent)
    }

    @Test
    fun `a sample changed during its upload is sent again`() {
        val phone = Phone()
        phone.store.save(sync(t0, samples = listOf(Sample(t0, Metric.HR, 60.0))), 80)
        val sent = mutableListOf<Double>()
        Http { _, body ->
            JSONObject(body).optJSONArray("samples")?.takeIf { it.length() > 0 }?.let { sent += it.getJSONObject(0).getDouble("value") }
            if (sent.size == 1) phone.store.save(sync(t0, samples = listOf(Sample(t0, Metric.HR, 75.0))), 80)
            200 to "{}"
        }.use { h -> assertNull(phone.push(h).failure) }
        assertEquals(listOf(60.0, 75.0), sent)
        assertEquals(0, phone.waiting("samples"))
    }

    @Test
    fun `a refused upload leaves its records waiting`() {
        val phone = Phone()
        phone.store.save(sync(t0, sleep = listOf(night(at("2026-09-09", "23:00"), at("2026-09-10", "07:00"))), totals = DailyTotals(5, 5, 5, t0)), 80)
        // Refused at the records, not at the timezones that go before them.
        Http { _, body -> (if ("daily_totals" in body) 500 else 200) to "{}" }.use { h -> assertNotNull(phone.push(h).failure) }
        assertEquals(1, phone.waiting("sleep_sessions"))
        assertEquals(1, phone.waiting("daily_totals"))
        Http { _, _ -> 200 to "{}" }.use { h -> assertEquals(2, phone.push(h).records) }
        assertEquals(0, phone.waiting("sleep_sessions") + phone.waiting("daily_totals"))
    }

    @Test
    fun `records of an upload the app did not live to finish are sent by the next one`() {
        val phone = Phone()
        phone.store.save(reading(t0, 100), 80)
        assertNotNull(phone.store.takeUnpushedRecords()) // and never settled
        assertEquals(1, phone.waiting("daily_totals"))
        Http { _, _ -> 200 to "{}" }.use { h -> assertEquals(1, phone.push(h).records) }
        assertEquals(0, phone.waiting("daily_totals"))
    }

    @Test
    fun `a session without stages is not sent and does not wait forever`() {
        val phone = Phone()
        phone.store.save(sync(t0, sleep = listOf(SleepSession(t0, 0, 0, 55, 80, emptyList(), 0, 0, 0, 0, false))), 80)
        assertEquals(1, phone.waiting("sleep_sessions"))
        var posts = 0
        Http { _, body -> if ("\"sleep\"" in body) posts++; 200 to "{}" }.use { h -> assertNull(phone.push(h).failure) }
        assertEquals(0, posts)
        assertEquals(0, phone.waiting("sleep_sessions"))
    }

    /** What a server got: each kind's rows, in order. */
    private class Got {
        val rows = mutableListOf<Pair<String, JSONObject>>()

        fun take(body: String) = JSONObject(body).let { b ->
            for (kind in b.keys()) b.getJSONArray(kind).let { a -> for (i in 0 until a.length()) rows += kind to a.getJSONObject(i) }
        }

        fun of(kind: String) = rows.filter { it.first == kind }.map { it.second }
    }

    /** [this] as an older version left it: everything stored counts as sent, and no full upload was heard of. */
    private fun Phone.fromBefore() = store.writableDatabase.run {
        for (t in listOf("samples", "sleep_sessions", "workouts", "daily_totals")) execSQL("UPDATE $t SET pushed = 1")
        execSQL("DELETE FROM meta WHERE key = '${LocalStore.FULL_UPLOAD}'")
    }

    @Test
    fun `a phone from before sends everything once more, once`() {
        val phone = Phone()
        phone.owner.setProfile(strap.science.Profile(180f, "m", null, 1))
        phone.store.setMetaValue("owner_profile_pushed", "1")
        phone.zones.record(ZoneId.of("Europe/Berlin"), t0)
        phone.zones.markPushed(phone.zones.unpushed())
        phone.store.save(sync(t0, samples = listOf(Sample(t0, Metric.HR, 60.0), Sample(t0, Metric.STEPS, 9.0), Sample(t0.plusSeconds(60), Metric.HR, 61.0)),
            sleep = listOf(night(at("2026-09-09", "23:00"), at("2026-09-10", "07:00"))),
            workouts = listOf(Workout(t0, 1, 3000, 300, 120, 150, 90)), totals = DailyTotals(5, 5, 5, t0)), 80)
        phone.fromBefore()
        val got = Got()
        Http { _, body -> got.take(body); 200 to "{}" }.use { h ->
            val out = phone.push(h)
            assertNull(out.failure)
            assertEquals(3 to 3, out.samples to out.records)
            assertEquals(listOf(60.0, 61.0, 9.0), got.of("samples").map { it.getDouble("value") })
            assertEquals(listOf(1, 1, 1), listOf("sleep", "workouts", "daily_totals").map { got.of(it).size })
            assertEquals("Europe/Berlin", got.of("zones").first().getString("timezone"))
            assertEquals(1, phone.owner.unpushed(), "the profile goes with the owner's own push")
            got.rows.clear()
            assertEquals(0 to 0, phone.push(h).let { it.samples to it.records })
            assertTrue(got.rows.isEmpty())
        }
    }

    @Test
    fun `the full upload goes on where it stopped, after what is new`() {
        val phone = Phone()
        phone.store.save(sync(t0, samples = (0L until 11_000L).map { Sample(t0.plusSeconds(it * 60), Metric.HR, 60.0 + it % 40) }), 80)
        phone.fromBefore()
        val got = Got()
        var pages = 0
        Http { _, body -> if ("samples" in body && ++pages == 2) 500 to "" else { got.take(body); 200 to "{}" } }.use { h ->
            assertNotNull(phone.push(h).failure)
            assertEquals(5_000, got.of("samples").size)
            // Meanwhile one it already sent and one it did not get to change, and one is new.
            val changed = listOf(Sample(t0, Metric.HR, 99.0), Sample(t0.plusSeconds(10_999 * 60L), Metric.HR, 98.0), Sample(t0, Metric.STRESS, 30.0))
            phone.store.save(sync(t0, samples = changed), 80)
            assertNull(phone.push(h).failure)
        }
        val sent = got.of("samples")
        assertEquals(setOf(99.0, 98.0, 30.0), sent.subList(5_000, 5_003).map { it.getDouble("value") }.toSet())
        val server = sent.associate { (it.getString("metric") to it.getLong("ts")) to it.getDouble("value") } // the last one written wins, as there
        assertEquals(11_001, server.size)
        assertEquals(listOf(99.0, 98.0), listOf(0L, 10_999L).map { server["hr" to t0.plusSeconds(it * 60).toEpochMilli()] })
        assertEquals(0, phone.waiting("samples"))
    }

    @Test
    fun `the full upload leaves the server's own nights alone and puts no zero where it knows nothing`() {
        val phone = Phone()
        val bed = at("2026-08-01", "23:00").toEpochMilli()
        phone.store.restoreSleep(JSONObject().put("start_ts", bed).put("end_ts", bed + 28_800_000).put("kind", "main").put("source", "zepp_cloud")
            .put("stages", org.json.JSONArray("[[$bed,${bed + 28_800_000},4]]")))
        phone.store.restoreWorkout(JSONObject().put("start_ts", bed).put("sport", 7).put("duration_s", 600).put("avg_hr", JSONObject.NULL).put("calories", 50))
        phone.fromBefore()
        val got = Got()
        Http { _, body -> got.take(body); 200 to "{}" }.use { h -> assertNull(phone.push(h).failure) }
        assertTrue(got.of("sleep").isEmpty())
        val w = got.of("workouts").single()
        assertEquals(50, w.getInt("calories"))
        assertTrue(listOf("avg_hr", "max_hr", "min_hr").none(w::has), "$w")
    }

    @Test
    fun `a phone set up on this version has no full upload`() {
        val phone = Phone()
        phone.store.restoreSamples(listOf(Triple("hr", t0.toEpochMilli(), 60.0)))
        Http { _, body -> (if ("samples" in body) 500 else 200) to "{}" }.use { h -> assertEquals(0, phone.push(h).also { assertNull(it.failure) }.samples) }
    }

    @Test
    fun `a timezone change during its upload still waits`() {
        val phone = Phone()
        phone.zones.record(ZoneId.of("Europe/Berlin"), t0)
        val before = phone.zones.unpushed()
        phone.zones.record(ZoneId.of("Asia/Tbilisi"), t0.plusSeconds(60))
        phone.zones.markPushed(before)
        assertEquals(listOf("Asia/Tbilisi"), phone.zones.unpushed().let { a -> List(a.length()) { a.getJSONObject(it).getString("timezone") } })
        assertEquals(2, phone.zones.all().size)
    }
}
