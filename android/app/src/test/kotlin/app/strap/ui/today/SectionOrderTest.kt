package app.strap.ui.today

import app.strap.ui.settings.TodayCard.HEART_STRESS_STEPS
import app.strap.ui.settings.TodayCard.LAST_NIGHT
import app.strap.ui.settings.TodayCard.YOUR_DAY
import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals

class SectionOrderTest {
    private val today = LocalDate.now()
    private val longAgo = System.currentTimeMillis() - 8 * 3_600_000L

    @Test
    fun morningLeadsWithLastNight() = assertEquals(listOf(LAST_NIGHT, HEART_STRESS_STEPS, YOUR_DAY), sectionOrder(today, longAgo, LocalTime.of(7, 30)))

    @Test
    fun daytimeLeadsWithHeartStressSteps() = assertEquals(listOf(HEART_STRESS_STEPS, YOUR_DAY, LAST_NIGHT), sectionOrder(today, longAgo, LocalTime.of(13, 0)))

    @Test
    fun eveningLeadsWithTheDay() = assertEquals(listOf(YOUR_DAY, HEART_STRESS_STEPS, LAST_NIGHT), sectionOrder(today, longAgo, LocalTime.of(21, 0)))

    @Test
    fun aLateWakeIsStillMorning() =
        assertEquals(LAST_NIGHT, sectionOrder(today, System.currentTimeMillis() - 3_600_000L, LocalTime.of(12, 30)).first())

    @Test
    fun aPastDayIsAFinishedDay() = assertEquals(YOUR_DAY, sectionOrder(today.minusDays(1), null, LocalTime.of(7, 0)).first())
}
