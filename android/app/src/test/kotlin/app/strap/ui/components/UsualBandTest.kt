package app.strap.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UsualBandTest {
    @Test
    fun tooFewDaysHaveNoBand() = assertNull(usualBand(listOf(50.0, 60.0, 70.0, 80.0)))

    @Test
    fun theBandIsTheMiddleHalf() = assertEquals(30.0 to 70.0, usualBand((1..9).map { it * 10.0 }))
}
