package app.strap.ui.settings

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import strap.science.IllnessCard
import strap.science.illnessFraming
import kotlin.math.roundToInt

/**
 * The units Ridge shows and takes (D56, public issue #6). Only the screens and the widget use them:
 * what is stored, worked out, backed up and written to Health Connect stays metric. openGym's
 * weights keep the unit set there.
 */
enum class Units {
    METRIC, IMPERIAL;

    private val imperial get() = this == IMPERIAL

    /** "5.2 km", "3.2 mi". */
    fun distance(m: Double): String = if (imperial) "%.1f mi".format(m / METRES_PER_MILE) else "%.1f km".format(m / 1000)

    /** A walk, run or ride, a short one in the smaller unit: "640 m", "850 ft". */
    fun shortDistance(m: Int): String {
        val feet = m / METRES_PER_FOOT
        return when {
            !imperial && m < 1000 -> "$m m"
            imperial && feet < 1000 -> "${(feet / 10).roundToInt() * 10} ft"
            else -> distance(m.toDouble())
        }
    }

    val weightUnit: String get() = if (imperial) "lb" else "kg"

    /** [kg], or a difference in it, in [weightUnit]. */
    fun weight(kg: Double): Double = if (imperial) kg / KG_PER_POUND else kg

    /** A weight typed in [weightUnit], in kg. */
    fun toKg(typed: Double): Double = if (imperial) typed * KG_PER_POUND else typed

    /** "178 cm", "5 ft 10 in". */
    fun height(cm: Double): String = if (imperial) feetAndInches(cm).let { (ft, inch) -> "$ft ft $inch in" } else "${cm.roundToInt()} cm"

    val degrees: String get() = if (imperial) "°F" else "°C"

    /** A temperature of [c] °C in [degrees]. */
    fun temperature(c: Double): Double = if (imperial) c * 9 / 5 + 32 else c

    /** A change of [c] °C in [degrees]: a difference has no 32 to add. */
    fun temperatureChange(c: Double): Double = if (imperial) c * 9 / 5 else c

    companion object {
        private const val METRES_PER_MILE = 1609.344
        private const val METRES_PER_FOOT = 0.3048
        private const val KG_PER_POUND = 0.45359237
        private const val CM_PER_INCH = 2.54

        /** [cm] to the nearest inch. */
        fun feetAndInches(cm: Double): Pair<Int, Int> = (cm / CM_PER_INCH).roundToInt().let { it / 12 to it % 12 }

        fun toCm(feet: Int, inches: Double): Double = (feet * 12 + inches) * CM_PER_INCH
    }
}

/** The illness flag's sentence in [u]. */
internal fun IllnessCard.text(u: Units): String =
    if (u == Units.METRIC) framing else illnessFraming(rrDeltaBpm, tempDeltaC?.let(u::temperatureChange), sustained, u.degrees)

/** The owner's choice of [Units]: metric until they say otherwise, never taken from the phone's language. */
class UnitChoice(context: Context) {
    private val prefs = context.getSharedPreferences("units", Context.MODE_PRIVATE)
    private val _units = MutableStateFlow(Units.entries.firstOrNull { it.name == prefs.getString("units", null) } ?: Units.METRIC)
    val units: StateFlow<Units> = _units.asStateFlow()

    fun set(u: Units) {
        prefs.edit().putString("units", u.name).apply()
        _units.value = u
    }
}

/** The units on screen; provided by the app shell. */
val LocalUnits = staticCompositionLocalOf { Units.METRIC }
