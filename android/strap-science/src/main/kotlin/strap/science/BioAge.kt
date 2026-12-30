package strap.science

import java.time.LocalDate
import kotlin.math.ceil
import kotlin.math.ln

// Biological age (spec/02 §2.11, D36; the documented exception to "no composites"): how old your
// habits look. Chronological age plus the years resting heart rate, steps, sleep regularity,
// short sleep and strength training move all-cause mortality, each scored against the population
// median for your age and sex, after OpenStrap's healthspan age (MIT/Apache-2.0). An estimate for
// personal insight, shown as a range in whole years.

public object BioAge {
    /** PhenoAge's Gompertz age slope: ln(hazard ratio) / G = years. */
    internal const val G = 0.09165
    /** Shrinkage: the terms' hazard ratios weren't adjusted for each other. */
    internal const val S = 0.6
    internal const val CAP_YEARS = 5.0
    internal const val FITNESS_CAP_YEARS = 5.0
    internal const val MIN_BAND_YEARS = 2.0
    internal const val EARLY_BAND_YEARS = 4.0
    public const val WINDOW_DAYS: Long = 180
    public const val EARLY_DAYS: Long = 30
    /** A step day counts with this many waking minutes of heart rate (10 h worn). */
    public const val WORN_MINUTES: Int = 600
    /** Strap sport types for strength training and core training. */
    public val STRENGTH_SPORTS: Set<Int> = setOf(52, 50)
    /** Sleeping resting HR → seated: office HR runs about 10 bpm over the night's (Böhm 2020). */
    internal const val SEATED_OFFSET_BPM = 10.0

    // Resting HR: RR 1.09 (1.07–1.12) per 10 bpm from 45 (Zhang 2016); NHANES seated P50.
    private val RHR_SLOPE = ln(1.09) / 10 / G
    private val RHR_SLOPE_BAND = ln(1.07) / 10 / G to ln(1.12) / 10 / G
    private const val RHR_FLOOR = 45.0
    private const val RHR_LIMIT = 4.0
    private val RHR_REF_MALE = listOf(30.0 to 69.0, 50.0 to 68.0, 70.0 to 67.0)
    private val RHR_REF_FEMALE = listOf(30.0 to 74.0, 50.0 to 71.0, 70.0 to 70.0)

    // Steps: Paluch 2022 age-specific curves (HR vs 3,500 steps, read from Figure S2c).
    private val STEPS_YOUNG = listOf(3000.0 to 1.12, 4000.0 to 0.89, 5000.0 to 0.71, 6000.0 to 0.56, 7000.0 to 0.46, 8000.0 to 0.40, 9000.0 to 0.38, 10000.0 to 0.38)
    private val STEPS_OLD = listOf(
        3000.0 to 1.12, 4000.0 to 0.89, 5000.0 to 0.71, 6000.0 to 0.61, 7000.0 to 0.56, 8000.0 to 0.54,
        9000.0 to 0.52, 10000.0 to 0.50, 12000.0 to 0.47, 14000.0 to 0.44, 16000.0 to 0.41,
    )
    private const val STEPS_MEDIAN_YOUNG = 7803.0
    private const val STEPS_MEDIAN_OLD = 5649.0
    private const val STEPS_LIMIT_YOUNG = 1.5
    private const val STEPS_LIMIT_OLD = 2.0

    // Sleep regularity: Windred 2024 SRI quintiles (duration-adjusted), re-based to the middle one.
    private val SRI_CURVE = listOf(68.2 to 2.71, 75.1 to 0.68, 80.9 to 0.0, 85.2 to -0.43, 89.4 to -0.57)
    private const val SRI_LOW = -0.57
    private const val SRI_HIGH = 2.71

    // Short sleep only: Yuan 2024 device-measured sleep, re-based to 6–6.9 h; penalty only.
    private val SLEEP_CURVE = listOf(270.0 to 9.17, 330.0 to 2.12, 390.0 to 0.0)
    private const val SLEEP_LIMIT = 4.0

    // Strength: Zhang 2026 (147,374 people, asked again every 2–4 years for up to 30; allowed for
    // aerobic activity), HR by the groups' mean minutes a week. Credit only, and it is never taken
    // back: the last two groups (90–119 at 0.87, 120 and over at 0.92) overlap, so they are pooled
    // (inverse variance) and hold from there on. D55.
    private val STRENGTH_HR = listOf(0.0 to 1.0, 12.0 to 0.95, 42.0 to 0.91, 72.0 to 0.91, 102.0 to 0.90)
    private val STRENGTH_CI_LOW = listOf(0.0 to 1.0, 12.0 to 0.92, 42.0 to 0.87, 72.0 to 0.86, 102.0 to 0.855)
    private val STRENGTH_CI_HIGH = listOf(0.0 to 1.0, 12.0 to 0.97, 42.0 to 0.95, 72.0 to 0.96, 102.0 to 0.946)

    // VO₂max (optional): RR 0.87 (0.84–0.90) per MET (Kodama 2009), half weight; FRIEND P50.
    private const val VO2_WEIGHT = 0.5
    private const val VO2_LIMIT = 2.0
    private val FRIEND_MALE = listOf(46.5, 39.7, 35.3, 29.2, 24.6, 20.6, 17.6)
    private val FRIEND_FEMALE = listOf(36.6, 28.3, 25.7, 22.9, 19.6, 17.2, 15.4)

    public enum class Term { RESTING_HR, STEPS, VO2MAX, REGULARITY, SHORT_SLEEP, STRENGTH }

    /**
     * What the estimate is worked from: [sleepingRhr] bpm (the median nightly low), [steps] a day,
     * [sri] the mean weekly SRI, [asleepMin] a main night, [strengthMinPerWeek], and an optional
     * exercise-based [vo2max] (none on Ridge: the strap's own estimate isn't decoded).
     */
    public data class Inputs(
        val age: Double,
        val sex: String,
        val sleepingRhr: Double,
        val steps: Double,
        val sri: Double,
        val asleepMin: Double,
        val strengthMinPerWeek: Double,
        val vo2max: Double? = null,
    ) {
        /** The same with [term]'s figure at [value]. */
        public fun with(term: Term, value: Double): Inputs = when (term) {
            Term.RESTING_HR -> copy(sleepingRhr = value)
            Term.STEPS -> copy(steps = value)
            Term.VO2MAX -> copy(vo2max = value)
            Term.REGULARITY -> copy(sri = value)
            Term.SHORT_SLEEP -> copy(asleepMin = value)
            Term.STRENGTH -> copy(strengthMinPerWeek = value)
        }
    }

    /** Where a habit is worth being: [low] (to [high]) is shown as the target, [best] is where its term has nothing left to give. */
    public data class Target(val low: Double, val high: Double?, val best: Double)

    /** The habits' targets; null for resting heart rate, which follows from the others. */
    public fun target(term: Term): Target? = when (term) {
        Term.STEPS -> Target(8000.0, 10_000.0, 9000.0)
        Term.REGULARITY -> Target(85.0, null, 85.0)
        Term.SHORT_SLEEP -> Target(390.0, null, 390.0)
        Term.STRENGTH -> Target(40.0, null, 102.0)
        Term.RESTING_HR, Term.VO2MAX -> null
    }

    /** Years the shown age would drop with [term] at its best, the shared limits counted; 0 when there is nothing to gain. */
    public fun gain(i: Inputs, term: Term): Double =
        target(term)?.let { estimate(i).age - estimate(i.with(term, it.best)).age }?.coerceAtLeast(0.0) ?: 0.0

    /** One term in years before shrinkage, with its band; [shown] is what it adds to the shown age. */
    public data class Part(val term: Term, val years: Double, val low: Double, val high: Double) {
        val shown: Double get() = S * years
    }

    /**
     * [age] = [chronological] + the shrunk, capped sum of [parts]; [low]–[high] is the range to show
     * (at least ±2 years, ±4 while [early]). [fitnessCapped]: resting HR, steps and VO₂max hit their
     * shared limit.
     */
    public data class Estimate(
        val chronological: Double,
        val age: Double,
        val low: Double,
        val high: Double,
        val parts: List<Part>,
        val fitnessCapped: Boolean,
        val early: Boolean,
        val inputs: Inputs,
    ) {
        public fun part(term: Term): Part? = parts.firstOrNull { it.term == term }
    }

    /** Joined linearly between the points, flat outside them. */
    private fun interp(points: List<Pair<Double, Double>>, x: Double): Double {
        if (x <= points.first().first) return points.first().second
        if (x >= points.last().first) return points.last().second
        val i = points.indexOfLast { it.first <= x }
        val (x0, y0) = points[i]
        val (x1, y1) = points[i + 1]
        return y0 + (x - x0) / (x1 - x0) * (y1 - y0)
    }

    private fun lnCurve(points: List<Pair<Double, Double>>) = points.map { (x, hr) -> x to ln(hr) / G }

    private fun ordered(a: Double, b: Double, lo: Double, hi: Double) = minOf(a, b).coerceIn(lo, hi) to maxOf(a, b).coerceIn(lo, hi)

    /** ±50 % of a term after its limits, clamped to them: the band where no contrast CI exists. */
    private fun halfBand(c: Double, lo: Double, hi: Double) = ordered(0.5 * c, 1.5 * c, lo, hi)

    internal fun rhrReference(age: Double, sex: String): Double = interp(if (sex == "female") RHR_REF_FEMALE else RHR_REF_MALE, age)

    internal fun vo2Reference(age: Double, sex: String): Double {
        val table = if (sex == "female") FRIEND_FEMALE else FRIEND_MALE
        return interp(table.mapIndexed { i, v -> 25.0 + 10 * i to v }, age)
    }

    private fun restingHr(i: Inputs): Part {
        val x = maxOf(i.sleepingRhr + SEATED_OFFSET_BPM, RHR_FLOOR) - rhrReference(i.age, i.sex)
        val c = (RHR_SLOPE * x).coerceIn(-RHR_LIMIT, RHR_LIMIT)
        val (lo, hi) = ordered(RHR_SLOPE_BAND.first * x, RHR_SLOPE_BAND.second * x, -RHR_LIMIT, RHR_LIMIT)
        return Part(Term.RESTING_HR, c, lo, hi)
    }

    private fun steps(i: Inputs): Part {
        val young = lnCurve(STEPS_YOUNG)
        val old = lnCurve(STEPS_OLD)
        val cYoung = (interp(young, i.steps) - interp(young, STEPS_MEDIAN_YOUNG)).coerceIn(-STEPS_LIMIT_YOUNG, STEPS_LIMIT_YOUNG)
        val cOld = (interp(old, i.steps) - interp(old, STEPS_MEDIAN_OLD)).coerceIn(-STEPS_LIMIT_OLD, STEPS_LIMIT_OLD)
        // Blended from 55 to 65, so the term doesn't jump on a 60th birthday.
        val w = ((i.age - 55) / 10).coerceIn(0.0, 1.0)
        val c = (1 - w) * cYoung + w * cOld
        val limit = (1 - w) * STEPS_LIMIT_YOUNG + w * STEPS_LIMIT_OLD
        val (lo, hi) = halfBand(c, -limit, limit)
        return Part(Term.STEPS, c, lo, hi)
    }

    private fun vo2max(i: Inputs): Part? {
        val v = i.vo2max ?: return null
        val mets = (v - vo2Reference(i.age, i.sex)) / 3.5
        fun years(rr: Double) = (VO2_WEIGHT * ln(rr) / G * mets).coerceIn(-VO2_LIMIT, VO2_LIMIT)
        val (lo, hi) = ordered(years(0.84), years(0.90), -VO2_LIMIT, VO2_LIMIT)
        return Part(Term.VO2MAX, years(0.87), lo, hi)
    }

    private fun regularity(i: Inputs): Part {
        val c = interp(SRI_CURVE, i.sri)
        val (lo, hi) = halfBand(c, SRI_LOW, SRI_HIGH)
        return Part(Term.REGULARITY, c, lo, hi)
    }

    private fun shortSleep(i: Inputs): Part {
        val c = interp(SLEEP_CURVE, i.asleepMin).coerceIn(0.0, SLEEP_LIMIT)
        val (lo, hi) = halfBand(c, 0.0, SLEEP_LIMIT)
        return Part(Term.SHORT_SLEEP, c, lo, hi)
    }

    private fun strength(i: Inputs): Part {
        fun years(table: List<Pair<Double, Double>>) = interp(lnCurve(table), i.strengthMinPerWeek)
        return Part(Term.STRENGTH, years(STRENGTH_HR), years(STRENGTH_CI_LOW), years(STRENGTH_CI_HIGH))
    }

    public fun estimate(i: Inputs, early: Boolean = false): Estimate {
        val fitness = listOfNotNull(restingHr(i), steps(i), vo2max(i))
        val rest = listOf(regularity(i), shortSleep(i), strength(i))
        val fitSum = fitness.sumOf { it.years }
        val fit = fitSum.coerceIn(-FITNESS_CAP_YEARS, FITNESS_CAP_YEARS)
        val fitLow = fitness.sumOf { it.low }.coerceIn(-FITNESS_CAP_YEARS, FITNESS_CAP_YEARS)
        val fitHigh = fitness.sumOf { it.high }.coerceIn(-FITNESS_CAP_YEARS, FITNESS_CAP_YEARS)
        fun shown(sum: Double) = (S * sum).coerceIn(-CAP_YEARS, CAP_YEARS)
        val age = i.age + shown(fit + rest.sumOf { it.years })
        val band = if (early) EARLY_BAND_YEARS else MIN_BAND_YEARS
        val low = minOf(i.age + shown(fitLow + rest.sumOf { it.low }), age - band)
        val high = maxOf(i.age + shown(fitHigh + rest.sumOf { it.high }), age + band)
        return Estimate(i.age, age, low, high, fitness + rest, fit != fitSum, early, i)
    }

    internal val MESSAGES: Map<String, String> = mapOf(
        "bioage_needs_profile" to "Biological age needs your date of birth and sex in Settings → Profile.",
        "bioage_age_range" to "Biological age is worked out for ages 20 to 79.",
        "bioage_too_early" to "Biological age needs a month of wearing the strap, day and night.",
        "bioage_few_nights" to "Biological age needs more nights with a resting heart rate: wear the strap to sleep.",
        "bioage_few_step_days" to "Biological age needs more days worn for 10 hours or more.",
        "bioage_few_weeks" to "Biological age needs more weeks with a sleep-regularity score.",
        "bioage_few_sleeps" to "Biological age needs more recorded nights of sleep.",
    )

    private fun withheld(reason: String) = Card.Withheld(reason, MESSAGES.getValue(reason))

    /** A night's numbers for the estimate: minutes asleep and the SRI over the week it ends, when there was one. */
    public data class NightRow(val asleepMin: Double, val sri: Double?)

    /**
     * What the estimate is worked from, by day: nightly resting HR ([rhr]), the day's steps where the
     * strap was worn 10 h awake ([wornSteps]), each main night ([nights]) and strength minutes ([strengthMin]).
     */
    public class History(
        public val rhr: Map<LocalDate, Double>,
        public val wornSteps: Map<LocalDate, Double>,
        public val nights: Map<LocalDate, NightRow>,
        public val strengthMin: Map<LocalDate, Double>,
    ) {
        /** The strap's first day from [first] through [last]; openGym's sessions can go back further. */
        internal fun since(first: LocalDate, last: LocalDate): LocalDate? = (rhr.keys + wornSteps.keys + nights.keys).filter { it in first..last }.minOrNull()
    }

    /** The habits' figures over some days, each null without a day to work it from. */
    public data class Figures(val rhr: Double?, val steps: Double?, val sri: Double?, val asleepMin: Double?, val strengthMinPerWeek: Double?) {
        public fun of(term: Term): Double? = when (term) {
            Term.RESTING_HR -> rhr
            Term.STEPS -> steps
            Term.REGULARITY -> sri
            Term.SHORT_SLEEP -> asleepMin
            Term.STRENGTH -> strengthMinPerWeek
            Term.VO2MAX -> null
        }

        internal fun inputs(age: Double, sex: String): Inputs? =
            if (rhr == null || steps == null || sri == null || asleepMin == null || strengthMinPerWeek == null) null
            else Inputs(age, sex, rhr, steps, sri, asleepMin, strengthMinPerWeek)
    }

    /** The last four weeks, set beside the six months (D55). */
    public const val RECENT_DAYS: Long = 28

    private fun between(a: LocalDate, b: LocalDate) = java.time.temporal.ChronoUnit.DAYS.between(a, b)

    /** One SRI a week: the latest in each 7-day block counted back from [last]. */
    private fun weeklySri(nights: Map<LocalDate, NightRow>, last: LocalDate): Map<Long, Double> =
        nights.entries.filter { it.value.sri != null }.groupBy { between(it.key, last) / 7 }.mapValues { (_, week) -> week.maxBy { it.key }.value.sri!! }

    /** The habits over the [days] complete days before [asOf]; strength is a week's average since the strap's first of them. */
    public fun figures(asOf: LocalDate, days: Long, h: History): Figures {
        val last = asOf.minusDays(1)
        val first = asOf.minusDays(days)
        fun <V> inWindow(m: Map<LocalDate, V>) = m.filterKeys { it in first..last }
        fun Collection<Double>.mean() = if (isEmpty()) null else average()
        val nights = inWindow(h.nights)
        // From the first day the weeks count, on both sides of the average.
        val strength = h.since(first, last)?.let { since -> inWindow(h.strengthMin).filterKeys { it >= since }.values.sum() / (between(since, asOf) / 7.0) }
        return Figures(
            inWindow(h.rhr).values.toList().takeIf { it.isNotEmpty() }?.let { Robust.median(it) },
            inWindow(h.wornSteps).values.mean(), weeklySri(nights, last).values.mean(), nights.values.map { it.asleepMin }.mean(), strength,
        )
    }

    /** [term]'s figure in each of the [weeks] 7-day blocks before [asOf], oldest first; null where there is nothing to show. */
    public fun weekly(asOf: LocalDate, weeks: Int, term: Term, h: History): List<Double?> {
        val since = h.since(asOf.minusWeeks(weeks.toLong()), asOf.minusDays(1))
        return (weeks - 1 downTo 0).map { k ->
            val end = asOf.minusWeeks(k.toLong())
            when {
                since == null || since >= end -> null
                // The minutes as they were: a first, partial week is not blown up to a whole one.
                term == Term.STRENGTH -> h.strengthMin.filterKeys { it >= maxOf(since, end.minusDays(7)) && it < end }.values.sum()
                else -> figures(end, 7, h).of(term)
            }
        }
    }

    /** What the estimate needs, and how much of it there is. */
    public enum class Need { DAYS, NIGHTS, STEP_DAYS, SRI_WEEKS, SLEEPS }

    /**
     * Each [Need] as (have, needed) as of [asOf]: half the window's days for each daily input and 8
     * weekly SRIs in 180 days, scaled to the days there are but never under the first [EARLY_DAYS].
     */
    public fun needs(asOf: LocalDate, h: History): Map<Need, Pair<Int, Int>> {
        val last = asOf.minusDays(1)
        val first = asOf.minusDays(WINDOW_DAYS)
        val span = h.since(first, last)?.let { between(it, asOf) } ?: 0
        fun need(full: Int) = ceil(full * maxOf(span, EARLY_DAYS).toDouble() / WINDOW_DAYS).toInt()
        fun have(m: Map<LocalDate, *>) = m.keys.count { it in first..last }
        return linkedMapOf(
            Need.DAYS to (minOf(span, EARLY_DAYS).toInt() to EARLY_DAYS.toInt()),
            Need.NIGHTS to (have(h.rhr) to need(90)),
            Need.STEP_DAYS to (have(h.wornSteps) to need(90)),
            Need.SRI_WEEKS to (weeklySri(h.nights.filterKeys { it in first..last }, last).size to need(8)),
            Need.SLEEPS to (have(h.nights) to need(90)),
        )
    }

    private val SHORT_OF = mapOf(
        Need.DAYS to "bioage_too_early", Need.NIGHTS to "bioage_few_nights", Need.STEP_DAYS to "bioage_few_step_days",
        Need.SRI_WEEKS to "bioage_few_weeks", Need.SLEEPS to "bioage_few_sleeps",
    )

    /**
     * The estimate as of [asOf], from the [WINDOW_DAYS] complete days before it. With under
     * [WINDOW_DAYS] of data but at least [EARLY_DAYS] it is "early": the rules scale to the days
     * there are and the range widens.
     */
    public fun asOf(asOf: LocalDate, dob: LocalDate?, sex: String?, h: History): Card<Estimate> {
        if (dob == null || (sex != "male" && sex != "female")) return withheld("bioage_needs_profile")
        val age = between(dob, asOf) / 365.2425
        if (age < 20 || age >= 80) return withheld("bioage_age_range")
        needs(asOf, h).entries.firstOrNull { (_, n) -> n.first < n.second }?.let { return withheld(SHORT_OF.getValue(it.key)) }
        val inputs = figures(asOf, WINDOW_DAYS, h).inputs(age, sex) ?: return withheld("bioage_too_early")
        val span = between(h.since(asOf.minusDays(WINDOW_DAYS), asOf.minusDays(1))!!, asOf)
        return Card.Shown(estimate(inputs, early = span < WINDOW_DAYS))
    }

    /**
     * The age the last [RECENT_DAYS] alone would give, were they kept up: [firm]'s formula over their
     * figures, always with the early range. Null while they are most of what [firm] is made of (under
     * eight weeks of data), or with under half of their nights or worn days, or fewer than 2 SRIs.
     */
    public fun recent(asOf: LocalDate, firm: Estimate, h: History): Estimate? {
        val last = asOf.minusDays(1)
        val first = asOf.minusDays(RECENT_DAYS)
        val since = h.since(asOf.minusDays(WINDOW_DAYS), last) ?: return null
        fun few(m: Map<LocalDate, *>) = m.keys.count { it in first..last } < RECENT_DAYS / 2
        if (between(since, asOf) < 2 * RECENT_DAYS || few(h.rhr) || few(h.wornSteps) || few(h.nights)) return null
        if (weeklySri(h.nights.filterKeys { it in first..last }, last).size < 2) return null
        return figures(asOf, RECENT_DAYS, h).inputs(firm.chronological, firm.inputs.sex)?.let { estimate(it, early = true) }
    }
}
