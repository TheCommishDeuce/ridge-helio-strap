package app.strap.integrations

import kotlin.test.Test
import kotlin.test.assertEquals

class WeatherTest {
    @Test
    fun approximateRoundsToATenthOfADegree() {
        assertEquals("51.1", Weather.round(51.0543, Precision.APPROXIMATE.step))
        assertEquals("-3.7", Weather.round(-3.7021, Precision.APPROXIMATE.step))
    }

    @Test
    fun preciseRoundsToAHundredth() = assertEquals("51.05", Weather.round(51.0543, Precision.PRECISE.step))

    @Test
    fun weatherCodesNameTheSky() {
        assertEquals(WeatherKind.CLEAR_NIGHT, WeatherKind.of(0, isDay = false))
        assertEquals(WeatherKind.RAIN, WeatherKind.of(81, isDay = true))
        assertEquals(WeatherKind.SNOW, WeatherKind.of(73, isDay = true))
        assertEquals(WeatherKind.STORM, WeatherKind.of(95, isDay = true))
    }
}
