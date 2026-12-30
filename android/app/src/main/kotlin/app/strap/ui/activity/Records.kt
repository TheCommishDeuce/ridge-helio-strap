package app.strap.ui.activity

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.strap.api.ApiException
import app.strap.api.Reader
import app.strap.integrations.GymSession
import app.strap.integrations.GymSet
import app.strap.integrations.Moved
import app.strap.integrations.Track
import app.strap.ui.components.CardHeader
import app.strap.ui.components.duration
import app.strap.ui.components.RidgeCard
import app.strap.ui.components.Sparkline
import app.strap.ui.components.Subtle
import app.strap.ui.settings.Units
import app.strap.ui.theme.LocalRidgeColors
import app.strap.ui.theme.RidgeType
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import strap.science.Sports
import strap.science.Workout
import strap.science.WorkoutDetail
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** A place among the owner's own: 1st, 2nd or 3rd of [of], for [what]. */
data class Placing(val what: String, val value: String, val rank: Int, val of: Int)

/**
 * Personal records: how one workout, track or session places among the owner's own of the
 * same kind over the past year. Only the top three are named, and only once there are at least
 * [MIN_ENTRIES] to compare, so a first ride is not a "record".
 */
object Ranking {
    const val MIN_ENTRIES = 4
    const val YEAR_DAYS = 365L

    /**
     * 1-based place of [value] among [others]; null past 3rd, without enough entries, for nothing,
     * or when another equals it: matching a number already reached is not a record.
     */
    fun rank(value: Double?, others: Collection<Double>): Int? {
        if (value == null || value <= 0 || others.size + 1 < MIN_ENTRIES) return null
        if (others.any { kotlin.math.abs(it - value) < 1e-9 }) return null
        return (1 + others.count { it > value }).takeIf { it <= 3 }
    }

    /** Placings for each (what, value, shown) against the same measure of [others]. */
    fun <T> placings(self: T, others: List<T>, measures: List<Triple<String, (T) -> Double?, (Double) -> String>>): List<Placing> =
        measures.mapNotNull { (what, of, fmt) ->
            val v = of(self)
            val pool = others.mapNotNull(of)
            rank(v, pool)?.let { Placing(what, fmt(v!!), it, pool.size + 1) }
        }

    /** Epley's one-rep max: what a set says about strength, so 100 kg × 5 beats 105 kg × 1. */
    fun e1rm(s: GymSet): Double? = s.weight?.takeIf { it > 0 && s.done && !s.warmup }?.let { w -> (s.reps ?: 0).takeIf { it > 0 }?.let { w * (1 + it / 30.0) } }

    fun ordinal(rank: Int): String = when (rank) { 1 -> "Best"; 2 -> "2nd best"; else -> "3rd best" }
}

/** Strain and zone figures per strap workout, worked out once a run of the app (each reads its heart rate). */
private object DetailMemo {
    private val lock = Mutex()
    private val memo = HashMap<Pair<Instant, Int>, WorkoutDetail?>()

    /** Each of [ws]'s figures, the ones not worked out yet read in one pass. */
    suspend fun ofAll(api: Reader, ws: List<Workout>): Map<Workout, WorkoutDetail?> {
        val missing = lock.withLock { ws.filter { !memo.containsKey(it.start to it.durationS) } }
        if (missing.isNotEmpty()) {
            val read = try { api.workoutDetails(missing) } catch (_: ApiException) { missing.associateWith { null } }
            lock.withLock { read.forEach { (w, d) -> memo[w.start to w.durationS] = d } }
        }
        return lock.withLock { ws.associateWith { memo[it.start to it.durationS] } }
    }
}

private fun dayOf(i: Instant): LocalDate = i.atZone(ZoneId.systemDefault()).toLocalDate()

private fun z45(d: WorkoutDetail?): Double? = d?.zoneMinutes?.let { (it.getOrNull(4) ?: 0) + (it.getOrNull(5) ?: 0) }?.toDouble()

/** A strap workout against the same kind of workout in the past year: strain, zones 4–5, duration and distance. */
suspend fun workoutPlacings(api: Reader, w: Workout, detail: WorkoutDetail?, units: Units): List<Placing> {
    val kind = Sports.kind(w.sport)
    val day = dayOf(w.start)
    val others = api.workouts(day.minusDays(Ranking.YEAR_DAYS), maxOf(day, LocalDate.now()))
        .filter { Sports.kind(it.sport) == kind && it.start != w.start }
    if (others.size + 1 < Ranking.MIN_ENTRIES) return emptyList()
    val details = DetailMemo.ofAll(api, others)
    val self = w to detail
    val pool = others.map { it to details[it] }
    return Ranking.placings(self, pool, listOf(
        Triple("Strain", { p: Pair<Workout, WorkoutDetail?> -> p.second?.strain }, { v: Double -> "%.1f".format(v) }),
        Triple("Zones 4–5", { p: Pair<Workout, WorkoutDetail?> -> z45(p.second) }, { v: Double -> "${v.roundToInt()} min" }),
        Triple("Duration", { p: Pair<Workout, WorkoutDetail?> -> p.first.durationS.toDouble() }, { v: Double -> duration(v / 60) }),
        Triple("Distance", { p: Pair<Workout, WorkoutDetail?> -> p.first.distanceM?.toDouble() }, { v: Double -> units.shortDistance(v.roundToInt()) }),
    ))
}

/**
 * A Dawarich walk, run or ride against the past year's of the same mode: distance and time,
 * Dawarich's whole-track figures for every track alike (the cut ones need each track's fixes).
 */
suspend fun trackPlacings(api: Reader, t: Track, units: Units): List<Placing> {
    val day = dayOf(t.start)
    val all = try { api.trackHistory(day.minusDays(Ranking.YEAR_DAYS), maxOf(day, LocalDate.now())) } catch (_: ApiException) { return emptyList() }
    val self = all.firstOrNull { it.id == t.id || (it.start <= t.start && it.end >= t.end) } ?: return emptyList()
    val others = all.filter { it !== self && it.moved == self.moved }
    return Ranking.placings(self, others, listOf(
        Triple("Distance", { x: Track -> x.distanceM?.toDouble() }, { v: Double -> units.shortDistance(v.roundToInt()) }),
        Triple("Time", { x: Track -> x.durationS.toDouble() }, { v: Double -> duration(v / 60) }),
    ))
}

/** What the records card names the pool by. */
internal fun poolName(moved: Moved): String = when (moved) {
    Moved.RODE -> "rides"
    Moved.RAN -> "runs"
    else -> "walks"
}

/** A gym session's records: its volume among sessions, and per exercise its heaviest set and best set (by one-rep max). */
data class GymRecords(val session: List<Placing>, val exercises: Map<String, List<Placing>>)

suspend fun gymPlacings(api: Reader, g: GymSession): GymRecords {
    val day = dayOf(g.start)
    val others = api.gymSessions(day.minusDays(Ranking.YEAR_DAYS), maxOf(day, LocalDate.now())).filter { it.id != g.id && it.unit == g.unit }
    val session = Ranking.placings(g, others, listOf(
        Triple("Volume", { s: GymSession -> s.volume }, { v: Double -> "%,d %s".format(v.roundToInt(), g.unit) }),
    ))
    val exercises = g.entries.associate { e ->
        val mine = e.sets.filter { it.done && !it.warmup }
        val before = others.mapNotNull { s -> s.entries.firstOrNull { it.exercise == e.exercise }?.sets?.filter { it.done && !it.warmup }?.takeIf { it.isNotEmpty() } }
        e.exercise to Ranking.placings(mine, before, listOf(
            Triple("Heaviest", { ss: List<GymSet> -> ss.mapNotNull { it.weight }.maxOrNull() }, { v: Double -> "${num(v)} ${g.unit}" }),
            Triple("Best set", { ss: List<GymSet> -> ss.mapNotNull(Ranking::e1rm).maxOrNull() }, { v: Double -> "≈ ${num(v)} ${g.unit} one-rep max" }),
        ))
    }
    return GymRecords(session, exercises.filterValues { it.isNotEmpty() })
}

private fun num(v: Double): String = if (v == v.roundToInt().toDouble()) "${v.roundToInt()}" else "%.1f".format(v)

private val gold = Color(0xFFF4CD4B)
private val silver = Color(0xFFC9CED6)
private val bronze = Color(0xFFD69A6A)

internal fun medal(rank: Int): Color = when (rank) { 1 -> gold; 2 -> silver; else -> bronze }

/** "Records": each placing with its medal, against [pool] ("your rides") over the past year. */
@Composable
fun RecordsCard(placings: List<Placing>, pool: String) {
    if (placings.isEmpty()) return
    RidgeCard(spacing = 10.dp) {
        CardHeader("Records", "of $pool in the past year", icon = Icons.Rounded.EmojiEvents, tone = app.strap.ui.theme.LocalMetricColors.current.energyTone)
        placings.forEach { p -> PlacingRow(p) }
    }
}

@Composable
internal fun PlacingRow(p: Placing) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Rounded.EmojiEvents, null, Modifier.size(20.dp), tint = medal(p.rank))
        Column(Modifier.weight(1f)) {
            Text(p.what, style = RidgeType.rowTitle)
            Subtle("${Ranking.ordinal(p.rank)} of ${p.of}", style = RidgeType.caption)
        }
        Text(p.value, style = RidgeType.label)
    }
}

/** Small medal chips under an exercise's name. */
@Composable
internal fun PlacingChips(placings: List<Placing>) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        placings.forEach { p ->
            Row(Modifier.background(medal(p.rank).copy(alpha = 0.16f), CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Rounded.EmojiEvents, null, Modifier.size(14.dp), tint = medal(p.rank))
                Text(if (p.rank == 1) p.what else "${p.what} · ${if (p.rank == 2) "2nd" else "3rd"}", style = RidgeType.caption, color = medal(p.rank))
            }
        }
    }
}

/** One session's sets of an exercise, for its history. */
data class ExerciseDay(val session: GymSession, val sets: List<GymSet>) {
    val heaviest: Double? get() = sets.filter { it.done && !it.warmup }.mapNotNull { it.weight }.maxOrNull()
    val best: GymSet? get() = sets.filter { Ranking.e1rm(it) != null }.maxByOrNull { Ranking.e1rm(it)!! }
    val volume: Double get() = sets.filter { it.done && !it.warmup }.sumOf { (it.weight ?: 0.0) * (it.reps ?: 0) }
}

/** Every session with [exercise] from openGym, newest first. */
suspend fun exerciseHistory(api: Reader, exercise: String): List<ExerciseDay> =
    api.gymSessions(LocalDate.now().minusYears(5), LocalDate.now())
        .mapNotNull { s -> s.entries.firstOrNull { it.exercise == exercise }?.let { ExerciseDay(s, it.sets) } }
        .sortedByDescending { it.session.start }

/** An openGym exercise across sessions: the heaviest set over time, then each session's best set and volume. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExerciseHistorySheet(api: Reader, exercise: String, name: String, onDismiss: () -> Unit) {
    var days by remember { mutableStateOf<List<ExerciseDay>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(exercise) {
        try { days = exerciseHistory(api, exercise) } catch (e: ApiException) { error = e.message }
    }
    val r = LocalRidgeColors.current
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = r.surface1, scrimColor = Color.Black.copy(alpha = 0.42f),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(name, style = RidgeType.topTitle)
            val ds = days
            when {
                ds == null -> Subtle(error ?: "Reading openGym…")
                ds.isEmpty() -> Subtle("No sessions with this exercise.")
                else -> {
                    val unit = ds.first().session.unit
                    val heaviest = ds.mapNotNull { it.heaviest }
                    val best = ds.mapNotNull { d -> d.best?.let { d to it } }.maxByOrNull { Ranking.e1rm(it.second)!! }
                    Subtle(listOfNotNull("${ds.size} session${if (ds.size == 1) "" else "s"}",
                        heaviest.maxOrNull()?.let { "heaviest ${num(it)} $unit" },
                        best?.let { (_, s) -> "best set ${num(s.weight!!)} $unit × ${s.reps}" }).joinToString(" · "))
                    val line = ds.reversed().mapNotNull { it.heaviest }
                    if (line.size >= 2) {
                        Sparkline(line, app.strap.ui.theme.LocalMetricColors.current.strain, Modifier.fillMaxWidth(), height = 56.dp)
                        Subtle("Heaviest set each session, oldest to newest", style = RidgeType.caption)
                    }
                    val f = DateTimeFormatter.ofPattern("EEE d MMM yyyy")
                    LazyColumn(Modifier.fillMaxWidth().height(360.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        items(ds, key = { it.session.id }) { d ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(dayOf(d.session.start).format(f), style = RidgeType.rowTitle)
                                    Subtle(d.sets.count { it.done && !it.warmup }.let { "$it set${if (it == 1) "" else "s"}" } +
                                        (d.volume.takeIf { it > 0 }?.let { " · %,d %s".format(it.roundToInt(), unit) } ?: ""), style = RidgeType.caption)
                                }
                                val b = d.best
                                Text(b?.let { "${num(it.weight!!)} $unit × ${it.reps}" } ?: d.sets.firstOrNull()?.reps?.let { "$it reps" } ?: "—",
                                    style = RidgeType.label, color = if (b != null && b === best?.second) medal(1) else MaterialTheme.colorScheme.onSurface)
                            }
                            Box(Modifier.fillMaxWidth().height(1.dp).background(r.surface4))
                        }
                    }
                    Subtle("From openGym, which keeps the sets; Ridge only reads them.", style = RidgeType.caption, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}
