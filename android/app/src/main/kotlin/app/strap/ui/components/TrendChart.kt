package app.strap.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.strap.ui.theme.LocalRidgeColors
import app.strap.ui.theme.RidgeType
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/** The middle half of the values (25th–75th percentile): the band a trend chart calls usual. */
fun usualBand(values: Collection<Double>): Pair<Double, Double>? {
    if (values.size < 5) return null
    val s = values.sorted()
    fun at(q: Double) = s[((s.size - 1) * q).roundToInt()]
    return at(0.25) to at(0.75)
}

/**
 * Days from [from] through [to] as one line: a missing day breaks it, the usual band
 * ([usualBand]) is shaded behind, and a dashed line marks the average. Past 120 days each point
 * is a week's mean, so a year stays readable. Press and drag to read a day ([onScrub]).
 */
@Composable
fun TrendChart(
    days: Map<LocalDate, Double>,
    from: LocalDate,
    to: LocalDate,
    color: Color,
    band: Color,
    format: (Double) -> String,
    modifier: Modifier = Modifier,
    height: Dp = 200.dp,
    onScrub: ((LocalDate?) -> Unit)? = null,
) {
    val grid = LocalRidgeColors.current.surface3
    val onSurface = MaterialTheme.colorScheme.onSurface
    val measurer: TextMeasurer = rememberTextMeasurer()
    val span = ChronoUnit.DAYS.between(from, to).toInt() + 1
    val step = if (span > 120) 7 else 1
    // (day at the point, value): a week's mean past 120 days, else each day.
    val points: List<Pair<LocalDate, Double?>> = remember(days, from, to) {
        (0 until span step step).map { k ->
            val d = from.plusDays(k.toLong())
            val vs = (0 until step).mapNotNull { days[d.plusDays(it.toLong())] }
            d.plusDays((step - 1) / 2L) to vs.takeIf { it.isNotEmpty() }?.average()
        }
    }
    val inRange = days.filterKeys { it in from..to }.values
    val usual = remember(inRange) { usualBand(inRange) }
    val avg = inRange.takeIf { it.isNotEmpty() }?.average()
    var scrub by remember { mutableStateOf<Float?>(null) }
    fun dayAt(f: Float): LocalDate = from.plusDays((f.coerceIn(0f, 1f) * (span - 1)).roundToInt().toLong())
    Column(modifier) {
        Spacer(
            Modifier.fillMaxWidth().height(height)
                .scrub { f -> scrub = f; onScrub?.invoke(f?.let(::dayAt)) }
                .drawWithCache {
                    val present = points.mapNotNull { it.second }
                    val lo0 = listOfNotNull(present.minOrNull(), usual?.first).minOrNull() ?: 0.0
                    val hi0 = listOfNotNull(present.maxOrNull(), usual?.second).maxOrNull() ?: 1.0
                    // At least 15 % of the level tall, so a wobble of a beat or two stays small.
                    val minSpan = (avg ?: hi0).let { kotlin.math.abs(it) * 0.15 }.coerceAtLeast(2.0)
                    val grow = ((minSpan - (hi0 - lo0)) / 2).coerceAtLeast(0.0)
                    val pad = ((hi0 - lo0) * 0.12).coerceAtLeast(1.0) + grow
                    val lo = lo0 - pad
                    val hi = hi0 + pad
                    fun x(d: LocalDate) = if (span <= 1) size.width / 2 else ChronoUnit.DAYS.between(from, d).toFloat() / (span - 1) * size.width
                    fun y(v: Double) = size.height - ((v - lo) / (hi - lo)).toFloat() * size.height
                    val line = Path()
                    var pen = false
                    points.forEach { (d, v) ->
                        if (v == null) { pen = false; return@forEach }
                        if (pen) line.lineTo(x(d), y(v)) else line.moveTo(x(d), y(v))
                        pen = true
                    }
                    val avgLabel = avg?.let { measurer.measure("avg ${format(it)}", RidgeType.caption.copy(color = onSurface)) }
                    onDrawBehind {
                        usual?.let { (a, b) -> drawRect(band, Offset(0f, y(b)), androidx.compose.ui.geometry.Size(size.width, y(a) - y(b))) }
                        drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
                        drawPath(line, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                        // A lone day between gaps would draw nothing as a line: a dot shows it.
                        points.forEachIndexed { i, (d, v) ->
                            if (v != null && (span <= 31 || (points.getOrNull(i - 1)?.second == null && points.getOrNull(i + 1)?.second == null))) {
                                drawCircle(color, 2.5.dp.toPx(), Offset(x(d), y(v)))
                            }
                        }
                        avg?.let { a ->
                            drawLine(onSurface.copy(alpha = 0.5f), Offset(0f, y(a)), Offset(size.width, y(a)), 1.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())))
                            avgLabel?.let { drawText(it, topLeft = Offset(4.dp.toPx(), (y(a) - it.size.height - 2.dp.toPx()).coerceAtLeast(0f))) }
                        }
                        scrub?.let { f ->
                            val d = dayAt(f)
                            drawLine(onSurface.copy(alpha = 0.6f), Offset(x(d), 0f), Offset(x(d), size.height), 1.dp.toPx())
                            days[d]?.let { v -> drawCircle(onSurface, 4.dp.toPx(), Offset(x(d), y(v)), style = Stroke(2.dp.toPx())) }
                        }
                    }
                },
        )
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            val fmt = java.time.format.DateTimeFormatter.ofPattern(if (span > 120) "MMM yy" else "d MMM")
            Subtle(from.format(fmt), Modifier.weight(1f), RidgeType.caption)
            Subtle(to.format(fmt), style = RidgeType.caption)
        }
        usual?.let { (a, b) ->
            Subtle("Shaded: your usual range here, ${format(a)}–${format(b)} (the middle half of these days)", Modifier.padding(top = 4.dp), RidgeType.caption)
        }
    }
}
