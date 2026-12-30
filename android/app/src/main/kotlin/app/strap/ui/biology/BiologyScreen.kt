package app.strap.ui.biology

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.strap.api.ApiException
import app.strap.api.Reader
import app.strap.integrations.GymSession
import app.strap.sync.Owner
import app.strap.ui.Loading
import app.strap.ui.components.Bar
import app.strap.ui.components.DailyChartSheet
import app.strap.ui.components.IconCircle
import app.strap.ui.components.InfoButton
import app.strap.ui.components.Infos
import app.strap.ui.components.InsightCard
import app.strap.ui.components.RidgeCard
import app.strap.ui.components.SectionTitle
import app.strap.ui.components.Sparkline
import app.strap.ui.components.Subtle
import app.strap.ui.components.hm
import app.strap.ui.settings.LocalShown
import app.strap.ui.settings.LocalUnits
import app.strap.ui.settings.Metric
import app.strap.ui.theme.LocalMetricColors
import app.strap.ui.theme.LocalRidgeColors
import app.strap.ui.theme.MetricColors
import app.strap.ui.theme.MetricTone
import app.strap.ui.theme.RidgeType
import strap.science.BioAge
import strap.science.BioAge.Term
import strap.science.Workout
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Gains under this many years are not worth naming: they would round to nothing. */
private const val WORTH_NAMING = 0.25

/** How a habit is drawn: its name, colours, the scale its track spans, and how to print its figure. */
internal class HabitLook(val icon: ImageVector, val tone: MetricTone, val title: String, val min: Double, val max: Double, val format: (Double) -> String)

internal fun look(t: Term, c: MetricColors): HabitLook = when (t) {
    Term.STEPS -> HabitLook(Icons.AutoMirrored.Rounded.DirectionsWalk, c.stepsTone, "Steps", 2000.0, 14_000.0) { "%,d".format((it / 10).roundToInt() * 10) }
    Term.REGULARITY -> HabitLook(Icons.Rounded.Schedule, c.sleepTone, "Sleep regularity", 50.0, 100.0) { "${it.roundToInt()}" }
    Term.SHORT_SLEEP -> HabitLook(Icons.Rounded.Bedtime, c.sleepTone, "Time asleep", 270.0, 540.0, ::hm)
    Term.STRENGTH -> HabitLook(Icons.Rounded.FitnessCenter, c.strainTone, "Strength training", 0.0, 200.0) { "${it.roundToInt()} min/wk" }
    Term.RESTING_HR, Term.VO2MAX -> HabitLook(Icons.Rounded.FavoriteBorder, c.heartTone, "Resting heart rate", 35.0, 85.0) { "${it.roundToInt()} bpm" }
}

/** What to do about a habit whose figure is [now]. */
internal fun tip(t: Term, now: Double?): String = when (t) {
    Term.STEPS -> {
        val more = now?.let { ((BioAge.target(t)!!.best - it) / 100).roundToInt() * 100 } ?: 0
        if (more > 0) "About ${"%,d".format(more)} more a day, a walk of ${maxOf(5, (more / 500.0).roundToInt() * 5)} minutes." else "You have all of it: more than about 9,000 a day adds little."
    }
    Term.REGULARITY ->
        if ((now ?: 0.0) >= BioAge.target(t)!!.best) "You have all of it: keep going to bed and getting up within the same hour."
        else "Go to bed and get up within the same hour, weekends too."
    Term.SHORT_SLEEP -> {
        val more = now?.let { ceil((BioAge.target(t)!!.low - it) / 5).toInt() * 5 } ?: 0
        if (more > 0) "About $more more minutes a night. From 6h 30m on it adds nothing." else "At or over 6h 30m it adds nothing, and more doesn't take years off."
    }
    Term.STRENGTH -> {
        val target = BioAge.target(t)!!
        val more = "past about 100 minutes a week, more adds nothing and takes nothing away."
        when {
            (now ?: 0.0) < target.low -> "One session of about 40 minutes a week earns most of it, two a little more."
            now!! < target.best -> "You have most of it: $more"
            else -> "You have all of it: $more"
        }
    }
    Term.RESTING_HR, Term.VO2MAX -> "It follows the others: it falls with fitness and good sleep, so it has no target of its own."
}

private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM")

/**
 * Biology (spec/02 §2.11, D36, D55): biological age over six months beside what the last four weeks
 * would give, the habit with most to gain, each habit now against six months and its target, and the
 * body signals that are no habits. Without an age the rest still shows.
 */
@Composable
fun BiologyScreen(api: Reader, owner: Owner, refreshKey: Any?, onSleep: () -> Unit, onGym: (GymSession) -> Unit, onWorkout: (Workout) -> Unit) {
    var data by remember { mutableStateOf<BiologyData?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val units = LocalUnits.current
    LaunchedEffect(refreshKey, units) {
        try {
            data = loadBiology(api, owner, LocalDate.now(), units)
            error = null
        } catch (e: ApiException) {
            error = e.message
        }
    }
    val d = data ?: return Loading(error)
    val c = LocalMetricColors.current
    var open by rememberSaveable { mutableStateOf<Term?>(null) }
    var chart by remember { mutableStateOf<Signal?>(null) }
    val showAge = LocalShown.current.metric(Metric.BIO_AGE)
    open?.let { t -> HabitSheet(t, d, showAge, onSleep, onGym, onWorkout) { open = null } }
    chart?.let { s -> s.daily?.let { DailyChartSheet(s.kind.label, s.unit, it, d.day, signalColor(s.kind, c), s.kind::format) { chart = null } } }
    val habits = HABITS.filter { d.now(it) != null }.let { l -> if (showAge) l.sortedByDescending(d::gain) else l }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (showAge) {
            item { d.age?.let { AgeCard(it, d.recentAge) } ?: MissingCard(d) }
            habits.firstOrNull()?.takeIf { d.gain(it) >= WORTH_NAMING }?.let { t ->
                item {
                    val l = look(t, c)
                    InsightCard(l.icon, l.tone, "Most to gain: ${l.title.lowercase()}", "Up to ${yearsText(d.gain(t))}. ${tip(t, d.now(t))}") { open = t }
                }
            }
        }
        if (habits.isNotEmpty()) {
            item { SectionTitle("Habits") }
            item {
                RidgeCard(spacing = 0.dp) {
                    Legend(habits.any(d::compares))
                    habits.forEach { t -> HabitRow(t, d, showAge) { open = t } }
                }
            }
        }
        if (d.signals.isNotEmpty()) {
            item { SectionTitle("Body signals") }
            item {
                RidgeCard(spacing = 0.dp) {
                    Subtle("The last 30 days against the 3 months before", Modifier.padding(bottom = 4.dp), RidgeType.caption)
                    d.signals.forEachIndexed { i, s ->
                        if (i > 0) Hairline()
                        SignalRow(s, signalColor(s.kind, c)) { chart = s }
                    }
                }
            }
        }
        if (habits.isEmpty() && d.signals.isEmpty() && !showAge) item { RidgeCard { Subtle("Nothing yet: wear the strap for a night and a day.") } }
    }
}

private fun signalColor(k: Signal.Kind, c: MetricColors): Color = when (k) {
    Signal.Kind.HRV, Signal.Kind.BREATHING -> c.sleep
    Signal.Kind.VO2MAX -> c.recovery
    Signal.Kind.WEIGHT -> c.strain
    Signal.Kind.SPO2 -> c.steps
}

@Composable
internal fun Hairline() = Box(Modifier.fillMaxWidth().height(1.dp).background(LocalRidgeColors.current.surface3))

// ── the age ──────────────────────────────────────────────────────────────────

@Composable
private fun AgeCard(age: BioAge.Estimate, recent: BioAge.Estimate?) {
    val r = LocalRidgeColors.current
    val tone = if (age.age - age.chronological < 0.5) r.zoneGreen else r.zoneYellow
    RidgeCard(spacing = 6.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Subtle("Biological age · " + if (age.early) "early estimate" else "last six months", Modifier.weight(1f), RidgeType.caption)
            InfoButton(Infos.bioAge, Modifier.size(24.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(range(age), style = RidgeType.bigNumber, modifier = Modifier.weight(1f))
            Text(versusText(age), style = RidgeType.label, color = tone,
                modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(tone.copy(alpha = 0.16f)).padding(horizontal = 12.dp, vertical = 4.dp))
        }
        AgeScale(age, recent)
        when {
            recent != null -> Text(buildAnnotatedString {
                withStyle(SpanStyle(color = recentColor(age, recent))) { append("● ") }
                withStyle(SpanStyle(fontWeight = RidgeType.label.fontWeight)) { append("Last 4 weeks: ${range(recent)}. ") }
                withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) { append(headingText(recent, age)) }
            }, style = RidgeType.body, modifier = Modifier.padding(top = 4.dp))
            age.early -> Subtle("From the weeks there are so far; it firms up over six months of wear.", Modifier.padding(top = 4.dp))
        }
    }
}

private fun range(e: BioAge.Estimate) = "${e.low.roundToInt()}–${e.high.roundToInt()}"

/** Green when the last four weeks hold or lower the age, yellow when they raise it. */
@Composable
private fun recentColor(age: BioAge.Estimate, recent: BioAge.Estimate): Color =
    LocalRidgeColors.current.let { if (yearsText(recent.age - age.age) == null || recent.age < age.age) it.good else it.warn }

/** Both ages as ranges over the years, the owner's own age as a dashed line through them. */
@Composable
private fun AgeScale(age: BioAge.Estimate, recent: BioAge.Estimate?) {
    val text = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val card = LocalRidgeColors.current.card
    val lead = recent?.let { recentColor(age, it) }
    val measurer = rememberTextMeasurer()
    val style = RidgeType.caption.copy(color = muted)
    Spacer(
        Modifier.fillMaxWidth().padding(top = 8.dp).height(if (recent != null) 84.dp else 62.dp).drawWithCache {
            val all = listOfNotNull(age, recent)
            val lo = floor(minOf(all.minOf { it.low }, age.chronological - 3)) - 1
            val hi = ceil(maxOf(all.maxOf { it.high }, age.chronological + 3)) + 1
            fun x(v: Double) = ((v - lo) / (hi - lo)).toFloat() * size.width
            val you = measurer.measure("your age, ${age.chronological.toInt()}", style)
            val step = if (hi - lo > 12) 4 else 2
            val ticks = generateSequence((ceil(lo / step) * step).toInt()) { it + step }.takeWhile { it <= hi }.map { it to measurer.measure("$it", style) }.toList()
            val top = you.size.height + 4.dp.toPx()
            val bar = 12.dp.toPx()
            val rows = all.mapIndexed { i, e -> e to top + 4.dp.toPx() + i * (bar + 8.dp.toPx()) }
            val bottom = rows.last().second + bar + 4.dp.toPx()
            onDrawBehind {
                fun left(center: Float, width: Int) = (center - width / 2f).coerceIn(0f, size.width - width)
                val cx = x(age.chronological)
                drawText(you, topLeft = Offset(left(cx, you.size.width), 0f))
                rows.forEachIndexed { i, (e, y) ->
                    val color = if (i == 0) text else lead!!
                    drawRoundRect(color.copy(alpha = 0.24f), Offset(x(e.low), y), Size(x(e.high) - x(e.low), bar), CornerRadius(bar / 2))
                }
                drawLine(muted, Offset(cx, top), Offset(cx, bottom), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())))
                rows.forEachIndexed { i, (e, y) ->
                    drawCircle(card, 8.dp.toPx(), Offset(x(e.age), y + bar / 2))
                    drawCircle(if (i == 0) text else lead!!, 6.dp.toPx(), Offset(x(e.age), y + bar / 2))
                }
                ticks.forEach { (v, t) -> drawText(t, topLeft = Offset(left(x(v.toDouble()), t.size.width), bottom + 2.dp.toPx())) }
            }
        },
    )
}

/** Why there is no age: what the profile lacks, or how far each count is. */
@Composable
private fun MissingCard(d: BiologyData) {
    val r = LocalRidgeColors.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    RidgeCard {
        val counts = d.withheld?.reason !in setOf("bioage_needs_profile", "bioage_age_range")
        Text(if (counts) "Biological age needs more nights and days" else "Biological age", style = RidgeType.cardTitle)
        if (!counts) return@RidgeCard Subtle(d.withheld?.message ?: "Not computed yet.")
        // The nights of sleep are the same nights, unless some had no resting heart rate.
        d.needs.filter { (k, v) -> k != BioAge.Need.SLEEPS || v != d.needs[BioAge.Need.NIGHTS] }.forEach { (k, v) ->
            val (have, need) = v
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row {
                    Text(when (k) {
                        BioAge.Need.DAYS -> "Days since you started"
                        BioAge.Need.NIGHTS -> "Nights with a resting heart rate"
                        BioAge.Need.STEP_DAYS -> "Days worn for 10 hours"
                        BioAge.Need.SRI_WEEKS -> "Weeks with a sleep-regularity score"
                        BioAge.Need.SLEEPS -> "Nights of sleep"
                    }, style = RidgeType.body, modifier = Modifier.weight(1f))
                    Text("${minOf(have, need)} of $need", style = RidgeType.label, color = if (have >= need) r.good else muted)
                }
                Bar(have.toFloat() / need, LocalMetricColors.current.recovery)
            }
        }
    }
}

// ── the habits ───────────────────────────────────────────────────────────────

/** What the marks on the habits' tracks are. */
@Composable
private fun Legend(compares: Boolean) {
    val r = LocalRidgeColors.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        @Composable
        fun mark(label: String, shape: @Composable () -> Unit) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            shape()
            Subtle(label, style = RidgeType.caption)
        }
        mark(if (compares) "last 4 weeks" else "so far") { Box(Modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurface)) }
        if (compares) mark("six months") { Box(Modifier.size(2.dp, 11.dp).background(muted)) }
        mark("target") { Box(Modifier.size(14.dp, 6.dp).clip(CircleShape).background(r.good.copy(alpha = 0.35f))) }
    }
}

@Composable
private fun HabitRow(t: Term, d: BiologyData, showAge: Boolean, onOpen: () -> Unit) {
    val l = look(t, LocalMetricColors.current)
    val r = LocalRidgeColors.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val now = d.now(t) ?: return
    val was = d.sixMonths.of(t).takeIf { d.compares(t) }
    val target = BioAge.target(t)
    val effect = if (showAge) d.effect(t, now) else null
    val rest = when {
        target == null -> null
        effect != null && d.gain(t) >= WORTH_NAMING -> "${yearsText(d.gain(t))} to gain"
        now >= target.low -> "on target"
        else -> "under target"
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = "Show ${l.title.lowercase()}", onClick = onOpen).padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconCircle(l.icon, l.tone.container, l.tone.accent, size = 36.dp, iconSize = 18.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(l.title, style = RidgeType.rowTitle)
                Text(buildAnnotatedString {
                    effect?.let { e -> withStyle(SpanStyle(color = effectColor(e))) { append(effectText(e)) } }
                    rest?.let { append(if (effect != null) " · $it" else it.replaceFirstChar(Char::uppercase)) }
                }, style = RidgeType.caption, color = muted)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(l.format(now), style = RidgeType.rowTitle)
                was?.let { Subtle("was ${l.format(it).substringBefore(" min/wk").substringBefore(" bpm")}", style = RidgeType.caption) }
            }
        }
        HabitTrack(l, now, was, target, r.good)
    }
}

/** Green for years taken off, yellow for years added, muted for neither. */
@Composable
internal fun effectColor(shown: Double): Color = when {
    yearsText(shown) == null -> MaterialTheme.colorScheme.onSurfaceVariant
    shown < 0 -> LocalRidgeColors.current.good
    else -> LocalRidgeColors.current.warn
}

/** A habit on its own scale: the target shaded, a tick at six months, a dot where it stands now. */
@Composable
private fun HabitTrack(l: HabitLook, now: Double, was: Double?, target: BioAge.Target?, good: Color) {
    val r = LocalRidgeColors.current
    val tick = MaterialTheme.colorScheme.onSurfaceVariant
    Spacer(
        Modifier.fillMaxWidth().height(16.dp).drawWithCache {
            val pad = 8.dp.toPx()
            fun x(v: Double) = pad + ((v - l.min) / (l.max - l.min)).toFloat().coerceIn(0f, 1f) * (size.width - 2 * pad)
            val cy = size.height / 2
            onDrawBehind {
                drawRoundRect(r.surface3, Offset(0f, cy - 1.5.dp.toPx()), Size(size.width, 3.dp.toPx()), CornerRadius(1.5.dp.toPx()))
                target?.let {
                    val from = x(it.low)
                    val to = it.high?.let(::x) ?: size.width
                    drawRoundRect(good.copy(alpha = 0.35f), Offset(from, cy - 3.dp.toPx()), Size(to - from, 6.dp.toPx()), CornerRadius(3.dp.toPx()))
                }
                was?.let { drawRoundRect(tick, Offset(x(it) - 1.dp.toPx(), cy - 6.dp.toPx()), Size(2.dp.toPx(), 12.dp.toPx()), CornerRadius(1.dp.toPx())) }
                drawCircle(r.card, 8.dp.toPx(), Offset(x(now), cy))
                drawCircle(l.tone.accent, 5.5.dp.toPx(), Offset(x(now), cy))
            }
        },
    )
}

// ── the body signals ─────────────────────────────────────────────────────────

@Composable
private fun SignalRow(s: Signal, color: Color, onOpen: () -> Unit) {
    val r = LocalRidgeColors.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val change = s.change
    val (note, noteColor) = when {
        change == null -> "Too new to compare" to muted
        s.steady -> "Steady" to muted
        else -> {
            val by = (if (change > 0) "+" else "−") + s.withUnit(kotlin.math.abs(change))
            by + (s.since?.let { " since ${it.format(DAY)}" } ?: " on your usual ${s.kind.format(s.usual!!)}") to
                when { s.kind.higherBetter == null -> muted; s.kind.higherBetter == change > 0 -> r.good; else -> r.warn }
        }
    }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).let { if (s.daily != null) it.clickable(onClick = onOpen) else it }.padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(s.kind.label, style = RidgeType.rowTitle)
            Text(note, style = RidgeType.caption, color = noteColor)
        }
        Sparkline(s.course, color, Modifier.padding(start = 8.dp).width(64.dp), height = 26.dp)
        Text(s.withUnit(s.now), style = RidgeType.rowTitle, textAlign = TextAlign.End, modifier = Modifier.width(82.dp))
        // Weight has no chart to open: the journal keeps it.
        if (s.daily != null) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = muted, modifier = Modifier.padding(start = 2.dp).size(20.dp))
        else Spacer(Modifier.width(22.dp))
    }
}
