package app.strap.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.strap.StrapApp
import app.strap.ui.components.Grouped
import app.strap.ui.components.Info
import app.strap.ui.components.ListRow
import app.strap.ui.components.LocalInfo
import app.strap.ui.components.Subtle
import app.strap.ui.theme.RidgeType

/** One number family, where it comes from, and the sheet that says how. */
private data class Source(val title: String, val from: String, val info: Info)

/**
 * Settings → Sources and what you see: which source feeds each number and how overlapping ones
 * are settled, then switches for Today's cards and for single metrics. Hiding changes only what
 * is shown.
 */
@Composable
fun SourcesScreen(app: StrapApp, onWeather: () -> Unit) {
    val shown by app.visibility.shown.collectAsStateWithLifecycle()
    val gym = remember { app.vault.loadOpenGym() != null }
    val tracks = remember { app.vault.loadDawarich() != null }
    val weather = remember { app.weather.settings() }
    val info = LocalInfo.current
    val sources = listOf(
        Source("Heart rate, HRV, SpO₂, breathing, skin temperature", "Helio Strap", Info("Heart and the night's vitals", listOf(
            "Only the strap measures these. Ridge reads its records and works out resting heart rate, HRV, breathing rate and the rest on this phone.",
            "Nothing else feeds them: openGym and Dawarich never change a heart-rate number.",
        ))),
        Source("Sleep", "Helio Strap", Info("Sleep", listOf(
            "The strap finds the night and its stages, and the sleep score shown is the strap's own.",
            "Ridge works out time asleep against your need, sleep debt and regularity from those nights.",
        ))),
        Source("Steps and distance", "Helio Strap", Info("Steps", listOf(
            "The strap's own day counter. While Today is open and the strap is connected, the count updates live.",
        ))),
        Source("Stress", "Helio Strap", Info("Stress", listOf(
            "The strap's own 0–100 number, shown as it is, against your usual for the same hours.",
        ))),
        Source("Workouts", listOfNotNull("Helio Strap", "openGym".takeIf { gym }, "Dawarich".takeIf { tracks }, "you").joinToString(" · "), Info("Workouts", listOf(
            "The strap records the workouts it detects. Sessions you add, and workouts you edit or hide, are kept as you set them.",
            "One activity, one row: a strap workout that overlaps an openGym session, or a Dawarich walk, run or ride, is shown as that activity, with the strap's pieces inside it.",
            "Load, strain and calories still come from the strap's heart rate, whichever row shows it. A possible workout is only offered: it counts once you add it.",
        ))),
        Source("Recovery, strain, Energy, calories, VO₂max, biological age", "Worked out on this phone", Info("What Ridge works out", listOf(
            "Every derived number comes from the strap's readings, your profile and your journal, worked out on this phone. The backup server only keeps a copy.",
            "Biological age counts strength training from your openGym sessions too, when it is connected, beside the strap's strength and core workouts.",
        ))),
        Source("Weight, caffeine, alcohol, day status", "You", Info("Your journal", listOf(
            "What you log in the journal or with quick log. Weight changes calories and VO₂max from that day on.",
        ))),
    )
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Title("Where each number comes from")
        Grouped(sources) { s, shape ->
            ListRow(shape, s.title, s.from, onClick = { info(s.info) }, trailing = { Chevron() })
        }
        Grouped(listOf(Unit)) { _, shape ->
            ListRow(shape, "Weather and place", if (weather.on) "This phone's ${weather.precision.label.lowercase()} location · Open-Meteo" else "Off",
                onClick = onWeather, trailing = { Chevron() })
        }
        Title("Today's cards")
        Grouped(TodayCard.entries) { c, shape ->
            ListRow(shape, c.label, c.detail, trailing = { Switch(shown.card(c), onCheckedChange = { app.visibility.setCard(c, it) }) })
        }
        Title("Metrics")
        Grouped(Metric.entries) { m, shape ->
            ListRow(shape, m.label, m.where, trailing = { Switch(shown.metric(m), onCheckedChange = { app.visibility.setMetric(m, it) }) })
        }
        Subtle("Hiding changes only what you see. Recovery, strain, the backup and Health Connect still use every number.",
            Modifier.padding(horizontal = 4.dp, vertical = 6.dp), RidgeType.caption)
    }
}

@Composable
private fun Title(text: String) {
    Text(text, style = RidgeType.label, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 2.dp))
}

@Composable
private fun Chevron() {
    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
}
