package app.strap.ui.today

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Grain
import androidx.compose.material.icons.rounded.Thunderstorm
import androidx.compose.material.icons.rounded.Umbrella
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material.icons.rounded.Dehaze
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.strap.integrations.WeatherKind
import app.strap.integrations.WeatherNow
import app.strap.ui.settings.LocalUnits
import app.strap.ui.theme.RidgeType
import kotlin.math.roundToInt
import kotlin.random.Random

private val WeatherKind.icon: ImageVector
    get() = when (this) {
        WeatherKind.CLEAR -> Icons.Rounded.WbSunny
        WeatherKind.CLEAR_NIGHT -> Icons.Rounded.NightsStay
        WeatherKind.CLOUDY -> Icons.Rounded.Cloud
        WeatherKind.FOG -> Icons.Rounded.Dehaze
        WeatherKind.DRIZZLE -> Icons.Rounded.Grain
        WeatherKind.RAIN -> Icons.Rounded.Umbrella
        WeatherKind.SNOW -> Icons.Rounded.AcUnit
        WeatherKind.STORM -> Icons.Rounded.Thunderstorm
    }

/** "Ghent · ☂ 7° Rain · H 9° L 3°", under the week strip's top on today. */
@Composable
internal fun WeatherLine(w: WeatherNow, modifier: Modifier = Modifier) {
    val units = LocalUnits.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        w.place?.let { Text(it, style = RidgeType.label) }
        Icon(w.kind.icon, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurface)
        Text("${units.temperature(w.tempC).roundToInt()}° ${w.kind.words}", style = RidgeType.label)
        Text("· H ${units.temperature(w.highC).roundToInt()}° L ${units.temperature(w.lowC).roundToInt()}°", style = RidgeType.label, color = muted)
    }
}

/**
 * Bevel's weather sky, kept quiet: rain or drizzle falls, snow drifts, stars blink on a clear
 * night, a glow sits in the corner on a clear day, fog and cloud are a haze. Drawn behind
 * Today's top and faded out downwards; nothing on a past day.
 */
@Composable
fun WeatherBackdrop(kind: WeatherKind, modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "weather")
    val phase by t.animateFloat(0f, 1f, infiniteRepeatable(tween(if (kind == WeatherKind.SNOW) 9000 else 1400, easing = LinearEasing)), label = "fall")
    val blink by t.animateFloat(0.25f, 0.9f, infiniteRepeatable(tween(2600), RepeatMode.Reverse), label = "blink")
    val seeds = remember(kind) { Random(7).let { r -> List(70) { Triple(r.nextFloat(), r.nextFloat(), 0.6f + r.nextFloat() * 0.8f) } } }
    Canvas(modifier.fillMaxWidth().height(280.dp)) {
        val fade = { a: Float, y: Float -> a * (1f - (y / size.height).coerceIn(0f, 1f)) }
        when (kind) {
            WeatherKind.RAIN, WeatherKind.DRIZZLE, WeatherKind.STORM -> {
                val n = if (kind == WeatherKind.DRIZZLE) 35 else 70
                val len = if (kind == WeatherKind.DRIZZLE) 8.dp.toPx() else 16.dp.toPx()
                seeds.take(n).forEach { (x, y0, speed) ->
                    val y = ((y0 + phase * speed) % 1f) * size.height
                    drawLine(Color(0xFF9CC3FF).copy(alpha = fade(0.35f, y)), Offset(x * size.width, y), Offset(x * size.width - 2f, y + len), strokeWidth = 1.5f)
                }
            }
            WeatherKind.SNOW -> seeds.take(45).forEach { (x, y0, speed) ->
                val y = ((y0 + phase * speed) % 1f) * size.height
                val drift = kotlin.math.sin((phase + x) * 6.28f) * 8.dp.toPx()
                drawCircle(Color.White.copy(alpha = fade(0.55f, y)), 2.dp.toPx() * speed, Offset(x * size.width + drift, y))
            }
            WeatherKind.CLEAR_NIGHT -> seeds.take(40).forEachIndexed { i, (x, y0, _) ->
                val y = y0 * size.height * 0.7f
                val a = if (i % 3 == 0) blink else 1.15f - blink
                drawCircle(Color.White.copy(alpha = fade(0.5f * a, y)), 1.2.dp.toPx(), Offset(x * size.width, y))
            }
            WeatherKind.CLEAR -> drawCircle(
                Brush.radialGradient(listOf(Color(0x40F4CD4B), Color(0x00F4CD4B)), center = Offset(size.width * 0.95f, 0f), radius = size.width * 0.6f),
                radius = size.width * 0.6f, center = Offset(size.width * 0.95f, 0f),
            )
            WeatherKind.CLOUDY, WeatherKind.FOG -> drawRect(Brush.verticalGradient(listOf(Color(if (kind == WeatherKind.FOG) 0x33B0B8C0 else 0x228090A0), Color.Transparent)))
        }
    }
}
