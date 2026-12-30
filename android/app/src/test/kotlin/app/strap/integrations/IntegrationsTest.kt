package app.strap.integrations

import app.strap.Http
import app.strap.Phone
import app.strap.PhoneTest
import app.strap.api.ApiException
import app.strap.at
import app.strap.pairing.DawarichLink
import app.strap.pairing.OpenGymLink
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** openGym and Dawarich as spec/03 records them. The fixtures are made up, in the shapes the live servers sent. */
class IntegrationsTest : PhoneTest() {
    private val openGymState = """
        {"rev": 12, "state": {"unit": "kg", "_rev": 12, "active": null, "deleted": {"routines": []},
          "customEx": [{"id": "c1", "name": "Sled push"}],
          "workouts": [
            {"id": "w-new", "d": "2026-10-05", "start": 1791190800000, "end": 1791193800000, "name": "Push Day", "routineId": "r1",
             "vol": 4200, "bw": 80, "prs": ["0025"],
             "entries": [
               {"id": "0025", "rid": null, "planned": null, "target": null, "topW": 80, "sets": [
                 {"w": 40, "r": 10, "done": true, "warmup": true, "phase": "warmup", "at": 1791190920000},
                 {"w": 80, "r": 6, "done": true, "at": 1791191100000},
                 {"w": 80, "r": 5, "done": false}
               ]},
               {"id": "c1", "sets": [{"min": 12, "speed": 6.5, "done": true, "at": 1791193500000}]}
             ]},
            {"id": "w-old", "d": "2026-07-21", "start": 1784620800000, "end": 1784624400000, "name": "Pull Day",
             "entries": [{"id": "0027", "sets": [{"w": 60, "r": 8, "done": true, "rir": 2}]}]},
            {"id": "broken", "start": "not a time"},
            {"id": "backwards", "start": 1784624400000, "end": 1784620800000, "entries": []}
          ]}}
    """.trimIndent()

    private val dawarichTracks = """
        {"type": "FeatureCollection", "features": [
          {"type": "Feature", "geometry": {"type": "LineString", "coordinates": [[13.40, 52.52], [13.41, 52.53], [13.42, 52.52]]},
           "properties": {"id": 7, "start_at": "2026-10-05T14:01:55+02:00", "end_at": "2026-10-05T14:52:26+02:00", "distance": 5057,
             "duration": 3031, "avg_speed": 6.01, "dominant_mode": "cycling", "dominant_mode_emoji": "🚴",
             "mode_timeline": [{"start_time": 1791201715, "end_time": 1791202440, "emoji": "🚴"}], "color": "#6366F1", "revision": 3}},
          {"type": "Feature", "geometry": {"type": "LineString", "coordinates": [[13.40, 52.52], [200, 52.52]]},
           "properties": {"id": 8, "start_at": "2026-10-05T18:00:00+02:00", "end_at": "2026-10-05T18:30:00+02:00", "distance": 2100,
             "duration": 1800, "dominant_mode": "walking"}},
          {"type": "Feature", "geometry": {"type": "LineString", "coordinates": []},
           "properties": {"id": 9, "start_at": "2026-10-05T19:00:00+02:00", "end_at": "2026-10-05T19:20:00+02:00", "dominant_mode": "driving"}},
          {"type": "Feature", "properties": {"id": 10, "start_at": "yesterday"}}
        ]}
    """.trimIndent()

    @Test
    fun `openGym workouts parse with set times, warm-ups and timed sets, and broken ones are skipped`() {
        val (sessions, custom) = OpenGymFormat.parse(JSONObject(openGymState))
        assertEquals(listOf("w-new", "w-old"), sessions.map { it.id })
        assertEquals(mapOf("c1" to "Sled push"), custom)
        val g = sessions[0]
        assertEquals(Instant.ofEpochMilli(1791190800000), g.start)
        assertEquals("kg" to 4200.0, g.unit to g.volume)
        assertTrue(g.timed)
        val bench = g.entries[0]
        assertEquals("0025", bench.exercise)
        assertTrue(bench.sets[0].warmup)
        assertEquals(80.0 to 6, bench.sets[1].weight to bench.sets[1].reps)
        assertFalse(bench.sets[2].done)
        assertNull(bench.sets[2].at)
        assertEquals(Instant.ofEpochMilli(1791190920000) to Instant.ofEpochMilli(1791191100000), bench.span)
        val sled = g.entries[1].sets.single()
        assertEquals(12.0 to 6.5, sled.minutes to sled.speed)
        assertNull(sled.weight)
        // An older openGym recorded no set times: the session is shown whole.
        assertFalse(sessions[1].timed)
        assertEquals(2.0, sessions[1].entries[0].sets[0].rir)
    }

    @Test
    fun `the store keeps a replaced copy, so edits and deletions in openGym follow`() {
        val store = Phone().store
        val (sessions, _) = OpenGymFormat.parse(JSONObject(openGymState))
        store.replaceGym(sessions)
        val back = store.gymSession("w-new")!!
        assertEquals(sessions[0], back) // entries survive the round trip through the phone's JSON
        assertEquals(listOf("w-new"), store.gymSessions(at("2026-10-05", "00:00"), at("2026-10-06", "00:00")).map { it.id })

        store.replaceGym(sessions.drop(1)) // deleted in openGym
        assertNull(store.gymSession("w-new"))
        assertEquals(listOf("w-old"), store.gymSessions(Instant.EPOCH, Instant.now()).map { it.id })
        store.clearGym()
        assertTrue(store.gymSessions(Instant.EPOCH, Instant.now()).isEmpty())
    }

    @Test
    fun `strength minutes are the openGym sessions without their cardio, plus the strap's own outside them`() {
        val sessions = OpenGymFormat.parse(JSONObject(openGymState)).first
        assertEquals(38.0, sessions[0].strengthMin, 1e-9) // 50 minutes, 12 of them on the sled
        assertEquals(60.0, sessions[1].strengthMin, 1e-9)
        fun gym(id: String, start: Instant, vararg sets: GymSet) = GymSession(id, start, start.plusSeconds(1800), null, "kg", null, listOf(GymEntry("x", sets.toList())))
        fun set(reps: Int?, done: Boolean, minutes: Double? = null) = GymSet(null, reps, done, false, null, minutes, null, null, null)
        assertEquals(0.0, gym("cardio", Instant.EPOCH, set(null, true, 25.0)).strengthMin)
        assertEquals(0.0, gym("unticked", Instant.EPOCH, set(8, false)).strengthMin)

        val start = sessions[0].start
        fun strap(at: Instant, sport: Int, minutes: Int) = strap.science.Workout(at, sport, minutes * 60)
        val counted = Covering.strength(
            listOf(
                strap(start.plusSeconds(300), 52, 40), // the strap's piece of the session: counted once
                strap(start.plusSeconds(7200), 50, 15), // core, later that day
                strap(start.plusSeconds(86_400), 1, 30), // a run is no strength
                strap(start.plusSeconds(2 * 86_400), 52, 20),
            ),
            sessions,
        )
        assertEquals(listOf(null, null, "w-new", "w-old"), counted.map { it.gym?.id }) // newest first
        val byDay = Covering.byDay(counted, java.time.ZoneId.of("Europe/Berlin"))
        val day = java.time.LocalDate.of(2026, 10, 5)
        assertEquals(mapOf(day to 53.0, day.plusDays(2) to 20.0, java.time.LocalDate.of(2026, 7, 21) to 60.0), byDay)
    }

    @Test
    fun `Dawarich tracks parse with their own distance, and bad points and features are dropped`() {
        val tracks = DawarichFormat.tracks(JSONObject(dawarichTracks))
        assertEquals(listOf(7L, 8L, 9L), tracks.map { it.id })
        val ride = tracks[0]
        assertEquals("cycling" to 5057, ride.mode to ride.distanceM)
        assertEquals(Instant.parse("2026-10-05T12:01:55Z"), ride.start)
        assertEquals(3031, ride.durationS)
        assertEquals(LatLon(52.53, 13.41), ride.path[1]) // GeoJSON is [lon, lat]
        assertEquals(1, tracks[1].path.size) // a longitude of 200 is no place
        assertEquals(setOf("cycling", "walking"), tracks.map { it.mode }.filter { it in DawarichFormat.SHOWN }.toSet()) // driving is left
    }

    /** Made-up fixes two minutes apart from 10:00, each step [metres] long; 0.001° of latitude is 111.2 m. */
    private fun fixesOf(vararg metres: Double): List<Fix> {
        val t0 = Instant.parse("2026-10-05T10:00:00Z")
        var lat = 52.30
        val points = org.json.JSONArray()
        points.put(JSONObject().put("latitude", "$lat").put("longitude", "4.90").put("timestamp", t0.epochSecond).put("ssid", "kept out"))
        metres.forEachIndexed { i, m ->
            lat += m / 111_195.0
            points.put(JSONObject().put("latitude", "$lat").put("longitude", "4.90").put("timestamp", t0.epochSecond + 120L * (i + 1)))
        }
        points.put(JSONObject().put("latitude", null as String?).put("longitude", "4.90").put("timestamp", t0.epochSecond + 9999)) // no position: dropped
        return DawarichFormat.fixes(points)
    }

    private fun minute(m: Long) = Instant.parse("2026-10-05T10:00:00Z").plusSeconds(60 * m)

    @Test
    fun `the strap decides how a track was moved - steps walk or run, a recorded workout rides, the rest was carried`() {
        // 4 km/h, then 30 km/h for two steps, then 4 km/h: a walk with a tram in it, as Dawarich's "ride".
        val fixes = fixesOf(133.0, 133.0, 1000.0, 1000.0, 133.0)
        assertEquals(6, fixes.size)
        val walking = (0L..3L).associate { minute(it) to 100.0 } + (8L..10L).associate { minute(it) to 95.0 } // no steps on the tram
        val tram = DawarichFormat.split(fixes, walking, workouts = emptyList())!!
        assertEquals(listOf(Moved.WALKED, Moved.CARRIED, Moved.WALKED), tram.legs.map { it.moved })
        assertEquals(minute(4) to minute(8), tram.carried.single().let { it.start to it.end })
        assertEquals(399.0, tram.ownM.toDouble(), 2.0)
        assertEquals(0, tram.rodeM)
        assertEquals(360, tram.ownS)
        assertEquals(Moved.WALKED, tram.moved)
        tram.legs.zipWithNext().forEach { (a, b) -> assertEquals(a.path.last(), b.path.first()) } // the legs join

        // The same fast stretch inside a workout the strap recorded was riding.
        val ride = DawarichFormat.split(fixes, walking, workouts = listOf(minute(3) to minute(9)))!!
        assertEquals(listOf(Moved.WALKED, Moved.RODE, Moved.WALKED), ride.legs.map { it.moved })
        assertEquals(2000.0, ride.rodeM.toDouble(), 2.0)
        assertEquals(Moved.RODE, ride.moved)

        // Walking-level steps win over a fast step (a GPS jump), and with no steps at all speed decides.
        assertEquals(listOf(Moved.WALKED), DawarichFormat.split(fixes, (0L..10L).associate { minute(it) to 100.0 }, emptyList())!!.legs.map { it.moved })
        assertEquals(listOf(Moved.WALKED, Moved.CARRIED, Moved.WALKED), DawarichFormat.split(fixes, emptyMap(), emptyList())!!.legs.map { it.moved })
        assertNull(DawarichFormat.split(fixes.take(1), walking, emptyList()))

        // A run: 2.5 km in 2 min steps is 12 km/h at 165 steps a minute, between walking at 100 and 4 km/h.
        val run = fixesOf(133.0, 400.0, 400.0, 400.0, 133.0)
        val cadence = (0L..1L).associate { minute(it) to 100.0 } + (2L..7L).associate { minute(it) to 165.0 } + (8L..10L).associate { minute(it) to 100.0 }
        val ran = DawarichFormat.split(run, cadence, emptyList())!!
        assertEquals(listOf(Moved.WALKED, Moved.RAN, Moved.WALKED), ran.legs.map { it.moved })
        assertEquals(1200.0, ran.ranM.toDouble(), 2.0)
        assertEquals(Moved.RAN, ran.moved)
        // Brisk walking at a running cadence but walking speed stays a walk.
        assertEquals(listOf(Moved.WALKED), DawarichFormat.split(fixesOf(133.0, 133.0), (0L..4L).associate { minute(it) to 125.0 }, emptyList())!!.legs.map { it.moved })
        // A run inside a workout the strap recorded is still a run: steps come before workouts.
        assertEquals(Moved.RAN, DawarichFormat.split(run, cadence, listOf(minute(0) to minute(12)))!!.moved)

        // A tram standing at a stop between two fast steps, no steps on the strap: one carried leg, not two.
        val stop = fixesOf(133.0, 1000.0, 20.0, 1000.0, 133.0)
        val stepsAround = (0L..1L).associate { minute(it) to 100.0 } + (8L..10L).associate { minute(it) to 100.0 }
        assertEquals(listOf(Moved.WALKED, Moved.CARRIED, Moved.WALKED), DawarichFormat.split(stop, stepsAround, emptyList())!!.legs.map { it.moved })
        assertEquals(111_195.0, DawarichFormat.metres(LatLon(0.0, 0.0), LatLon(1.0, 0.0)), 1.0)
    }

    @Test
    fun `heart rate tells a ride from being carried, whatever the strap recorded as a workout`() {
        // 4 km/h, 15 km/h for three steps, 4 km/h; zone 2 starts at 113.
        val fixes = fixesOf(133.0, 500.0, 500.0, 500.0, 133.0)
        val steps = (0L..1L).associate { minute(it) to 100.0 } + (8L..9L).associate { minute(it) to 100.0 }
        fun beats(fast: Double) = (0L..9L).associate { minute(it) to if (it in 2L..7L) fast else 100.0 }
        val wholeTrack = listOf(minute(0) to minute(10))

        // Heart rate up through the fast stretch: a ride, though the strap recorded no workout (13 Nov).
        val ride = DawarichFormat.split(fixes, steps, emptyList(), beats(120.0), 113.0)!!
        assertEquals(listOf(Moved.WALKED, Moved.RODE, Moved.WALKED), ride.legs.map { it.moved })
        assertEquals(1500.0, ride.rodeM.toDouble(), 2.0)
        assertEquals(Moved.RODE, ride.moved)
        // The stretch is decided as one: a first minute still climbing does not cut it.
        val climbing = beats(120.0) + (minute(2) to 100.0) + (minute(3) to 108.0)
        assertEquals(listOf(Moved.WALKED, Moved.RODE, Moved.WALKED), DawarichFormat.split(fixes, steps, emptyList(), climbing, 113.0)!!.legs.map { it.moved })

        // Heart rate down: carried, though a workout of the strap's covers it (the metro of 1 Nov).
        val tram = DawarichFormat.split(fixes, steps, wholeTrack, beats(95.0), 113.0)!!
        assertEquals(listOf(Moved.WALKED, Moved.CARRIED, Moved.WALKED), tram.legs.map { it.moved })
        assertEquals(0, tram.rodeM)
        // A few steps in a fast step (getting off mid-step) do not make it a walk (8 Nov).
        val gotOff = steps + (minute(6) to 60.0) + (minute(7) to 60.0)
        assertEquals(266.0, DawarichFormat.split(fixes, gotOff, emptyList(), beats(95.0), 113.0)!!.walkedM.toDouble(), 2.0)
        // Faster than anyone pedals: carried whatever the heart does.
        val metro = fixesOf(133.0, 500.0, 1300.0, 500.0, 133.0)
        assertEquals(listOf(Moved.WALKED, Moved.CARRIED, Moved.WALKED), DawarichFormat.split(metro, steps, wholeTrack, beats(130.0), 113.0)!!.legs.map { it.moved })
        // At walking speed a zone-2 heart rate changes nothing: a brisk walk is a walk.
        assertEquals(listOf(Moved.WALKED), DawarichFormat.split(fixesOf(133.0, 250.0, 133.0), (0L..5L).associate { minute(it) to 110.0 }, emptyList(), (0L..5L).associate { minute(it) to 125.0 }, 113.0)!!.legs.map { it.moved })
        // No heart rate over the stretch, or no profile to place zone 2: the strap's workouts decide, as before.
        assertEquals(Moved.RODE, DawarichFormat.split(fixes, steps, wholeTrack, emptyMap(), 113.0)!!.moved)
        assertEquals(Moved.RODE, DawarichFormat.split(fixes, steps, wholeTrack, beats(95.0), null)!!.moved)

        // Standing still is not time moving: a 2-minute stop of 20 m inside a walk.
        val stopped = DawarichFormat.split(fixesOf(133.0, 20.0, 133.0), (0L..5L).associate { minute(it) to 60.0 }, emptyList())!!
        assertEquals(240, stopped.ownS)
        assertEquals(286.0, stopped.walkedM.toDouble(), 2.0)
    }

    @Test
    fun `tracks a few minutes apart are one outing, and the pause between them is a step like any other`() {
        fun piece(id: Long, from: Long, to: Long, mode: String, m: Int?, fixes: List<Fix>) =
            Track(id, minute(from), minute(to), mode, m, fixes.map { it.pos }, fixes)
        val all = fixesOf(133.0, 133.0, 20.0, 500.0, 500.0) // fixes at minutes 0, 2, 4, 6, 8, 10
        val a = piece(7, 0, 4, "walking", 266, all.subList(0, 3))
        val b = piece(8, 6, 10, "running", 1000, all.subList(3, 6)) // 2 minutes after a
        val later = piece(9, 20, 30, "walking", 400, emptyList()) // 10 minutes after b: its own outing

        val joined = DawarichFormat.join(listOf(a, b, later))
        assertEquals(listOf(7L, 9L), joined.map { it.id })
        val one = joined[0]
        assertEquals(minute(0) to minute(10), one.start to one.end)
        assertEquals(1266, one.distanceM)
        assertEquals("running", one.mode)
        assertEquals(all, one.fixes)
        assertEquals(6, one.path.size)
        // Cut as one: the 20 m pause is walked but no time moving, and the heart rate makes the rest a ride.
        val cut = DawarichFormat.split(one.fixes, (0L..3L).associate { minute(it) to 100.0 }, emptyList(), (0L..9L).associate { minute(it) to 125.0 }, 113.0)!!
        assertEquals(listOf(Moved.WALKED, Moved.RODE), cut.legs.map { it.moved })
        assertEquals(Moved.RODE, cut.moved)
        assertEquals(480, cut.ownS)

        // A piece whose fixes could not be read leaves the whole uncut, with Dawarich's own figures.
        val blind = DawarichFormat.join(listOf(a, b.copy(fixes = emptyList()))).single()
        assertEquals(emptyList<Fix>(), blind.fixes)
        assertEquals(1266, blind.distanceM)
        assertEquals(listOf(a), DawarichFormat.join(listOf(a)))
    }

    @Test
    fun `links take https only and never print their secret`() {
        val token = "a".repeat(40)
        val gym = OpenGymLink.parse("gym.example.com/", token)!!
        assertEquals("https://gym.example.com", gym.baseUrl)
        assertFalse(token in gym.toString())
        assertNull(OpenGymLink.parse("http://gym.example.com", token))
        assertNull(OpenGymLink.parse("https://gym.example.com", "short"))
        assertNull(OpenGymLink.parse("https://gym.example.com", "has a space in it, so no"))
        val tracks = DawarichLink.parse("https://dawarich.example.com/sub", "k".repeat(64))!!
        assertEquals("https://dawarich.example.com/sub", tracks.baseUrl)
        assertFalse("k".repeat(64) in tracks.toString())
        assertNull(DawarichLink.parse("ftp://dawarich.example.com", "k".repeat(64)))
    }

    @Test
    fun `a page in place of openGym's answer is a failed pull, not a crash`() = runBlocking {
        for (page in listOf("<html>login</html>", "{}", "")) Http { _, _ -> 200 to page }.use { h ->
            val client = OpenGymClient(OpenGymLink(h.url, "x"))
            assertTrue(runCatching { client.rev() }.exceptionOrNull() is ApiException, "rev answered with: $page")
            if (page != "{}") assertTrue(runCatching { client.data() }.exceptionOrNull() is ApiException, "data answered with: $page")
        }
    }
}
