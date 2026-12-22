package app.strap.sync

import app.strap.Http
import app.strap.Phone
import app.strap.PhoneTest
import app.strap.at
import app.strap.night
import app.strap.pairing.ServerLink
import app.strap.sync
import org.json.JSONObject
import org.junit.Test
import strap.protocol.model.DailyTotals
import strap.protocol.model.Metric
import strap.protocol.model.Sample
import strap.protocol.model.SleepSession
import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The upload against a real HTTP server, with syncs that store new rows while one is on. */
class PushClientTest : PhoneTest() {
    private val t0 = at("2026-09-10", "08:00")

    private fun reading(at: Instant, steps: Long) = sync(at, totals = DailyTotals(steps, steps, 10, at))

    private fun Phone.waiting(table: String) = store.unpushedCounts().getValue(table)

    private fun Phone.push(h: Http) = PushClient(store, zones) {}.push(ServerLink(h.url, "x"))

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
