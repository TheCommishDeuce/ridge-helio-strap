package app.strap.ui.settings

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.strap.StrapApp
import app.strap.integrations.Precision
import app.strap.integrations.WeatherSettings
import app.strap.ui.components.Grouped
import app.strap.ui.components.ListRow
import app.strap.ui.components.RidgeCard
import app.strap.ui.components.Subtle
import app.strap.ui.theme.RidgeType
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/**
 * Settings → Weather (D52): on or off, and how exactly Ridge may know where the phone is. Each
 * precision asks for its own Android permission; if Android grants only approximate when
 * precise was asked, the choice falls back to approximate.
 */
@Composable
fun WeatherScreen(app: StrapApp) {
    val settings by app.weather.settingsFlow.collectAsStateWithLifecycle()
    val now by app.weather.now.collectAsStateWithLifecycle()
    var note by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Bumped after each permission answer, so what is granted is read again.
    var asked by remember { mutableIntStateOf(0) }
    val granted = remember(asked) { Precision.entries.associateWith { app.weather.granted(it) } }

    /** Saves [s] and, when on, fetches now; [why] stays shown above whatever the fetch says. */
    fun apply(s: WeatherSettings, why: String? = null) {
        app.weather.save(s)
        note = why
        if (!s.on) return
        busy = true
        scope.launch {
            val failed = app.weather.refresh(force = true)
            note = listOfNotNull(why, failed).joinToString("\n").ifEmpty { null }
            busy = false
        }
    }

    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        asked++
        val fine = result[Manifest.permission.ACCESS_FINE_LOCATION] == true || app.weather.granted(Precision.PRECISE)
        val coarse = result[Manifest.permission.ACCESS_COARSE_LOCATION] == true || app.weather.granted(Precision.APPROXIMATE)
        val wanted = app.weather.settings().precision
        when {
            wanted == Precision.PRECISE && fine -> apply(WeatherSettings(true, Precision.PRECISE))
            coarse -> apply(WeatherSettings(true, Precision.APPROXIMATE),
                "Android allowed only approximate location, so Ridge uses that.".takeIf { wanted == Precision.PRECISE })
            else -> {
                app.weather.save(WeatherSettings(false, wanted))
                note = "Without a location permission Ridge can't show the weather. You can allow it in Android's settings for Ridge."
            }
        }
    }

    /** Turns on with [p], asking Android first when its permission is missing. */
    fun choose(p: Precision) {
        if (app.weather.granted(p)) {
            apply(WeatherSettings(true, p))
        } else {
            app.weather.save(WeatherSettings(false, p)) // remembered for the answer
            ask.launch(if (p == Precision.PRECISE) arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                else arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Grouped(listOf(Unit)) { _, shape ->
            ListRow(shape, "Weather on Today", "The place and the weather under the date",
                trailing = { Switch(settings.on, onCheckedChange = { on -> if (on) choose(settings.precision) else apply(settings.copy(on = false)) }) })
        }
        Text("Location", style = RidgeType.label, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 2.dp))
        val units = LocalUnits.current
        Grouped(Precision.entries) { p, shape ->
            ListRow(shape, p.label, p.detail(imperial = units == Units.IMPERIAL) + if (granted.getValue(p)) "" else " · asks Android's permission",
                onClick = { choose(p) }, trailing = { RadioButton(settings.precision == p, onClick = { choose(p) }) })
        }
        RidgeCard(spacing = 6.dp) {
            val w = now
            when {
                busy -> Subtle("Finding the weather…")
                !settings.on && note != null -> Subtle(note!!)
                !settings.on -> Subtle("Off. Nothing about where you are is read or sent.")
                w == null -> Subtle("No weather yet.")
                else -> {
                    Text(listOfNotNull(w.place, "${units.temperature(w.tempC).roundToInt()}° · ${w.kind.words}").joinToString(" · "), style = RidgeType.rowTitle)
                    Subtle("High ${units.temperature(w.highC).roundToInt()}°, low ${units.temperature(w.lowC).roundToInt()}° · fetched " +
                        w.at.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm")))
                }
            }
            if (settings.on && !busy) note?.let { Subtle(it, style = RidgeType.caption) }
            if (settings.on && !busy) TextButton(onClick = { apply(settings) }) { Text("Refresh now") }
        }
        Subtle(
            "Ridge reads the location only to fetch the weather, at most every 30 minutes while Today is open. It rounds it, sends it to " +
                "Open-Meteo (open-meteo.com: no account, no key); on a phone without its own geocoder, the same rounded spot goes to " +
                "OpenStreetMap (nominatim.openstreetmap.org) for the town's name. It keeps only the latest place name and weather. Nothing of it goes to your " +
                "backup server, and no number Ridge works out uses it.",
            Modifier.padding(horizontal = 4.dp), RidgeType.caption,
        )
    }
}
