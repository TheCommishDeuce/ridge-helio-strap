package app.strap.integrations

import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.BasalMetabolicRateRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.Vo2MaxRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import androidx.health.connect.client.units.Percentage
import androidx.health.connect.client.units.Power
import strap.science.SleepSession
import strap.science.Sports
import strap.science.TimedValue
import strap.science.Workout
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.math.roundToLong
import kotlin.reflect.KClass

/**
 * One day as Health Connect gets it (D45, D53): Ridge's own results for the day, the strap's main
 * night with its stages, the workouts as Fitness lists them, and the per-minute heart rate (the
 * one raw stream that goes: the owner, 2026-11-09). Pure:
 * the same day always builds the same records under the same ids, so writing a day again
 * replaces what was there.
 */
object HealthExport {
    /** Every record type Ridge writes; the permissions asked for are exactly these. */
    val TYPES: List<KClass<out Record>> = listOf(
        StepsRecord::class, DistanceRecord::class, TotalCaloriesBurnedRecord::class, ActiveCaloriesBurnedRecord::class,
        BasalMetabolicRateRecord::class, RestingHeartRateRecord::class, HeartRateVariabilityRmssdRecord::class,
        OxygenSaturationRecord::class, RespiratoryRateRecord::class, Vo2MaxRecord::class,
        SleepSessionRecord::class, ExerciseSessionRecord::class, HeartRateRecord::class,
    )

    private val STRAP = Device(type = Device.TYPE_FITNESS_BAND, manufacturer = "Amazfit", model = "Helio Strap")

    /**
     * [day]'s records. [bounds] are the day's start and end and [zone] its timezone (D31);
     * [value] reads one of Ridge's results for the day; [nights] are the sleeps that ended in the
     * day, [workouts] those that started in it, [heartRate] the strap's reading for each minute of it,
     * [steps] its per-minute step counts, and [gym] the openGym sessions around it (the day before's
     * too, for a session over midnight). [version] orders rewrites: a later one wins.
     */
    fun day(
        day: LocalDate,
        bounds: Pair<Instant, Instant>,
        zone: ZoneId,
        value: (String) -> Double?,
        nights: List<SleepSession>,
        workouts: List<Workout>,
        now: Instant,
        heartRate: List<TimedValue> = emptyList(),
        version: Long = now.epochSecond,
        steps: List<TimedValue> = emptyList(),
        gym: List<GymSession> = emptyList(),
    ): List<Record> {
        val (start, dayEnd) = bounds
        val end = minOf(dayEnd, now) // Health Connect takes nothing from the future: today runs until now
        if (end <= start) return emptyList()
        fun offset(at: Instant): ZoneOffset = zone.rules.getOffset(at)
        fun meta(id: String) = Metadata.autoRecorded(clientRecordId = "ridge-$id", clientRecordVersion = version, device = STRAP)
        // The night's numbers are stamped at waking; a day with no main sleep, at its start.
        val woke = nights.filter { it.isMain }.maxOfOrNull { it.end }?.takeIf { it > start && it <= end } ?: start
        val records = mutableListOf<Record>()
        // Steps and distance by the hour, shaped as the strap's per-minute counts and summing to the day's own totals (D53).
        // Without a minute counted (the counter alone), one interval over the day, as before.
        val hours = hours(start, end, zone, steps).takeIf { h -> h.any { it.steps > 0 } } ?: listOf(Hour(start, end, 1.0))
        val v = values(value)
        v.steps?.let { total ->
            split(total, hours).forEachIndexed { i, n ->
                if (n > 0) records += StepsRecord(hours[i].from, offset(hours[i].from), hours[i].to, offset(hours[i].to), n, meta("steps-$day-h$i"))
            }
        }
        v.distanceM?.let { total ->
            val cm = split((total * 100).roundToLong(), hours)
            cm.forEachIndexed { i, n ->
                if (n > 0) records += DistanceRecord(hours[i].from, offset(hours[i].from), hours[i].to, offset(hours[i].to), Length.meters(n / 100.0), meta("distance-$day-h$i"))
            }
        }
        v.totalKcal?.let {
            records += TotalCaloriesBurnedRecord(start, offset(start), end, offset(end), Energy.kilocalories(it), meta("total-kcal-$day"))
        }
        v.activeKcal?.let {
            records += ActiveCaloriesBurnedRecord(start, offset(start), end, offset(end), Energy.kilocalories(it), meta("active-kcal-$day"))
        }
        v.bmrKcalPerDay?.let {
            records += BasalMetabolicRateRecord(start, offset(start), Power.kilocaloriesPerDay(it), meta("bmr-$day"))
        }
        v.rhr?.let {
            records += RestingHeartRateRecord(woke, offset(woke), it, meta("rhr-$day"))
        }
        v.hrv?.let {
            records += HeartRateVariabilityRmssdRecord(woke, offset(woke), it, meta("hrv-$day"))
        }
        v.spo2?.let {
            records += OxygenSaturationRecord(woke, offset(woke), Percentage(it), meta("spo2-$day"))
        }
        v.rr?.let {
            records += RespiratoryRateRecord(woke, offset(woke), it, meta("rr-$day"))
        }
        v.vo2max?.let {
            records += Vo2MaxRecord(time = start, zoneOffset = offset(start), metadata = meta("vo2max-$day"), vo2MillilitersPerMinuteKilogram = it, measurementMethod = Vo2MaxRecord.MEASUREMENT_METHOD_OTHER)
        }
        // The main night only (D53): readers such as Home Assistant take the latest session for "last night", and a nap would replace it.
        nights.filter { it.isMain && it.end > it.start && it.end <= now }.forEach { n ->
            records += SleepSessionRecord(
                startTime = n.start, startZoneOffset = offset(n.start), endTime = n.end, endZoneOffset = offset(n.end),
                metadata = meta("sleep-${n.start.epochSecond}"), stages = stages(n),
            )
        }
        // One activity, one session (D44): an openGym session goes as itself and takes the strap workouts inside it.
        val shownGym = gym.filter { it.start >= start && it.start < dayEnd && it.end > it.start && it.end <= now }
        shownGym.forEach { g ->
            records += ExerciseSessionRecord(
                startTime = g.start, startZoneOffset = offset(g.start), endTime = g.end, endZoneOffset = offset(g.end),
                metadata = Metadata.manualEntry(clientRecordId = "ridge-gym-${g.id}", clientRecordVersion = version),
                exerciseType = ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING, title = g.name ?: "Gym session",
            )
        }
        Covering.uncovered(workouts, Covering.gymWindows(gym)).filter { it.durationS > 0 && it.end <= now }.forEach { w ->
            records += ExerciseSessionRecord(
                startTime = w.start, startZoneOffset = offset(w.start), endTime = w.end, endZoneOffset = offset(w.end),
                metadata = if (w.origin == Workout.Origin.ADDED) Metadata.manualEntry(clientRecordId = "ridge-workout-${w.start.epochSecond}", clientRecordVersion = version, device = STRAP)
                else meta("workout-${w.start.epochSecond}"),
                exerciseType = exerciseType(w.sport), title = Sports.label(w.sport),
            )
        }
        // One record a day holding the minutes the strap read: a gap in wearing is a gap in the samples.
        heartRate.filter { it.at >= start && it.at < end && it.value >= 1 && it.value <= 300 }.sortedBy { it.at }.takeIf { it.isNotEmpty() }?.let { beats ->
            val last = minOf(beats.last().at.plusSeconds(60), maxOf(end, beats.last().at.plusSeconds(1)))
            records += HeartRateRecord(
                startTime = beats.first().at, startZoneOffset = offset(beats.first().at), endTime = last, endZoneOffset = offset(last),
                samples = beats.map { HeartRateRecord.Sample(it.at, it.value.roundToLong()) }, metadata = meta("hr-$day"),
            )
        }
        return records
    }

    /** A day's results as Health Connect gets them: what is out of any sane range is not written, so null. */
    data class Values(
        val steps: Long?, val distanceM: Double?, val totalKcal: Double?, val activeKcal: Double?, val bmrKcalPerDay: Double?,
        val rhr: Long?, val hrv: Double?, val spo2: Double?, val rr: Double?, val vo2max: Double?,
    ) {
        /** By the names Home Assistant's days use (D53), only those written. */
        fun named(): Map<String, Number> = listOf(
            "steps" to steps, "distance_m" to distanceM, "total_kcal" to totalKcal, "active_kcal" to activeKcal, "bmr" to bmrKcalPerDay,
            "rhr" to rhr, "hrv" to hrv, "spo2" to spo2, "rr" to rr, "vo2max" to vo2max,
        ).mapNotNull { (k, x) -> x?.let { k to it } }.toMap()
    }

    /** [value] reads one of Ridge's results for the day. */
    fun values(value: (String) -> Double?): Values = Values(
        steps = value("steps_total")?.roundToLong()?.takeIf { it in 1..1_000_000 },
        distanceM = value("distance_m_daily")?.takeIf { it > 0 && it <= 1_000_000 },
        totalKcal = value("total_calories")?.takeIf { it > 0 },
        activeKcal = value("active_calories")?.takeIf { it > 0 },
        bmrKcalPerDay = value("basal_calories")?.takeIf { it > 0 && it <= 10_000 },
        rhr = value("rhr_daily")?.roundToLong()?.takeIf { it in 1..300 },
        hrv = value("hrv_sleep_avg")?.takeIf { it >= 1 && it <= 200 },
        spo2 = value("spo2_overnight")?.takeIf { it > 0 && it <= 100 },
        rr = value("respiratory_rate_sleep")?.takeIf { it > 0 && it <= 1000 },
        vo2max = value("vo2max_estimate")?.takeIf { it > 0 && it <= 100 },
    )

    /** The metrics [values] reads, for a reader that loads them all at once. */
    val METRICS: List<String> = listOf(
        "steps_total", "distance_m_daily", "total_calories", "active_calories", "basal_calories",
        "rhr_daily", "hrv_sleep_avg", "spo2_overnight", "respiratory_rate_sleep", "vo2max_estimate",
    )

    /**
     * The strap's stages inside the night, in order and never overlapping (Health Connect refuses
     * those), covering the whole night (D53): a gap marker or a stretch with no stage is written as
     * "unknown", so a reader's time asleep (every stage but the awake ones, as Home Assistant counts
     * it) is the night's length less its awake time.
     */
    internal fun stages(n: SleepSession): List<SleepSessionRecord.Stage> {
        val out = mutableListOf<SleepSessionRecord.Stage>()
        var cursor = n.start
        for (s in n.stages.sortedBy { it.startMs }) {
            val type = STAGES[s.code] ?: continue // the hole it leaves is filled as unknown below
            val from = maxOf(Instant.ofEpochMilli(s.startMs), cursor)
            val to = minOf(Instant.ofEpochMilli(s.endMs), n.end)
            if (to <= from) continue
            if (from > cursor) out += SleepSessionRecord.Stage(cursor, from, SleepSessionRecord.STAGE_TYPE_UNKNOWN)
            out += SleepSessionRecord.Stage(from, to, type)
            cursor = to
        }
        if (cursor < n.end) out += SleepSessionRecord.Stage(cursor, n.end, SleepSessionRecord.STAGE_TYPE_UNKNOWN)
        return out
    }

    /** Whole minutes asleep in [n] as written: the night's length less its awake stages, the figure Home Assistant shows. */
    fun asleepMinutes(n: SleepSession): Long = stages(n).filter { it.stage != SleepSessionRecord.STAGE_TYPE_AWAKE }
        .sumOf { java.time.Duration.between(it.startTime, it.endTime).toMillis() } / 60_000

    /** Seconds awake in [n] as written. */
    fun awakeSeconds(n: SleepSession): Long = stages(n).filter { it.stage == SleepSessionRecord.STAGE_TYPE_AWAKE }
        .sumOf { java.time.Duration.between(it.startTime, it.endTime).seconds }

    /** One clock hour of the day (the first and last may be cut by the day's bounds), and the strap's steps in it. */
    internal data class Hour(val from: Instant, val to: Instant, val steps: Double)

    /** [start] to [end] cut at each clock hour in [zone], with the per-minute [steps] that fall in each. */
    internal fun hours(start: Instant, end: Instant, zone: ZoneId, steps: List<TimedValue>): List<Hour> {
        val out = mutableListOf<Hour>()
        var from = start
        while (from < end) {
            val to = minOf(end, from.atZone(zone).plusHours(1).truncatedTo(ChronoUnit.HOURS).toInstant())
            out += Hour(from, to, steps.filter { it.at >= from && it.at < to && it.value > 0 && it.value < 250 }.sumOf { it.value })
            from = to
        }
        return out
    }

    /**
     * [total] shared out over [hours] in proportion to their steps, rounded so the parts sum to it
     * exactly (largest remainder). The day's total may be the strap's counter rather than the sum of
     * its minutes (D50), so the minutes give the shape and the total the size.
     */
    internal fun split(total: Long, hours: List<Hour>): List<Long> {
        val weight = hours.sumOf { it.steps }
        if (weight <= 0) return List(hours.size) { 0L }
        val exact = hours.map { total * it.steps / weight }
        val parts = exact.map { kotlin.math.floor(it).toLong() }.toMutableList()
        var left = total - parts.sum()
        exact.indices.sortedByDescending { exact[it] - parts[it] }.forEach { i -> if (left > 0) { parts[i]++; left-- } }
        return parts
    }

    /**
     * The ids Ridge's writes before D53 gave [day]'s day-long records: there was no list of what had
     * been written then, so a day is cleaned of these once, when it is first written the D53 way.
     */
    internal fun legacyIds(day: LocalDate): Map<KClass<out Record>, List<String>> = mapOf(
        StepsRecord::class to "steps", DistanceRecord::class to "distance", TotalCaloriesBurnedRecord::class to "total-kcal",
        ActiveCaloriesBurnedRecord::class to "active-kcal", BasalMetabolicRateRecord::class to "bmr", RestingHeartRateRecord::class to "rhr",
        HeartRateVariabilityRmssdRecord::class to "hrv", OxygenSaturationRecord::class to "spo2", RespiratoryRateRecord::class to "rr",
        Vo2MaxRecord::class to "vo2max", HeartRateRecord::class to "hr",
    ).mapValues { (_, kind) -> listOf("ridge-$kind-$day") }

    private val STAGES = mapOf(
        4 to SleepSessionRecord.STAGE_TYPE_LIGHT, 5 to SleepSessionRecord.STAGE_TYPE_DEEP,
        7 to SleepSessionRecord.STAGE_TYPE_AWAKE, 8 to SleepSessionRecord.STAGE_TYPE_REM,
    )

    /** Health Connect's exercise type for the strap's sport code; the strap's own "Activity" and the unlisted are "other workout". */
    internal fun exerciseType(sport: Int): Int = when (sport) {
        2 -> ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL
        143 -> ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY
        9 -> ExerciseSessionRecord.EXERCISE_TYPE_ELLIPTICAL
        23 -> ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE
        49 -> ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING
        60 -> ExerciseSessionRecord.EXERCISE_TYPE_YOGA
        61 -> ExerciseSessionRecord.EXERCISE_TYPE_PILATES
        76 -> ExerciseSessionRecord.EXERCISE_TYPE_DANCING
        191 -> ExerciseSessionRecord.EXERCISE_TYPE_SOCCER
        else -> when (Sports.kind(sport)) {
            Sports.Kind.RUN -> ExerciseSessionRecord.EXERCISE_TYPE_RUNNING
            Sports.Kind.WALK -> ExerciseSessionRecord.EXERCISE_TYPE_WALKING
            Sports.Kind.HIKE -> ExerciseSessionRecord.EXERCISE_TYPE_HIKING
            Sports.Kind.RIDE -> ExerciseSessionRecord.EXERCISE_TYPE_BIKING
            Sports.Kind.SWIM -> ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL
            Sports.Kind.STRENGTH -> ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING
            Sports.Kind.CLIMB -> ExerciseSessionRecord.EXERCISE_TYPE_ROCK_CLIMBING
            Sports.Kind.OTHER -> ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT
        }
    }
}
