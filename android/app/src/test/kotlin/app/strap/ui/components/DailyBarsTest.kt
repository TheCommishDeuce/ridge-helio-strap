package app.strap.ui.components

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class DailyBarsTest {
    private val last = LocalDate.of(2026, 9, 30)
    private val week = (6L downTo 0L).map(last::minusDays)

    @Test
    fun aHigherDayOutsideTheBarsDoesNotShrinkThem() =
        assertEquals(8_640.0, barsTop(week.associateWith { 8_000.0 } + (last.minusDays(20) to 30_000.0), week, null), 1e-6)

    @Test
    fun aHigherTargetStaysInView() = assertEquals(540.0, barsTop(week.associateWith { 400.0 }, week, 500.0), 1e-6)

    @Test
    fun aWeekOfZerosOrOfNothingStillHasAScale() {
        assertEquals(1.0, barsTop(week.associateWith { 0.0 }, week, null))
        assertEquals(1.0, barsTop(emptyMap(), week, null))
    }
}
