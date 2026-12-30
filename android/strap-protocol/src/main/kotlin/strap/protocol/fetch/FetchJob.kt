package strap.protocol.fetch

import strap.protocol.Bytes
import strap.protocol.model.Sample
import strap.protocol.parse.ActivityParser
import strap.protocol.parse.FetchType
import strap.protocol.parse.Replies
import strap.protocol.parse.WorkoutParser
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * One fetch type, paged over as many rounds as it takes, on the `0004`/`0005` channel
 * (spec/01 §6). Pure: the driver writes [FetchOutput.writes] to char `0004` in order, feeds
 * `0004` notifications to [onControl] and `0005` notifications to [onData], and reports
 * timeouts and write failures through [fail]. Finished when [FetchOutput.result] is set.
 *
 * Every ack is `03 09` — keep the data on the strap — so any window can be fetched again.
 *
 * Another app on the phone shares the link (spec/01 §6 "Sharing the link"): its replies arrive
 * here too, and a start reply does not say which type it answers. So a reply counts only while
 * ours is due, and a round that saw a second start reply is thrown away and asked again after
 * [FetchOutput.wait], when the driver calls [resume].
 */
public class FetchJob(
    public val code: Int,
    since: Instant,
    private val zone: ZoneId,
    private val now: () -> Instant = Instant::now,
    private val maxRounds: Int = DEFAULT_MAX_ROUNDS,
    private val probeOnly: Boolean = false,
) {
    private var since: Instant = since
    private var roundStart: Instant = since
    private var rounds = 0
    private var lastCounter = -1
    private var counterGap = false
    private var integrityRetries = 0
    private var stuckSteps = 0
    private var phase = Phase.STARTING
    private var contested = false
    private var abandoned = false
    private var busyWaits = 0
    private var oddRounds = 0
    private var expected = -1L
    private var packets = 0
    private val roundStats = mutableListOf<RoundStat>()
    private val round = ByteArrayOutputStream()
    private val allRaw = ByteArrayOutputStream()
    private val samples = mutableListOf<Sample>()
    private var finished: FetchResult? = null

    /** The first write of round one. */
    public fun start(): FetchOutput {
        check(rounds == 0) { "already started" }
        return FetchOutput(listOf(startRound()))
    }

    public fun onControl(p: ByteArray): FetchOutput {
        if (finished != null || p.size < 3 || Bytes.u8(p, 0) != RESPONSE) return FetchOutput.NOTHING
        val command = Bytes.u8(p, 1)
        val status = Bytes.u8(p, 2)
        when (phase) {
            Phase.STARTING -> if (command == CMD_START) return onStartReply(p)
            Phase.RECEIVING -> when {
                // One start gets one reply: with a second, either could be the other app's.
                command == CMD_START -> contested = true
                command != CMD_FETCH -> Unit
                status == STATUS_OK -> return endRound()
                status == STATUS_BUSY || contested -> return standAside()
                else -> return finish(FetchFailure.FetchRejected(status))
            }
            // An exchange opened or sent out, and not acked since, may be ours: see [resume].
            Phase.WAITING -> if (command == CMD_ACK) abandoned = false else if (status == STATUS_OK) abandoned = true
        }
        return FetchOutput.NOTHING
    }

    /** Asks again after a [FetchOutput.wait]. */
    public fun resume(): FetchOutput {
        if (finished != null || phase != Phase.WAITING) return FetchOutput.NOTHING
        // Nobody took up the exchange that was left open: close it, or every start is refused.
        return FetchOutput(if (abandoned) listOf(ACK_KEEP, startRound()) else listOf(startRound()))
    }

    public fun onData(value: ByteArray) {
        if (finished != null || value.isEmpty()) return
        if (phase == Phase.WAITING) abandoned = false
        if (phase != Phase.RECEIVING) return
        val counter = Bytes.u8(value, 0)
        if (counter != ((lastCounter + 1) and 0xFF)) counterGap = true
        lastCounter = counter
        packets++
        round.write(value, 1, value.size - 1)
    }

    /** A timeout or failed write, named by the driver. Completed rounds survive in the result. */
    public fun fail(failure: FetchFailure): FetchOutput = when {
        finished != null -> FetchOutput.NOTHING
        failure == FetchFailure.TimedOut && busyWaits > 0 -> finish(FetchFailure.Busy)
        else -> finish(failure)
    }

    /** Leaves the strap to the other app for a moment, a few times at most. */
    private fun standAside(vararg writes: ByteArray): FetchOutput {
        if (++busyWaits > MAX_BUSY_WAITS) return finish(FetchFailure.Busy, *writes)
        phase = Phase.WAITING
        abandoned = false
        return FetchOutput(writes.toList(), wait = BUSY_WAIT)
    }

    private fun onStartReply(p: ByteArray): FetchOutput = when (val reply = Replies.startReply(p)) {
        is Replies.StartReply.Rejected -> if (reply.status == STATUS_BUSY) standAside() else finish(FetchFailure.StartRejected(reply.status))
        Replies.StartReply.Malformed -> finish(FetchFailure.BadStartReply)
        is Replies.StartReply.Accepted -> {
            expected = reply.announced
            reply.roundStart?.let { roundStart = it.atZone(zone).toInstant() }
            phase = Phase.RECEIVING
            if (reply.announced == 0L || probeOnly) finish(null, ACK_KEEP) else FetchOutput(listOf(byteArrayOf(CMD_FETCH.toByte())))
        }
    }

    private fun endRound(): FetchOutput {
        val short = round.size().toLong() != announcedBytes(code, expected)
        roundStats += RoundStat(expected, packets, round.size(), counterGap, short, roundStart, since)
        if (contested) return standAside(ACK_KEEP)
        if (counterGap || short) {
            if (++integrityRetries > MAX_INTEGRITY_RETRIES) return finish(FetchFailure.MissingPackets, ACK_KEEP)
            return FetchOutput(listOf(ACK_KEEP, startRound())) // same cursor, whole round discarded
        }
        integrityRetries = 0
        val raw = round.toByteArray()
        val parsed = ActivityParser.parse(code, raw, roundStart)
        val decoded = if (code == FetchType.SLEEP) parsed else parsed.filter { plausible(it.at) } // sleep: SleepParser checks its own
        // Broken records or impossible times: another type's data, most likely. Asked again it comes
        // right; what stays odd is how this strap sends it, so its plausible part is kept.
        if ((decoded.size < parsed.size || !ActivityParser.wholeRecords(code, raw.size)) && ++oddRounds <= MAX_ODD_ROUNDS) {
            return FetchOutput(listOf(ACK_KEEP, startRound()))
        }
        allRaw.write(raw)
        samples += decoded
        val next = nextSince(raw, decoded) ?: return finish(null, ACK_KEEP)
        since = next // past this round even at the cap, so the result's cursor keeps the ground gap-skips covered
        if (rounds >= maxRounds) return finish(FetchFailure.RoundLimit, ACK_KEEP)
        return FetchOutput(listOf(ACK_KEEP, startRound()))
    }

    /** Where the next round starts, or null when the stream is exhausted. */
    private fun nextSince(raw: ByteArray, decoded: List<Sample>): Instant? {
        val candidate = when {
            code == FetchType.WORKOUTS ->
                // One summary a round. Asked from a workout's start + 1 min the strap can send
                // that workout again (2026-11-09, one recorded before a clock change): then step
                // on a little at a time until it moves on, bounded so a deaf strap ends the fetch.
                WorkoutParser.parseStream(allRaw.toByteArray()).maxOfOrNull { it.start }?.plus(ONE_MINUTE)?.let { byStart ->
                    if (byStart.isAfter(since)) byStart.also { stuckSteps = 0 }
                    else if (++stuckSteps <= MAX_STUCK_STEPS) since.plus(STUCK_STEP) else null
                }
            decoded.isNotEmpty() -> decoded.last().at.plus(ONE_MINUTE)
            (code == FetchType.ACTIVITY || code == FetchType.STRESS) && raw.isNotEmpty() -> {
                // 0xFF gap-skip: an all-sentinel round decodes to nothing, so step past it by
                // its own minute count or the pager re-requests the same window forever.
                val recordSize = if (code == FetchType.STRESS) 1 else ActivityParser.activityRecordSize(raw.size)
                since.plus(Duration.ofMinutes((raw.size / recordSize).coerceIn(1, 1440).toLong()))
            }
            else -> null
        } ?: return null
        val stillPast = candidate.isBefore(now().minusSeconds(30))
        return if (stillPast && candidate.isAfter(since)) candidate else null
    }

    /** A time this round can hold: not long before what was asked for, nor ahead of the clock. */
    private fun plausible(at: Instant): Boolean = at >= since.minus(TIME_MARGIN) && at <= now().plus(TIME_MARGIN)

    private fun startRound(): ByteArray {
        phase = Phase.STARTING
        contested = false
        round.reset()
        packets = 0
        lastCounter = -1
        counterGap = false
        rounds++
        val local = since.atZone(zone)
        val offsetMinutes = local.offset.totalSeconds / 60
        return byteArrayOf(CMD_START.toByte(), code.toByte()) + Replies.time8(local.toLocalDateTime(), offsetMinutes)
    }

    private fun finish(failure: FetchFailure?, vararg writes: ByteArray): FetchOutput {
        val result = FetchResult(code, samples.toList(), allRaw.toByteArray(), expected, roundStats.toList(), if (probeOnly) null else failure, since)
        finished = result
        return FetchOutput(writes.toList(), result)
    }

    /** Our start is out, its data is coming, or the strap is left to another app. */
    private enum class Phase { STARTING, RECEIVING, WAITING }

    public companion object {
        /**
         * What a start reply's count promises, in bytes. Measured on the strap (first real
         * sync, 22 rounds over 12 types, all exact): `0x01` counts 8-byte minute records,
         * every other type counts bytes. A round that falls short lost packets — including
         * a lost FINAL packet, which the counter check alone cannot see.
         */
        internal fun announcedBytes(code: Int, announced: Long): Long =
            if (code == FetchType.ACTIVITY) announced * 8 else announced

        public const val DEFAULT_MAX_ROUNDS: Int = 20

        /** How far a sample's time may lie outside its window: time zones, and PAI's stamp at the day's end. */
        public val TIME_MARGIN: Duration = Duration.ofDays(2)
        private val BUSY_WAIT: Duration = Duration.ofSeconds(2)
        private const val MAX_BUSY_WAITS = 5
        private const val MAX_ODD_ROUNDS = 2
        private const val MAX_INTEGRITY_RETRIES = 2
        private const val MAX_STUCK_STEPS = 40
        private val STUCK_STEP: Duration = Duration.ofMinutes(5)
        private const val RESPONSE = 0x10
        private const val CMD_START = 0x01
        private const val CMD_FETCH = 0x02
        private const val CMD_ACK = 0x03
        private const val STATUS_OK = 0x01
        private const val STATUS_BUSY = 0x05
        private val ACK_KEEP = byteArrayOf(0x03, 0x09)
        private val ONE_MINUTE: Duration = Duration.ofMinutes(1)
    }
}

/** What to write next, the result once the job is done, and how long to [wait] before [FetchJob.resume], if at all. */
public class FetchOutput(public val writes: List<ByteArray>, public val result: FetchResult? = null, public val wait: Duration? = null) {
    internal companion object {
        val NOTHING = FetchOutput(emptyList())
    }
}

/**
 * Everything one job collected. [raw] spans every completed round (sleep and workouts are
 * decoded from it). [failure] is null on success; on failure the samples of completed
 * rounds are still here. [announced] is the last start reply's count (unit: see
 * [FetchJob.announcedBytes]), −1 when the strap never answered a start. [cursor] is where the
 * next round would have started: past every completed round, the gap-skipped ones included,
 * so a fetch cut short by [FetchFailure.RoundLimit] can resume there.
 */
public class FetchResult(
    public val code: Int,
    public val samples: List<Sample>,
    public val raw: ByteArray,
    public val announced: Long,
    public val rounds: List<RoundStat>,
    public val failure: FetchFailure?,
    public val cursor: Instant,
)

/** One downloaded round, as diagnostics: what the start reply announced against what arrived. */
public data class RoundStat(val announced: Long, val packets: Int, val bytes: Int, val counterGap: Boolean, val short: Boolean, val headerTime: Instant? = null, val since: Instant? = null)

public sealed interface FetchFailure {
    public data class StartRejected(val status: Int) : FetchFailure

    public data object BadStartReply : FetchFailure

    public data class FetchRejected(val status: Int) : FetchFailure

    public data object MissingPackets : FetchFailure

    public data object RoundLimit : FetchFailure

    public data object TimedOut : FetchFailure

    public data object WriteFailed : FetchFailure

    /** Another app on this phone kept the strap's one exchange to itself. */
    public data object Busy : FetchFailure
}
