package app.strap.ui.biology

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.strap.integrations.Covering
import app.strap.integrations.GymSession
import app.strap.ui.components.IconCircle
import app.strap.ui.components.RidgeCard
import app.strap.ui.components.SectionTitle
import app.strap.ui.components.Subtle
import app.strap.ui.components.ValueLabels
import app.strap.ui.components.bar
import app.strap.ui.components.scrub
import app.strap.ui.theme.LocalMetricColors
import app.strap.ui.theme.LocalRidgeColors
import app.strap.ui.theme.RidgeType
import strap.science.BioAge
import strap.science.BioAge.Term
import strap.science.Sports
import strap.science.Workout
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM")
private val WEEKDAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM")

/** One habit: its weeks against the target, what each figure does to the age, and what was counted. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HabitSheet(t: Term, d: BiologyData, showAge: Boolean, onSleep: () -> Unit, onGym: (GymSession) -> Unit, onWorkout: (Workout) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = LocalRidgeColors.current.surface1, shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            HabitDetail(t, d, showAge, onSleep = { onDismiss(); onSleep() }, onGym = { onDismiss(); onGym(it) }, onWorkout = { onDismiss(); onWorkout(it) })
        }
    }
}

@Composable
internal fun ColumnScope.HabitDetail(t: Term, d: BiologyData, showAge: Boolean, onSleep: () -> Unit, onGym: (GymSession) -> Unit, onWorkout: (Workout) -> Unit) {
    val l = look(t, LocalMetricColors.current)
    val now = d.now(t)
    val was = d.sixMonths.of(t).takeIf { d.compares(t) }
    Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconCircle(l.icon, l.tone.container, l.tone.accent, size = 36.dp, iconSize = 18.dp)
        Text(l.title, style = RidgeType.sheetTitle, modifier = Modifier.padding(start = 12.dp))
    }
    Row(Modifier.padding(start = 4.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        now?.let { Column { Text(l.format(it), style = RidgeType.cardValue); Subtle(if (was != null) "last 4 weeks" else "so far", style = RidgeType.caption) } }
        was?.let {
            Column {
                Text(l.format(it), style = RidgeType.cardValue, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Subtle("six months", style = RidgeType.caption)
            }
        }
    }
    SectionTitle("Week by week")
    RidgeCard { WeekChart(t, l, d) }
    if (showAge && d.age != null && now != null) {
        SectionTitle("What it does to your age")
        RidgeCard {
            EffectChart(t, l, d, now, was)
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            val a = d.effect(t, now)!!
            val b = was?.let { d.effect(t, it) }
            Text(buildAnnotatedString {
                withStyle(SpanStyle(color = effectColor(a))) { append(effectText(a)) }
                when {
                    b == null -> append(".")
                    effectText(a) == effectText(b) -> append(", over four weeks and six months alike.")
                    else -> {
                        append(" at your last 4 weeks. Over six months it ")
                        withStyle(SpanStyle(color = effectColor(b))) { append(effectText(b).replaceFirstChar(Char::lowercase)) }
                        append(".")
                    }
                }
            }, style = RidgeType.body)
            Text(tip(t, now), style = RidgeType.body, color = muted)
        }
    }
    SectionTitle("What counts")
    RidgeCard(spacing = 0.dp) {
        Subtle(counted(t))
        if (t == Term.STRENGTH && d.strength.isNotEmpty()) Subtle("The last 4 weeks", Modifier.padding(top = 12.dp, bottom = 6.dp), RidgeType.caption)
        if (t == Term.STRENGTH) d.strength.forEach { s -> Hairline(); StrengthRow(s, d.day) { s.gym?.let(onGym) ?: s.workout?.let(onWorkout) } }
    }
    if (t == Term.REGULARITY || t == Term.SHORT_SLEEP) TextButton(onClick = onSleep, modifier = Modifier.align(Alignment.End)) { Text("Open Sleep") }
}

private fun counted(t: Term): String = when (t) {
    Term.STEPS -> "The day's steps, on days the strap saw at least 10 hours of your waking time."
    Term.REGULARITY -> "How alike your sleep and wake times are from one day to the next, 0 to 100, over each week."
    Term.SHORT_SLEEP -> "Your main night; naps are left out."
    Term.STRENGTH -> "openGym sessions from start to end, rests included, without their cardio sets, and strength or core workouts outside them."
    Term.RESTING_HR, Term.VO2MAX -> "The lowest five minutes of each night; the middle one of them all."
}

@Composable
private fun StrengthRow(s: Covering.Strength, today: LocalDate, onOpen: () -> Unit) {
    val day = s.start.atZone(ZoneId.systemDefault()).toLocalDate()
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onOpen).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(s.gym?.let { it.name ?: "Gym session" } ?: Sports.label(s.workout!!.sport), style = RidgeType.rowTitle)
            val source = when { s.gym != null -> "openGym"; s.workout!!.origin == Workout.Origin.ADDED -> "added by you"; else -> "Helio Strap" }
            Subtle(day.format(WEEKDAY) + " · $source" + if (day == today) " · counts from tomorrow" else "", style = RidgeType.caption)
        }
        Text("${s.minutes.roundToInt()} min", style = RidgeType.rowTitle)
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * The habit's weeks, oldest left, the last four in full colour and the target shaded. Amounts (steps,
 * strength) are bars from zero; the rest never come near zero, so they are a line over their own range.
 */
@Composable
private fun WeekChart(t: Term, l: HabitLook, d: BiologyData) {
    val values = d.weekly.getValue(t)
    val first = values.indexOfFirst { it != null }
    if (first < 0) return Subtle("No full week yet.")
    // From the first week there is, but never so few that a bar fills the card.
    val shown = values.drop(minOf(first, values.size - 8))
    val bars = t == Term.STEPS || t == Term.STRENGTH
    val target = BioAge.target(t)
    val good = LocalRidgeColors.current.good
    val grid = LocalRidgeColors.current.surface3
    val card = LocalRidgeColors.current.card
    var scrub by remember { mutableStateOf<Float?>(null) }
    val selected = scrub?.let { (it * shown.size).toInt().coerceIn(0, shown.lastIndex) }
    fun starts(i: Int) = d.day.minusWeeks((shown.size - i).toLong())
    val unit = { v: Double -> if (t == Term.STRENGTH) "${v.roundToInt()} min" else l.format(v) }
    Column {
        ValueLabels(selected?.let { i -> "Week of ${starts(i).format(DAY)} · ${shown[i]?.let(unit) ?: "no data"}" }, null, null)
        Spacer(
            Modifier.fillMaxWidth().height(130.dp).scrub { scrub = it }.drawWithCache {
                val seen = shown.filterNotNull()
                val lo = if (bars) 0.0 else minOf(seen.min(), target?.low ?: seen.min()).let { it - (l.max - l.min) * 0.06 }
                val hi = maxOf(seen.max(), target?.low ?: 0.0).let { if (bars) it * 1.08 else it + (l.max - l.min) * 0.06 }.coerceAtLeast(lo + 1e-6)
                fun y(v: Double) = size.height - ((v - lo) / (hi - lo)).toFloat().coerceIn(0f, 1f) * size.height
                val slot = size.width / shown.size
                val w = minOf(slot * 0.72f, 24.dp.toPx())
                fun x(i: Int) = i * slot + slot / 2
                fun alpha(i: Int) = if (selected != null) (if (i == selected) 1f else 0.35f) else if (i >= shown.size - 4) 1f else 0.45f
                onDrawBehind {
                    target?.let { drawRect(good.copy(alpha = 0.13f), Offset(0f, y(it.high ?: hi)), Size(size.width, (y(it.low) - y(it.high ?: hi)).coerceAtLeast(1.dp.toPx()))) }
                    if (bars) shown.forEachIndexed { i, v -> if (v != null && v > 0) bar(l.tone.accent.copy(alpha = alpha(i)), x(i) - w / 2, y(v), w, size.height) }
                    else {
                        shown.zipWithNext().forEachIndexed { i, (a, b) ->
                            if (a != null && b != null) drawLine(l.tone.accent.copy(alpha = 0.45f), Offset(x(i), y(a)), Offset(x(i + 1), y(b)), 1.8.dp.toPx(), StrokeCap.Round)
                        }
                        shown.forEachIndexed { i, v ->
                            if (v == null) return@forEachIndexed
                            drawCircle(card, 4.5.dp.toPx(), Offset(x(i), y(v)))
                            drawCircle(l.tone.accent.copy(alpha = alpha(i)), 3.5.dp.toPx(), Offset(x(i), y(v)))
                        }
                    }
                    drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
                }
            },
        )
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Subtle(starts(0).format(DAY), Modifier.weight(1f), RidgeType.caption)
            Subtle("last week", style = RidgeType.caption)
        }
        target?.let {
            val text = when (t) {
                Term.STEPS -> "8,000 to 10,000 a day"
                Term.REGULARITY -> "85 or more"
                Term.SHORT_SLEEP -> "at least 6h 30m"
                else -> "40 minutes a week or more"
            }
            Subtle("Shaded: the target, $text.", Modifier.padding(top = 6.dp), RidgeType.caption)
        }
    }
}

/** What each figure would do to the age, years off upwards: where the last four weeks stand, and the six months. */
@Composable
private fun EffectChart(t: Term, l: HabitLook, d: BiologyData, now: Double, was: Double?) {
    val grid = LocalRidgeColors.current.surface4
    val text = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val card = LocalRidgeColors.current.card
    val min = minOf(l.min, now, was ?: now)
    val max = maxOf(l.max, now, was ?: now)
    val curve = remember(t, d) { (0..100).map { i -> (min + (max - min) * i / 100).let { it to d.effect(t, it)!! } } }
    Column {
        Subtle("years off your age ↑", style = RidgeType.caption)
        Spacer(
            Modifier.fillMaxWidth().padding(vertical = 6.dp).height(110.dp).drawWithCache {
                val lo = minOf(curve.minOf { it.second }, 0.0)
                val hi = maxOf(curve.maxOf { it.second }, 0.0).coerceAtLeast(lo + 1e-6)
                val pad = 8.dp.toPx()
                fun x(v: Double) = pad + ((v - min) / (max - min)).toFloat() * (size.width - 2 * pad)
                fun y(years: Double) = pad + ((years - lo) / (hi - lo)).toFloat() * (size.height - 2 * pad)
                val line = Path().apply { curve.forEachIndexed { i, (v, e) -> if (i == 0) moveTo(x(v), y(e)) else lineTo(x(v), y(e)) } }
                onDrawBehind {
                    drawLine(grid, Offset(0f, y(0.0)), Offset(size.width, y(0.0)), 1.dp.toPx())
                    drawPath(line, l.tone.accent, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
                    fun dot(v: Double, color: Color, radius: Float) = Offset(x(v), y(d.effect(t, v)!!)).let { drawCircle(card, radius + 2.dp.toPx(), it); drawCircle(color, radius, it) }
                    was?.let { dot(it, muted, 4.5.dp.toPx()) }
                    dot(now, text, 6.dp.toPx())
                }
            },
        )
        Row(Modifier.fillMaxWidth()) {
            Subtle(l.format(min), Modifier.weight(1f), RidgeType.caption)
            Subtle(l.format(max), style = RidgeType.caption)
        }
        Subtle("The level line is no effect" + if (was != null) "; the bright dot is your last 4 weeks, the grey one six months." else "; the dot is you.", Modifier.padding(top = 6.dp), RidgeType.caption)
    }
}
