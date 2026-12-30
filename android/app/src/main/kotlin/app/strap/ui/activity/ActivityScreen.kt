package app.strap.ui.activity

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.strap.api.ApiException
import app.strap.api.Reader
import app.strap.integrations.Covering
import app.strap.integrations.GymSession
import app.strap.integrations.Track
import app.strap.ui.Loading
import app.strap.ui.components.Bar
import app.strap.ui.components.BandGauge
import app.strap.ui.components.CardHeader
import app.strap.ui.components.duration
import app.strap.ui.components.CardValue
import app.strap.ui.components.ConnectedButtons
import app.strap.ui.components.DailyBars
import app.strap.ui.components.DailyChartSheet
import app.strap.ui.components.Grouped
import app.strap.ui.components.IconCircle
import app.strap.ui.components.Infos
import app.strap.ui.components.ListRow
import app.strap.ui.components.MiniBars
import app.strap.ui.components.Note
import app.strap.ui.components.RidgeCard
import app.strap.ui.components.SectionTitle
import app.strap.ui.components.Sparkline
import app.strap.ui.components.Subtle
import app.strap.ui.components.Tile
import app.strap.ui.components.TileGrid
import app.strap.ui.components.trendNote
import app.strap.ui.components.clockOf
import app.strap.ui.settings.LocalUnits
import app.strap.ui.theme.LocalMetricColors
import app.strap.ui.theme.LocalRidgeColors
import app.strap.ui.theme.MetricColors
import app.strap.ui.theme.RidgeType
import app.strap.ui.today.loadRange
import app.strap.sync.DayStatus
import app.strap.ui.components.icon
import app.strap.ui.components.tone
import app.strap.ui.today.workoutLine
import strap.science.Card
import strap.science.DaySummary
import strap.science.Strain
import strap.science.Workout
import strap.science.shown
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** [summary] is one day's; the rest reaches from [from] to today. */
private class FitnessData(val summary: DaySummary, val daily: Map<String, Map<LocalDate, Double>>, val workouts: List<Workout>, val statuses: Map<LocalDate, DayStatus>,
    val gym: List<GymSession>, val from: LocalDate)

/** A chart the Fitness tab can pin: a daily metric, how it is drawn and printed. */
/** [higherBetter]: which way the metric's trend is good (null: neither, as load). */
private class Chart(val label: String, val metric: String, val unit: String, val bars: Boolean, val tone: (MetricColors) -> Color, val format: (Double) -> String,
    val higherBetter: Boolean?)

private val CHARTS: Map<String, Chart> = linkedMapOf(
    "active" to Chart("Active minutes", "mvpa_min", "min", true, { it.recovery }, { "${it.roundToInt()}" }, true),
    "vo2" to Chart("VO₂max", "vo2max_estimate", "ml/kg/min", false, { it.recovery }, { "%.1f".format(it) }, true),
    "rhr" to Chart("Resting HR", "rhr_daily", "bpm", false, { it.heart }, { "${it.roundToInt()}" }, false),
    "hrv" to Chart("HRV", "hrv_sleep_avg", "ms", false, { it.sleep }, { "${it.roundToInt()}" }, true),
    "load" to Chart("Daily cardio load", "cardio_load", "TRIMP", true, { it.strain }, { "${it.roundToInt()}" }, null),
    "steps" to Chart("Steps", "steps_total", "steps", true, { it.steps }, { "%,d".format(it.roundToInt()) }, true),
    "rr" to Chart("Breathing rate", "respiratory_rate_sleep", "rpm", false, { it.sleep }, { "%.1f".format(it) }, false),
    "spo2" to Chart("SpO₂", "spo2_overnight", "%", false, { it.steps }, { "${it.roundToInt()}" }, true),
)

private val DEFAULT_PINS = listOf("active", "vo2", "rhr", "hrv", "load", "steps")

private class PinStore(context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)

    fun load(): List<String> = prefs.getString("fitness_pins", null)?.split(',')?.filter { it in CHARTS } ?: DEFAULT_PINS

    fun save(pins: List<String>) = prefs.edit().putString("fitness_pins", pins.joinToString(",")).apply()
}

/**
 * Fitness (Bevel's layout): the week with what you did each day, the day's note, the
 * training load and the strap's PAI, the week's steps, charts you pin, and the workouts.
 */
/** "2 h 40 min", or "45 min" under an hour. */
private fun lengthOf(minutes: Long) = if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min" else "$minutes min"

/** Why the day's card for a pinned chart is withheld, for the charts the summary carries a card for. */
private fun withheldOn(chart: String, summary: DaySummary): strap.science.Card.Withheld? = when (chart) {
    "vo2" -> summary.vo2max as? strap.science.Card.Withheld
    else -> null
}

/** A withhold reason in the few words a half-width tile has room for; the chart's sheet has the whole message. */
private fun shortReason(w: strap.science.Card.Withheld): String = when (w.reason) {
    strap.science.Freshness.WEIGHT_STALE -> "Log a weight"
    strap.science.Freshness.PROFILE_INCOMPLETE -> "Complete your profile"
    strap.science.Freshness.NOT_DERIVED_YET -> "Not synced yet"
    else -> "Tap for why"
}

/** How long a day's short walks stay listed with Keep (D46). */
private const val WALKS_LISTED_DAYS = 7L

@Composable
fun ActivityScreen(api: Reader, refreshKey: Any?, onWorkout: (Workout) -> Unit, onGym: (GymSession) -> Unit, onTrack: (LocalDate, Long) -> Unit,
    day: LocalDate, onDay: (LocalDate) -> Unit, actions: SessionActions? = null, addNow: Boolean = false, onAddOpened: () -> Unit = {}) {
    var data by remember { mutableStateOf<FitnessData?>(null) }
    var hidden by remember { mutableStateOf<List<strap.science.SessionOverlay>>(emptyList()) }
    var walks by remember { mutableStateOf<List<strap.science.Workout>>(emptyList()) }
    var possible by remember { mutableStateOf<List<strap.science.PossibleWorkout>>(emptyList()) }
    var adding by remember { mutableStateOf<SessionEdit.Add?>(null) }
    LaunchedEffect(addNow) {
        if (addNow && actions != null) {
            adding = SessionEdit.Add(day)
            onAddOpened()
        }
    }
    var error by remember { mutableStateOf<String?>(null) }
    val today = LocalDate.now()
    // The shown day lives in the shell, so it survives a workout opened over Fitness (issue #4).
    val dayEpoch = day.toEpochDay()
    // The week strip shows the last 7 days, or a week around a day picked further back.
    val stripEnd = if (day > today.minusDays(7)) today else minOf(day.plusDays(3), today)
    val first = minOf(today.minusDays(29), stripEnd.minusDays(6))
    val context = LocalContext.current
    val store = remember { PinStore(context) }
    val pins = remember { mutableStateListOf<String>().apply { addAll(store.load()) } }
    var editing by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf<String?>(null) }
    // Dawarich is read on demand for the shown day (D42); its failure stays in its own card.
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var tracksError by remember { mutableStateOf<String?>(null) }
    // Opening Fitness is the other moment to ask openGym (D41); new sessions arrive through refreshKey.
    LaunchedEffect(Unit) { api.refreshGym() }
    LaunchedEffect(refreshKey, dayEpoch) {
        tracks = emptyList()
        tracksError = null
        try {
            tracks = api.tracks(day)
        } catch (e: ApiException) {
            tracksError = e.message
        }
    }
    LaunchedEffect(refreshKey, dayEpoch) { hidden = actions?.hidden?.invoke(day).orEmpty() }
    // Listed for a week, the time in which the owner might still say one was a workout (D46).
    LaunchedEffect(refreshKey, dayEpoch) { walks = if (day < today.minusDays(WALKS_LISTED_DAYS)) emptyList() else actions?.walks?.invoke(day).orEmpty() }
    // Offered for the same week (D51); after that, Add session still takes any window.
    LaunchedEffect(refreshKey, dayEpoch) { possible = if (day < today.minusDays(WALKS_LISTED_DAYS)) emptyList() else actions?.possible?.invoke(day).orEmpty() }
    LaunchedEffect(refreshKey, dayEpoch) {
        try {
            data = FitnessData(
                api.summary(day),
                CHARTS.values.map { it.metric }.distinct().associateWith { m -> api.daily(m, minOf(today.minusDays(41), day.minusDays(41)), today).associate { it.day to it.value } },
                api.workouts(first, today),
                api.statuses(stripEnd.minusDays(6), stripEnd),
                api.gymSessions(first, today),
                first,
            )
            error = null
        } catch (e: ApiException) {
            error = e.message
        }
    }
    // Loaded for another day, it still serves the days its workouts reach: only that day's summary waits.
    val d = data?.takeIf { it.summary.date == day || day >= it.from } ?: return Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
        WeekStrip(stripEnd, day, emptySet(), emptyMap()) { onDay(it) }
        Loading(error)
    }
    val summary = d.summary.takeIf { it.date == day }
    val c = LocalMetricColors.current
    val r = LocalRidgeColors.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val zone = ZoneId.systemDefault()
    val dayGym = d.gym.filter { it.start.atZone(zone).toLocalDate() == day }.sortedBy { it.start }
    // A strap workout inside an openGym session or a Dawarich track is that activity (D41, D44).
    val byDay = Covering.uncovered(d.workouts, Covering.gymWindows(d.gym)).groupBy { it.start.atZone(zone).toLocalDate() }
    val dayTrained = Covering.trained(tracks, byDay[day].orEmpty())
    val dayWorkouts = Covering.uncovered(byDay[day].orEmpty(), Covering.trackWindows(tracks))
    val activeDays = byDay.keys + d.gym.map { it.start.atZone(zone).toLocalDate() }
    val load = d.daily.getValue("cardio_load")
    val range = loadRange(load, day)
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { WeekStrip(stripEnd, day, activeDays, d.statuses) { onDay(it) } }
        item {
            val w = dayWorkouts.firstOrNull()
            val g = dayGym.firstOrNull()
            val t = dayTrained.firstOrNull()
            val units = LocalUnits.current
            val rangeLine = range?.let { " Your 7-day load is ${it.acute.roundToInt()}, ${it.words.lowercase()} (${it.low.roundToInt()}–${it.high.roundToInt()})." } ?: ""
            RidgeCard(spacing = 6.dp) {
                val status = d.statuses[day]?.takeIf { it != DayStatus.ACTIVE }
                val trained = w != null || g != null || t != null
                CardHeader(if (trained) "Workout done" else status?.label ?: "Rest day",
                    icon = if (trained) Icons.AutoMirrored.Rounded.DirectionsRun else status?.icon ?: Icons.AutoMirrored.Rounded.DirectionsWalk,
                    tone = if (!trained && status != null) status.tone() else c.strainTone)
                Text((when {
                    g != null -> "${g.name ?: "A gym session"}, ${java.time.Duration.between(g.start, g.end).toMinutes()} minutes in openGym."
                    t != null -> "A ${t.ownM?.let { units.shortDistance(it) + " " } ?: ""}${modeName(t).lowercase()}, ${duration(t.ownS / 60.0)}, from Dawarich."
                    w != null -> "A ${w.durationS / 60}-minute workout${w.avgHr?.let { " at an average of $it bpm" } ?: ""}."
                    else -> "No workout recorded on this day."
                }) + rangeLine, style = RidgeType.body, color = muted)
            }
        }
        item { SectionTitle("Training load") }
        item {
            val pai = summary?.pai?.shown
            val showPai = app.strap.ui.settings.LocalShown.current.metric(app.strap.ui.settings.Metric.PAI)
            TileGrid(listOfNotNull<@Composable (Modifier) -> Unit>(
                { m ->
                    Tile("Cardio load", range?.acute?.roundToInt()?.toString() ?: "—", m, "a day",
                        range?.let { Note(it.words, if (it.words == "In range") r.zoneGreen else if (it.words == "Load spike") r.zoneRed else muted) } ?: Note("needs 28 days", muted)) {
                        range?.let { BandGauge(it.acute, maxOf(it.high * 1.5, it.acute * 1.15), it.low, it.high, c.strain, r.zoneGreen.copy(alpha = 0.45f)) }
                    }
                },
                if (!showPai) null else { m ->
                    Tile("PAI", pai?.value?.toString() ?: "—", m, "7 days", pai?.let { Note(if (it.value >= it.goal) "goal ${it.goal} met" else "goal ${it.goal}", if (it.value >= it.goal) r.zoneGreen else muted) },
                        strap = true) {
                        pai?.let { BandGauge(it.value.toDouble(), maxOf(200.0, it.value * 1.1), it.goal.toDouble(), maxOf(200.0, it.value * 1.1), c.recovery, r.zoneGreen.copy(alpha = 0.45f)) }
                    }
                },
            ))
        }
        item {
            val steps = d.daily.getValue("steps_total")
            val week = (0..6).mapNotNull { steps[day.minusDays(it.toLong())] }
            RidgeCard(spacing = 12.dp, onClick = { open = "steps" }) {
                CardHeader("Steps this week", chevron = true, icon = Icons.AutoMirrored.Rounded.DirectionsWalk, tone = c.stepsTone)
                CardValue("%,d".format(week.sum().roundToInt()), "steps", week.takeIf { it.isNotEmpty() }?.let { Note("%,d a day".format(it.average().roundToInt()), muted) })
                DailyBars(steps, day.minusDays(6), day, c.steps, { "%,d steps".format(it.roundToInt()) }, highlightLast = true, height = 90.dp)
            }
        }
        item { SectionTitle("Pinned charts", "Edit", { editing = true }) }
        item {
            TileGrid(pins.mapNotNull { k -> CHARTS[k]?.let { k to it } }.map { (k, chart) ->
                { m: Modifier ->
                    val series = d.daily.getValue(chart.metric)
                    val last30 = (29 downTo 0).map { series[day.minusDays(it.toLong())] }
                    val now = series[day]
                    // A withheld estimate says why on the tile, not only a dash (D54).
                    val why = if (now == null) summary?.let { withheldOn(k, it) }?.let { Note(shortReason(it), muted) } else null
                    Tile(chart.label, now?.let(chart.format) ?: "—", m, chart.unit, why ?: trendNote(last30.filterNotNull(), chart.higherBetter), onClick = { open = k }) {
                        if (chart.bars) MiniBars(last30, chart.tone(c)) else Sparkline(last30.filterNotNull(), chart.tone(c))
                    }
                }
            })
        }
        item {
            if (actions != null) SectionTitle(day.format(DateTimeFormatter.ofPattern("EEEE d MMM")), "Add session", { adding = SessionEdit.Add(day) })
            else SectionTitle(day.format(DateTimeFormatter.ofPattern("EEEE d MMM")))
        }
        item {
            if (dayWorkouts.isEmpty() && dayGym.isEmpty() && dayTrained.isEmpty()) RidgeCard { Subtle("No workouts recorded on this day.") }
            if (dayWorkouts.isNotEmpty()) WorkoutRows(dayWorkouts, onWorkout)
        }
        if (hidden.isNotEmpty() && actions != null) item {
            // Hidden strap workouts stay one tap from coming back (D43), folded into one row (issue #4).
            FoldedRows("${hidden.size} hidden", dayEpoch, hidden) { h ->
                Subtle("${strap.science.Sports.label(h.sport)} at ${clockOf(h.start.toEpochMilli())}", Modifier.weight(1f))
                TextButton(onClick = { actions.undo(h.id) }) { Text("Show") }
            }
        }
        if (walks.isNotEmpty() && actions != null) item {
            // What the strap filed as a workout and Ridge took for a short walk (D46): one tap makes it a workout.
            FoldedRows(if (walks.size == 1) "1 short walk, not a workout" else "${walks.size} short walks, not workouts", dayEpoch, walks) { w ->
                Subtle("${(w.durationS + 30) / 60} min at ${clockOf(w.start.toEpochMilli())}", Modifier.weight(1f))
                TextButton(onClick = { actions.keep(w) }) { Text("Keep") }
            }
        }
        if (possible.isNotEmpty() && actions != null) item {
            // Raised heart rate the strap opened no workout for (D51): Add opens the sheet on its window.
            FoldedRows(if (possible.size == 1) "1 possible workout, not recorded" else "${possible.size} possible workouts, not recorded", dayEpoch, possible) { p ->
                Subtle("${lengthOf(p.minutes)} from ${clockOf(p.start.toEpochMilli())} · avg ${p.avgHr} bpm", Modifier.weight(1f))
                TextButton(onClick = { adding = SessionEdit.Add(day, p.start, p.end) }) { Text("Add") }
            }
        }
        if (dayGym.isNotEmpty()) item { GymRows(dayGym, onGym) }
        if (tracks.isNotEmpty() || tracksError != null) {
            item { SectionTitle("Walks and rides") }
            item {
                tracksError?.let { RidgeCard { Subtle(it) } } ?: TrackRows(tracks, held = { t -> Covering.inside(byDay[day].orEmpty(), t.start, t.end).size }) { id -> onTrack(day, id) }
            }
        }
    }
    if (editing) PinSheet(pins) { editing = false; store.save(pins) }
    adding?.let { a -> if (actions != null) SessionSheet(a, onDismiss = { adding = null }, heartRate = actions.heartRate) { sport, from, to ->
        adding = null
        actions.add(sport, from, to)
    } }
    open?.let { k ->
        val chart = CHARTS.getValue(k)
        val series = d.daily.getValue(chart.metric)
        DailyChartSheet(chart.label, chart.unit, series, day, chart.tone(c), chart.format,
            note = if (series[day] == null) summary?.let { withheldOn(k, it) }?.message else null) { open = null }
    }
}

/** The week ending today, a day per cell, a run icon on the days with a workout and its own on a marked day. */
/** A line of what Ridge left off the day's list, opening to one row per item ([row] lays out its content). */
@Composable
private fun <T> FoldedRows(title: String, dayEpoch: Long, items: List<T>, row: @Composable androidx.compose.foundation.layout.RowScope.(T) -> Unit) {
    var open by rememberSaveable(dayEpoch) { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { open = !open }.padding(horizontal = 4.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Subtle(title, Modifier.weight(1f))
            Icon(if (open) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown, if (open) "Fold" else "Unfold", tint = muted)
        }
        if (open) items.forEach { item ->
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) { row(item) }
        }
    }
}

@Composable
private fun WeekStrip(today: LocalDate, selected: LocalDate, active: Set<LocalDate>, statuses: Map<LocalDate, DayStatus>, onSelect: (LocalDate) -> Unit) {
    val r = LocalRidgeColors.current
    Row(Modifier.fillMaxWidth()) {
        (6 downTo 0).map { today.minusDays(it.toLong()) }.forEach { d ->
            val on = d == selected
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(if (on) r.card else Color.Transparent).clickable { onSelect(d) }.padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(d.format(DateTimeFormatter.ofPattern("EEE")), style = RidgeType.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${d.dayOfMonth}", style = RidgeType.label)
                DayMark(statuses[d], d in active, 0.6f, 16.dp)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PinSheet(pins: MutableList<String>, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = LocalRidgeColors.current.surface1, shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
        Column(Modifier.padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 12.dp)) {
            Text("Pinned charts", style = RidgeType.sheetTitle, modifier = Modifier.padding(bottom = 8.dp))
            (pins + CHARTS.keys.filter { it !in pins }).forEach { key ->
                val pinned = key in pins
                val i = pins.indexOf(key)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(pinned, { on -> if (on) pins += key else if (pins.size > 1) pins -= key })
                    Text(CHARTS.getValue(key).label, style = RidgeType.rowTitle, modifier = Modifier.weight(1f))
                    if (pinned) {
                        IconButton(onClick = { if (i > 0) pins.add(i - 1, pins.removeAt(i)) }, enabled = i > 0) { Icon(Icons.Rounded.KeyboardArrowUp, "Move up") }
                        IconButton(onClick = { if (i < pins.lastIndex) pins.add(i + 1, pins.removeAt(i)) }, enabled = i < pins.lastIndex) { Icon(Icons.Rounded.KeyboardArrowDown, "Move down") }
                    }
                }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Done") }
        }
    }
}
