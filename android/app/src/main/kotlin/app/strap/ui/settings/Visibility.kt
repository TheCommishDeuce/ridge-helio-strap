package app.strap.ui.settings

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A card of Today that can be switched off. */
enum class TodayCard(val label: String, val detail: String) {
    WEATHER("Weather and place", "Under the date, when weather is on"),
    LAST_NIGHT("Last night", "HRV, resting heart rate and the other vitals"),
    HEART_STRESS_STEPS("Heart, stress & steps", "The day's three cards against your usual"),
    YOUR_DAY("Your day", "The day's moments and quick log"),
}

/** A metric that can be switched off wherever it appears. */
enum class Metric(val label: String, val where: String) {
    PAI("PAI", "Fitness"),
    BIO_AGE("Biological age", "Biology"),
    SKIN_TEMP("Skin temperature", "Today's last night"),
    ENERGY("Energy", "Recovery"),
}

/** What is switched off; everything is shown until the owner says otherwise. */
data class Shown(val hiddenCards: Set<TodayCard> = emptySet(), val hiddenMetrics: Set<Metric> = emptySet()) {
    fun card(c: TodayCard): Boolean = c !in hiddenCards
    fun metric(m: Metric): Boolean = m !in hiddenMetrics
}

/**
 * What the owner chose to see. Hiding changes only the screens: recovery, strain, the backup and
 * Health Connect still use every number.
 */
class Visibility(context: Context) {
    private val prefs = context.getSharedPreferences("visibility", Context.MODE_PRIVATE)
    private val _shown = MutableStateFlow(read())
    val shown: StateFlow<Shown> = _shown.asStateFlow()

    fun setCard(c: TodayCard, show: Boolean) = save(_shown.value.let { s -> s.copy(hiddenCards = if (show) s.hiddenCards - c else s.hiddenCards + c) })

    fun setMetric(m: Metric, show: Boolean) = save(_shown.value.let { s -> s.copy(hiddenMetrics = if (show) s.hiddenMetrics - m else s.hiddenMetrics + m) })

    private fun save(s: Shown) {
        prefs.edit()
            .putStringSet("cards", s.hiddenCards.map { it.name }.toSet())
            .putStringSet("metrics", s.hiddenMetrics.map { it.name }.toSet())
            .apply()
        _shown.value = s
    }

    private fun read() = Shown(
        prefs.getStringSet("cards", emptySet()).orEmpty().mapNotNull { n -> TodayCard.entries.firstOrNull { it.name == n } }.toSet(),
        prefs.getStringSet("metrics", emptySet()).orEmpty().mapNotNull { n -> Metric.entries.firstOrNull { it.name == n } }.toSet(),
    )
}

/** What is shown; provided by the app shell. */
val LocalShown = staticCompositionLocalOf { Shown() }
