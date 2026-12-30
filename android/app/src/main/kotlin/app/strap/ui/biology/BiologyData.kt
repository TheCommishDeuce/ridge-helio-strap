package app.strap.ui.biology

import app.strap.api.Reader
import app.strap.integrations.Covering
import app.strap.sync.Owner
import app.strap.ui.settings.Units
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import strap.science.BioAge
import strap.science.BioAge.Term
import strap.science.Card
import strap.science.shown
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/** The habits Biology shows, in their standing order. */
internal val HABITS = listOf(Term.STEPS, Term.REGULARITY, Term.SHORT_SLEEP, Term.STRENGTH, Term.RESTING_HR)

/** Weeks a habit's sheet draws: about the six months the age is made of. */
internal const val SHEET_WEEKS = 26

/** Days a body signal's present is averaged over, and the days before them it is held against. */
internal const val SIGNAL_DAYS = 30L
internal const val SIGNAL_USUAL_DAYS = 90L

/** Everything the tab shows, as of the morning of [day]. */
internal class BiologyData(
    val day: LocalDate,
    /** The six-month age; null when [withheld] says why, or [needs] what is missing. */
    val age: BioAge.Estimate?,
    val withheld: Card.Withheld?,
    val needs: Map<BioAge.Need, Pair<Int, Int>>,
    /** The age the last four weeks would give (D55); null when they are too thin, or most of what there is. */
    val recentAge: BioAge.Estimate?,
    val sixMonths: BioAge.Figures,
    val fourWeeks: BioAge.Figures,
    val weekly: Map<Term, List<Double?>>,
    /** What counts as strength training from the last four weeks, newest first; today's counts from tomorrow. */
    val strength: List<Covering.Strength>,
    val signals: List<Signal>,
) {
    /** Whether [t]'s last four weeks can be told from the whole: they have a figure, and there are at least as many weeks before them. */
    fun compares(t: Term): Boolean = fourWeeks.of(t) != null && weekly.getValue(t).count { it != null } >= 8

    /** [t]'s figure as it stands: the last four weeks', or all there is. */
    fun now(t: Term): Double? = if (compares(t)) fourWeeks.of(t) else sixMonths.of(t)

    /** Years [t] moves the age with its figure at [value]; null without an age. */
    fun effect(t: Term, value: Double): Double? = age?.let { BioAge.estimate(it.inputs.with(t, value)).part(t)?.shown }

    /** What the age would drop with [t] at its best, from where the habits stand now. */
    fun gain(t: Term): Double = age?.let { a -> BioAge.gain(HABITS.fold(a.inputs) { i, h -> now(h)?.let { i.with(h, it) } ?: i }, t) } ?: 0.0
}

/** A body signal that is no habit: its present and how it has moved. */
internal class Signal(
    val kind: Kind,
    val now: Double,
    /** The change against [usual] (weight: the weigh-in at [since]); null while there is nothing to hold it against. */
    val usual: Double?,
    val since: LocalDate?,
    /** Weekly averages (weight: the weigh-ins), oldest first. */
    val course: List<Double>,
    /** The daily rows its chart opens on; null for weight. */
    val daily: Map<LocalDate, Double>?,
    /** What the figures are in: the [kind]'s own unit, or the weight's as shown. */
    val unit: String = kind.unit,
) {
    /** [steady]: a change under this share of the usual is none. [higherBetter]: null when neither way is. */
    enum class Kind(val label: String, val unit: String, val decimals: Int, val steady: Double, val higherBetter: Boolean?, val metric: String?) {
        HRV("Heart rate variability", "ms", 0, 0.04, true, "hrv_sleep_avg"),
        VO2MAX("VO₂max, estimated", "", 1, 0.02, true, "vo2max_estimate"),
        WEIGHT("Weight", "kg", 1, 0.005, null, null),
        BREATHING("Breathing rate asleep", "rpm", 1, 0.03, null, "respiratory_rate_sleep"),
        SPO2("Blood oxygen asleep", "%", 0, 0.01, true, "spo2_overnight");

        fun format(v: Double) = "%.${decimals}f".format(java.util.Locale.ROOT, v)
    }

    fun withUnit(v: Double) = if (unit.isEmpty()) kind.format(v) else "${kind.format(v)} $unit"

    /** Between the figures as shown, so the row adds up. */
    val change: Double? get() = usual?.let { kind.format(now).toDouble() - kind.format(it).toDouble() }
    val steady: Boolean get() = usual != null && (abs(now - usual) < kind.steady * usual || kind.format(now) == kind.format(usual))
}

/** The [kind]'s last [SIGNAL_DAYS] days against the [SIGNAL_USUAL_DAYS] before them; null without a recent value. */
internal fun signal(kind: Signal.Kind, rows: Map<LocalDate, Double>, today: LocalDate): Signal? {
    val split = today.minusDays(SIGNAL_DAYS)
    val first = split.minusDays(SIGNAL_USUAL_DAYS)
    val now = rows.filterKeys { it > split && it <= today }.values
    if (now.isEmpty()) return null
    val before = rows.filterKeys { it > first && it <= split }.values
    val weeks = rows.filterKeys { it > first && it <= today }.entries.groupBy { ChronoUnit.DAYS.between(it.key, today) / 7 }.toSortedMap(reverseOrder())
    // Under two weeks before them says little about a usual.
    return Signal(kind, now.average(), before.takeIf { it.size >= 14 }?.average(), null, weeks.values.map { w -> w.map { it.value }.average() }, rows)
}

/** The last weigh-in, in [units], against the one about three months before it (the first, when there is no older one). */
internal fun weightSignal(weights: List<Pair<LocalDate, Double>>, units: Units = Units.METRIC): Signal? {
    val sorted = weights.sortedBy { it.first }.map { (day, kg) -> day to units.weight(kg) }
    val (day, now) = sorted.lastOrNull() ?: return null
    val then = sorted.lastOrNull { it.first <= day.minusDays(SIGNAL_USUAL_DAYS) } ?: sorted.first().takeIf { it.first < day }
    return Signal(Signal.Kind.WEIGHT, now, then?.second, then?.first, sorted.filter { then == null || it.first >= then.first }.map { it.second }, null, units.weightUnit)
}

internal suspend fun loadBiology(api: Reader, owner: Owner, today: LocalDate, units: Units): BiologyData {
    val profile = owner.profile()
    val zone = ZoneId.systemDefault()
    val from = today.minusDays(maxOf(BioAge.WINDOW_DAYS, SHEET_WEEKS * 7L))
    suspend fun rows(metric: String) = api.daily(metric, from, today)
    suspend fun values(metric: String) = rows(metric).associate { it.day to it.value }
    // A step day counts when the strap saw 10 h of the waking day.
    val worn = rows("cardio_load").filter { (it.flags["hr_minutes"]?.jsonPrimitive?.intOrNull ?: 0) >= BioAge.WORN_MINUTES }.mapTo(HashSet()) { it.day }
    val strength = Covering.strength(api.workoutList(from, today), api.gymSessions(from, today))
    val history = BioAge.History(
        rhr = values("rhr_daily"),
        wornSteps = values("steps_total").filterKeys { it in worn },
        nights = rows("sleep_health_score_4dim").mapNotNull { r ->
            r.flags["tst_min"]?.jsonPrimitive?.doubleOrNull?.let { r.day to BioAge.NightRow(it, r.flags["sri"]?.jsonPrimitive?.doubleOrNull) }
        }.toMap(),
        strengthMin = Covering.byDay(strength, zone),
    )
    val card = BioAge.asOf(today, profile?.dob, profile?.sex, history)
    val firm = card.shown
    val recentFrom = today.minusDays(BioAge.RECENT_DAYS)
    return BiologyData(
        day = today,
        age = firm,
        withheld = card as? Card.Withheld,
        needs = BioAge.needs(today, history),
        recentAge = firm?.let { BioAge.recent(today, it, history) },
        sixMonths = BioAge.figures(today, BioAge.WINDOW_DAYS, history),
        fourWeeks = BioAge.figures(today, BioAge.RECENT_DAYS, history),
        weekly = HABITS.associateWith { BioAge.weekly(today, SHEET_WEEKS, it, history) },
        strength = strength.filter { s -> s.start.atZone(zone).toLocalDate().let { it >= recentFrom } },
        signals = Signal.Kind.entries.mapNotNull { k ->
            if (k.metric != null) signal(k, values(k.metric), today)
            else weightSignal(owner.weights().map { it.ts.atZone(zone).toLocalDate() to it.kg.toDouble() }, units)
        },
    )
}

// ── in words ─────────────────────────────────────────────────────────────────

/** Years as a person would say them: "half a year", "1 year", "1½ years"; null when too few to name. */
internal fun yearsText(years: Double): String? {
    val halves = (abs(years) * 2).roundToInt()
    return when {
        halves == 0 -> null
        halves == 1 -> "half a year"
        halves == 2 -> "1 year"
        halves % 2 == 0 -> "${halves / 2} years"
        else -> "${halves / 2}½ years"
    }
}

/** What a habit does to the shown age. */
internal fun effectText(shown: Double): String = yearsText(shown)?.let { if (shown > 0) "Adds $it" else "Takes off $it" } ?: "Barely moves it"

/** "About 2 years younger", or "About your age". */
internal fun versusText(e: BioAge.Estimate): String {
    val d = (e.age - e.chronological).roundToInt()
    return if (d == 0) "About your age" else "About ${abs(d)} ${if (abs(d) == 1) "year" else "years"} ${if (d < 0) "younger" else "older"}"
}

/** Where the last four weeks lead, set against the six months. */
internal fun headingText(recent: BioAge.Estimate, firm: BioAge.Estimate): String {
    val d = recent.age - firm.age
    val amount = yearsText(d) ?: return "You are holding steady."
    return "Keep them up and your age moves about $amount ${if (d < 0) "down" else "up"}."
}
