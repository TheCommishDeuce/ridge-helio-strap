package app.strap.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import app.strap.ui.components.Tile
import app.strap.ui.components.cardSurface
import app.strap.ui.components.tinted
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CalendarMonth
import app.strap.ui.components.TrendChart
import app.strap.ui.components.usualBand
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
import androidx.compose.ui.unit.dp
import app.strap.api.ApiClient
import app.strap.api.Reader
import app.strap.api.ApiException
import app.strap.ui.components.Bucket
import app.strap.ui.components.ConnectedButtons
import app.strap.ui.components.DailyBars
import app.strap.ui.components.DayBars
import app.strap.ui.components.DayLineChart
import app.strap.ui.components.DayWindow
import app.strap.ui.components.Note
import app.strap.ui.components.NoteLine
import app.strap.ui.components.Point
import app.strap.ui.components.RangeChart
import app.strap.ui.components.Span
import app.strap.ui.components.changeNote
import app.strap.ui.components.clockOf
import app.strap.ui.settings.LocalUnits
import app.strap.ui.theme.LocalRidgeColors
import app.strap.ui.theme.MetricTone
import app.strap.ui.theme.RidgeType
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import strap.science.DaySummary
import strap.science.shown
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** A metric that has a detail view: its API series name, unit, colours and how far readings may be apart. */
data class DetailMetric(
    val series: String, val title: String, val unit: String, val tone: MetricTone, val maxGapMs: Long,
    /** The daily value 3M, 6M and 1Y draw (a derived metric, or [RINGS_STRESS]), and what to call it. */
    val daily: String? = null, val dailyTitle: String = title,
    /** Only days: no Day view, and Week and Month draw the daily line too (recovery). */
    val dailyOnly: Boolean = false,
) {
    val isSteps: Boolean get() = series == "steps"

    companion object {
        /** The day's mean stress, from the rings. */
        const val RINGS_STRESS = "rings:stress"

        /** Every metric with a detail view, by its series name, in [tone]s from [c]. */
        fun hr(c: app.strap.ui.theme.MetricColors) = DetailMetric("hr", "Heart rate", "bpm", c.heartTone, 3 * 60_000L, "rhr_daily", "Resting heart rate, nightly")
        fun stress(c: app.strap.ui.theme.MetricColors) = DetailMetric("stress", "Stress", "", c.stressTone, 11 * 60_000L, RINGS_STRESS, "Stress, the day's average")
        fun steps(c: app.strap.ui.theme.MetricColors) = DetailMetric("steps", "Steps", "steps", c.stepsTone, 60 * 60_000L, "steps_total", "Steps a day")
        fun sdnn(c: app.strap.ui.theme.MetricColors) = DetailMetric("hrv_sdnn", "HRV (SDNN)", "ms", c.recoveryTone, 8 * 3_600_000L, "hrv_sleep_avg", "HRV overnight")
        fun recovery(c: app.strap.ui.theme.MetricColors) = DetailMetric("recovery", "Recovery", "%", c.recoveryTone, 0L, "recovery_score", "Recovery", dailyOnly = true)
    }
}

/** How much a detail view shows, ending on the chosen day; 3M and longer draw one value a day. */
private enum class Range(val label: String, val days: Int, val long: Boolean = false) {
    DAY("Day", 1), WEEK("Week", 7), MONTH("Month", 30), M3("3M", 91, true), M6("6M", 182, true), Y1("1Y", 365, true),
}

private sealed interface Loaded {
    val summary: DaySummary

    data class Day(val points: List<Point>, val sleep: List<Span>, val window: DayWindow, override val summary: DaySummary) : Loaded

    data class Hours(val hours: Map<Int, Double>, override val summary: DaySummary) : Loaded

    data class Buckets(val buckets: List<Bucket>, val start: Long, val end: Long, val bucketMs: Long, val axis: List<String>, override val summary: DaySummary) : Loaded

    data class Days(val days: Map<LocalDate, Double>, val from: LocalDate, override val summary: DaySummary) : Loaded

    /** One value a day over [from]..[to], with the same span before it in [days] for the comparison. */
    data class Trend(val days: Map<LocalDate, Double>, val from: LocalDate, val to: LocalDate, override val summary: DaySummary) : Loaded
}

/** The headline: what it is, the number, its unit, and one supporting line. */
private data class Headline(val label: String, val value: String, val line: String)

private data class Stat(val label: String, val value: String, val note: Note? = null)

@Composable
fun MetricDetailScreen(api: Reader, metric: DetailMetric, day: LocalDate) {
    val ranges = Range.entries.filter { (it != Range.DAY || !metric.dailyOnly) && (!it.long || metric.daily != null) }
    var range by rememberSaveable { mutableStateOf(ranges.first()) }
    // The last day shown: starts on the day the screen was opened for, then pages with ‹ › or the date picker.
    var endEpoch by rememberSaveable(day) { mutableStateOf(day.toEpochDay()) }
    val end = LocalDate.ofEpochDay(endEpoch)
    var picking by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf<Loaded?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var scrubbed by remember { mutableStateOf<Headline?>(null) }
    LaunchedEffect(range, end) {
        loaded = null
        error = null
        scrubbed = null
        try {
            loaded = load(api, metric, range, end)
        } catch (e: ApiException) {
            error = e.message
        }
    }
    if (picking) DayPicker(end, onDismiss = { picking = false }) { endEpoch = it.toEpochDay(); picking = false }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ConnectedButtons(ranges, range, { it.label }) { range = it }
        Pager(range, end, onPage = { endEpoch = it.toEpochDay() }, onPick = { picking = true })
        val l = loaded
        if (l == null) {
            Box(Modifier.fillMaxWidth().height(320.dp), contentAlignment = Alignment.Center) {
                if (error != null) Text(error!!, color = MaterialTheme.colorScheme.onSurfaceVariant) else CircularProgressIndicator()
            }
            return@Column
        }
        val (headline, stats) = describe(metric, l, end)
        HeadlineBlock(scrubbed ?: headline, metric.unit)
        Column(
            Modifier.fillMaxWidth().cardSurface(RoundedCornerShape(20.dp)).padding(horizontal = 16.dp, vertical = 18.dp),
        ) {
            val fmtDay = DateTimeFormatter.ofPattern("EEE d MMM")
            when (l) {
                is Loaded.Day -> DayLineChart(l.points, l.window.start, metric.tone.accent, metric.maxGapMs, metric.unit, shaded = l.sleep, height = 200.dp,
                    dayEnd = l.window.end, zone = l.window.zone,
                    onScrub = { p -> scrubbed = p?.let { Headline("At ${clockOf(it.t, l.window.zone)}", "${it.v.roundToInt()}", "") } })
                is Loaded.Hours -> DayBars(l.hours, metric.tone.accent, metric.unit, height = 200.dp,
                    onScrub = { h -> scrubbed = h?.let { Headline("%02d:00 – %02d:00".format(it, it + 1), "%,d".format((l.hours[it] ?: 0.0).roundToInt()), "") } })
                is Loaded.Buckets -> RangeChart(l.buckets, l.start, l.end, l.bucketMs, metric.tone.accent, metric.tone.container, metric.unit, l.axis, height = 200.dp,
                    onScrub = { b ->
                        scrubbed = b?.let {
                            val at = Instant.ofEpochMilli(it.t).atZone(ZoneId.systemDefault())
                                .format(DateTimeFormatter.ofPattern(if (l.bucketMs >= 86_400_000L) "EEE d MMM" else "EEE HH:mm"))
                            Headline(at, "${it.min.roundToInt()}–${it.max.roundToInt()}", "average ${it.mean.roundToInt()} · peak at ${clockOf(it.tMax)}")
                        }
                    })
                is Loaded.Trend -> TrendChart(l.days, l.from, l.to, metric.tone.accent, metric.tone.container.copy(alpha = 0.7f), { fmtValue(metric, it) },
                    height = 200.dp, onScrub = { d ->
                        scrubbed = d?.let { Headline(it.format(fmtDay), l.days[it]?.let { v -> fmtValue(metric, v) } ?: "—", if (l.days[it] == null) "No reading on this day" else "") }
                    })
                is Loaded.Days -> DailyBars(l.days, l.from, end, metric.tone.accent, { "%,d".format(it.roundToInt()) }, height = 200.dp,
                    onScrub = { d -> scrubbed = d?.let { Headline(it.format(fmtDay), l.days[it]?.let { v -> "%,d".format(v.roundToInt()) } ?: "—", "") } })
            }
        }
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            stats.forEach { s -> Tile(s.label, s.value, Modifier.weight(1f).fillMaxHeight(), status = s.note) }
        }
    }
}

@Composable
private fun HeadlineBlock(h: Headline, unit: String) {
    Column(Modifier.padding(horizontal = 4.dp)) {
        Text(h.label, style = RidgeType.label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(h.value, style = RidgeType.headline)
            if (unit.isNotEmpty()) Text(" $unit", style = RidgeType.rowValue.copy(fontWeight = RidgeType.label.fontWeight),
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
        }
        Text(h.line.ifEmpty { " " }, style = RidgeType.paragraph, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The headline and three stat tiles for what was loaded. */
@Composable
private fun describe(metric: DetailMetric, l: Loaded, day: LocalDate): Pair<Headline, List<Stat>> {
    val today = day == LocalDate.now()
    val dayWord = if (today) "Today" else day.format(DateTimeFormatter.ofPattern("EEE d MMM"))
    val none = Headline("No readings", "—", "No ${metric.title.lowercase()} readings in this period.")
    val steps = l.summary.activity
    return when (l) {
        is Loaded.Day -> {
            val peak = l.points.maxByOrNull { it.v }
            val resting = l.summary.heart.resting.shown
            val third = if (metric.series == "hr") {
                val v = resting?.value
                val usual = resting?.baseline?.median
                Stat("Resting", v?.roundToInt()?.toString() ?: "—", changeNote(v?.let { a -> usual?.let { a - it } }, "vs usual", lowerBetter = true))
            } else {
                Stat("Peak at", peak?.let { clockOf(it.t, l.window.zone) } ?: "—")
            }
            (peak?.let { Headline("Peak", "${it.v.roundToInt()}", "$dayWord at ${clockOf(it.t, l.window.zone)}") } ?: none) to listOf(
                Stat("Low", l.points.minOfOrNull { it.v }?.roundToInt()?.toString() ?: "—"),
                Stat("Average", l.points.takeIf { it.isNotEmpty() }?.map { it.v }?.average()?.roundToInt()?.toString() ?: "—"),
                third,
            )
        }
        is Loaded.Hours -> {
            val total = l.hours.values.sum()
            val busiest = l.hours.maxByOrNull { it.value }?.key
            Headline(if (today) "Total today" else "Total", "%,d".format(total.roundToInt()),
                busiest?.let { "Busiest hour %02d:00 – %02d:00".format(it, it + 1) } ?: "") to listOf(
                Stat("Distance", steps.distanceM.shown?.let { LocalUnits.current.distance(it.value) } ?: "—"),
                Stat("Active kcal", steps.activeCalories.shown?.value?.roundToInt()?.toString() ?: "—"),
                Stat("Hours with steps", l.hours.count { it.value > 0 }.toString()),
            )
        }
        is Loaded.Buckets -> {
            val peak = l.buckets.maxByOrNull { it.max }
            val at = peak?.let { Instant.ofEpochMilli(it.tMax).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("EEE d MMM")) }
            (peak?.let { Headline("Peak", "${it.max.roundToInt()}", "$at at ${clockOf(it.tMax)}") } ?: none) to listOf(
                Stat("Low", l.buckets.minOfOrNull { it.min }?.roundToInt()?.toString() ?: "—"),
                Stat("Average", l.buckets.takeIf { it.isNotEmpty() }?.map { it.mean }?.average()?.roundToInt()?.toString() ?: "—"),
                Stat("High", peak?.max?.roundToInt()?.toString() ?: "—"),
            )
        }
        is Loaded.Trend -> {
            val shown = l.days.filterKeys { it in l.from..l.to }.values
            val span = java.time.temporal.ChronoUnit.DAYS.between(l.from, l.to) + 1
            val before = l.days.filterKeys { it < l.from }.values
            val avg = shown.takeIf { it.isNotEmpty() }?.average()
            val prev = before.takeIf { it.isNotEmpty() }?.average()
            val band = usualBand(shown)
            val fmtDay = DateTimeFormatter.ofPattern("d MMM yyyy")
            (if (avg == null) Headline(metric.dailyTitle, "—", "No readings between ${l.from.format(fmtDay)} and ${l.to.format(fmtDay)}.")
            else Headline("${metric.dailyTitle} · average", fmtValue(metric, avg), "Press and drag across the chart to read a day")) to listOf(
                Stat("vs before", if (avg != null && prev != null) signed(avg - prev, metric) else "—"),
                Stat("Usual range", band?.let { "${fmtValue(metric, it.first)}–${fmtValue(metric, it.second)}" } ?: "—"),
                Stat("Days with data", "${shown.size} of $span"),
            )
        }
        is Loaded.Days -> {
            val total = l.days.values.sum()
            val avg = l.days.values.takeIf { it.isNotEmpty() }?.average()
            val best = l.days.maxByOrNull { it.value }
            Headline("Total", "%,d".format(total.roundToInt()), avg?.let { "%,d a day on average".format(it.roundToInt()) } ?: "") to listOf(
                Stat("Average", avg?.let { "%,d".format(it.roundToInt()) } ?: "—"),
                Stat("Best day", best?.let { "%,d".format(it.value.roundToInt()) } ?: "—"),
                Stat("Days", l.days.size.toString()),
            )
        }
    }
}

/** Day = that day; every other range ends on it. */
private suspend fun load(api: Reader, metric: DetailMetric, range: Range, day: LocalDate): Loaded = coroutineScope {
    val summaryCall = async { api.summary(day) }
    val from = day.minusDays(range.days - 1L)
    when {
        range.long || metric.dailyOnly -> {
            // The span before it too, for "vs the days before".
            val key = metric.daily ?: metric.series
            val earliest = from.minusDays(range.days.toLong())
            val days = if (key == DetailMetric.RINGS_STRESS) api.rings(earliest, day).mapNotNull { r -> r.stress?.let { r.date to it } }.toMap()
            else api.daily(key, earliest, day).associate { it.day to it.value }
            Loaded.Trend(days, from, day, summaryCall.await())
        }
        range == Range.DAY && metric.isSteps -> {
            val series = api.buckets("steps", day, day, strap.science.Bucket.HOUR)
            val zone = ZoneId.of(series.timezone)
            Loaded.Hours(series.buckets.associate { it.start.atZone(zone).hour to it.sum }, summaryCall.await())
        }
        range == Range.DAY -> {
            val series = api.daySeries(day, listOf(metric.series))
            Loaded.Day(series.series[metric.series].orEmpty().map { Point(it.at.toEpochMilli(), it.value) },
                series.sleep.map { Span(it.start.toEpochMilli(), it.end.toEpochMilli()) },
                DayWindow.of(series.start, series.end, series.timezone), summaryCall.await())
        }
        metric.isSteps -> {
            Loaded.Days(api.daily("steps_total", from, day).associate { it.day to it.value }, from, summaryCall.await())
        }
        else -> {
            val series = api.buckets(metric.series, from, day, if (range == Range.WEEK) strap.science.Bucket.HOUR else strap.science.Bucket.DAY)
            val zone = ZoneId.of(series.timezone)
            val buckets = series.buckets.map { Bucket(it.start.toEpochMilli(), it.min, it.max, it.mean, it.maxAt.toEpochMilli()) }
            val axis = if (range == Range.WEEK) (0 until 7).map { from.plusDays(it.toLong()).format(DateTimeFormatter.ofPattern("EEE")) }
            else (0..4).map { from.plusDays(it * 29L / 4).format(DateTimeFormatter.ofPattern("d MMM")) }
            Loaded.Buckets(
                buckets, from.atStartOfDay(zone).toInstant().toEpochMilli(), day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
                if (range == Range.WEEK) 3_600_000L else 86_400_000L, axis, summaryCall.await(),
            )
        }
    }
}

private fun fmtValue(metric: DetailMetric, v: Double): String = if (metric.isSteps) "%,d".format(v.roundToInt()) else v.roundToInt().toString()

private fun signed(d: Double, metric: DetailMetric): String {
    val r = d.roundToInt()
    return (if (r > 0) "+" else if (r < 0) "−" else "±") + fmtValue(metric, kotlin.math.abs(d)) + if (metric.unit == "%") " pts" else ""
}

/** ‹ the window's dates › and a date picker; never past today. */
@Composable
private fun Pager(range: Range, end: LocalDate, onPage: (LocalDate) -> Unit, onPick: () -> Unit) {
    val today = LocalDate.now()
    val step = range.days.toLong()
    val from = end.minusDays(step - 1)
    val f = DateTimeFormatter.ofPattern(if (from.year != end.year) "d MMM yyyy" else "d MMM")
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onPage(end.minusDays(step)) }) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "Earlier") }
        Text(if (range == Range.DAY) end.format(DateTimeFormatter.ofPattern("EEE d MMM yyyy")) else "${from.format(f)} – ${end.format(DateTimeFormatter.ofPattern("d MMM yyyy"))}",
            style = RidgeType.label, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        IconButton(onClick = onPick) { Icon(Icons.Rounded.CalendarMonth, "Go to a date") }
        IconButton(enabled = end < today, onClick = { onPage(minOf(today, end.plusDays(step))) }) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "Later") }
    }
}

/** A date to end the view on; days after today cannot be picked. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DayPicker(start: LocalDate, onDismiss: () -> Unit, onPick: (LocalDate) -> Unit) {
    val utc = java.time.ZoneOffset.UTC
    val todayMs = LocalDate.now().atStartOfDay(utc).toInstant().toEpochMilli()
    val state = rememberDatePickerState(
        initialSelectedDateMillis = start.atStartOfDay(utc).toInstant().toEpochMilli(),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= todayMs
        },
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { state.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(utc).toLocalDate()) } ?: onDismiss() }) { Text("Show") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    ) { DatePicker(state) }
}
