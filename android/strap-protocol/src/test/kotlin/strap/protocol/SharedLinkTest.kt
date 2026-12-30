package strap.protocol

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import strap.protocol.fetch.FetchFailure
import strap.protocol.fetch.FetchJob
import strap.protocol.fetch.FetchOutput
import strap.protocol.model.Metric
import strap.protocol.parse.FetchType
import strap.protocol.session.StrapSession
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Another app on the same phone: both get both apps' replies (spec/01 §6 "Sharing the link", public issue #7). */
class SharedLinkTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val origin = LocalDateTime.of(2026, 6, 4, 8, 0)
    private val now = origin.plusHours(2).atZone(zone).toInstant()
    private val start = origin.atZone(zone).toInstant()

    private val busy = "100105".unhex()
    private val sent = "100201".unhex()
    private val acked = "100301".unhex()
    private val keep = "0309".unhex()

    private fun job(code: Int = FetchType.HRV) = FetchJob(code, start, zone, now = { now })
    private fun reply(bytes: Int, code: Int = FetchType.HRV) = startReply(code, bytes, origin)

    /** `sec · tz · value`: HRV, resting and highest heart rate alike. */
    private fun sixByte(vararg values: Int, from: Instant = start) = values.foldIndexed(ByteArray(0)) { i, acc, v ->
        acc + ByteArray(6).also { Bytes.putU32(it, 0, from.epochSecond + i * 60); it[5] = v.toByte() }
    }

    private fun FetchJob.data(bytes: ByteArray) = onData(byteArrayOf(0) + bytes)

    /** A whole exchange as the strap would answer it, up to its end; then "nothing more" if a round follows. */
    private fun FetchJob.exchange(bytes: ByteArray): FetchOutput {
        onControl(reply(bytes.size))
        data(bytes)
        return onControl(sent)
    }

    private fun FetchJob.finish(out: FetchOutput) = assertNotNull(out.result ?: onControl(reply(0)).result)
    private fun assertAsksAgain(out: FetchOutput) {
        assertNull(out.result)
        assertNotNull(out.wait)
    }

    @Test
    fun `the other app's data is not stored, even in our type's own layout`() {
        val job = job()
        job.start()
        job.onControl(reply(12)) // the other app's resting heart rate; our own start is refused
        job.onControl(busy)
        job.data(sixByte(51, 52))
        val end = job.onControl(sent)
        assertAsksAgain(end)

        assertEquals(1, job.resume().writes.size)
        val result = job.finish(job.exchange(sixByte(40, 41)))
        assertNull(result.failure)
        assertEquals(listOf(40.0, 41.0), result.samples.map { it.value })
        assertEquals(12, result.raw.size)
    }

    @Test
    fun `replies nobody here asked for change nothing`() {
        val job = job()
        job.start()
        job.data(sixByte(99)) // the tail of the other app's round, while our start waits
        assertTrue(job.onControl(sent).writes.isEmpty())
        assertTrue(job.onControl(acked).writes.isEmpty())
        assertEquals(listOf(40.0), job.finish(job.exchange(sixByte(40))).samples.map { it.value })
    }

    @Test
    fun `a busy strap is asked again, and in the end named`() {
        val job = job()
        job.start()
        repeat(5) {
            assertAsksAgain(job.onControl(busy))
            assertEquals(0x01, job.resume().writes.single()[0].toInt())
        }
        assertEquals(FetchFailure.Busy, job.onControl(busy).result!!.failure)

        val waited = job()
        waited.start()
        waited.onControl(busy)
        assertEquals(FetchFailure.Busy, waited.fail(FetchFailure.TimedOut).result!!.failure)
    }

    /** The busy reply was the other app's and our start went through: left open, it would refuse every later one. */
    @Test
    fun `an exchange nobody takes up is closed before asking again, a used one is left alone`() {
        val open = job()
        open.start()
        open.onControl(busy)
        open.onControl(reply(12))
        assertContentEquals(keep, open.resume().writes.first())

        val theirs = job()
        theirs.start()
        theirs.onControl(busy)
        theirs.onControl(reply(12))
        theirs.data(sixByte(51, 52))
        assertEquals(1, theirs.resume().writes.size) // still sending

        val done = job()
        done.start()
        done.onControl(busy)
        done.onControl(reply(12))
        done.data(sixByte(51, 52))
        done.onControl(sent)
        done.onControl(acked)
        assertEquals(1, done.resume().writes.size)
    }

    @Test
    fun `another type's records are asked again, not read as ours`() {
        val sdnn = (0 until 4).fold(ByteArray(0)) { acc, i ->
            acc + ByteArray(9).also { Bytes.putU32(it, 0, start.epochSecond + i * 1800L); it[4] = 8; Bytes.putU32(it, 5, 4500L + i) }
        }
        assertEquals(0, sdnn.size % 6) // the size alone does not tell
        val job = job()
        job.start()
        val out = job.exchange(sdnn)
        assertNull(out.result)
        assertContentEquals(keep, out.writes.first())
        assertEquals(listOf(40.0), job.finish(job.exchange(sixByte(40))).samples.map { it.value })
    }

    @Test
    fun `what a strap keeps sending is taken, without its impossible times`() {
        val odd = sixByte(40, 41) + sixByte(42, from = now.plus(Duration.ofDays(400))) + byteArrayOf(7)
        val job = job()
        job.start()
        repeat(2) { assertNull(job.exchange(odd).result) }
        val result = job.finish(job.exchange(odd))
        assertNull(result.failure)
        assertEquals(listOf(40.0, 41.0), result.samples.map { it.value })
    }

    /** One fetch type while the other app syncs: its reply first and ours refused, then refused outright, then free. */
    private inner class Shared(private val ours: ByteArray) : FetchResponder {
        var starts = 0
        private var pending = ByteArray(0)
        private fun control(b: ByteArray) = FakeFetchStrap.Event.Control(b)

        override fun handle(write: ByteArray): List<FakeFetchStrap.Event> = when (write[0].toInt()) {
            0x01 -> when (++starts) {
                1 -> { pending = sixByte(51, 52); listOf(control(reply(12)), control(busy)) }
                2 -> listOf(control(busy))
                else -> { pending = if (starts == 3) ours else ByteArray(0); listOf(control(reply(pending.size))) }
            }
            0x02 -> listOf(FakeFetchStrap.Event.Data(byteArrayOf(0) + pending), control(sent))
            else -> listOf(control(acked))
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a session waits the other app out and fetches its own`() = runTest {
        val key = ByteArray(16) { (0xA0 + it).toByte() }
        val strap = Shared(sixByte(40, 41))
        val log = mutableListOf<String>()
        val link = FakeStrapLink(key, fetch = mapOf(FetchType.HRV to strap))
        val session = StrapSession.open(link, key, backgroundScope, zone, now = { now }, log = { log += it })
        val before = currentTime
        val result = session.fetch(FetchType.HRV, start)
        assertNull(result.failure)
        assertEquals(listOf(Metric.HRV to 40.0, Metric.HRV to 41.0), result.samples.map { it.metric to it.value })
        assertEquals(4_000, currentTime - before)
        assertEquals(2, log.count { "another app" in it })
        assertTrue(link.controlWrites.filter { it[0].toInt() == 0x03 }.all { it.contentEquals(keep) })
    }
}
