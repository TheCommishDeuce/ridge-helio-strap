package app.strap.ui.biology

import app.strap.ui.settings.Units
import strap.science.BioAge.Term
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BiologyDataTest {
    private val today = LocalDate.of(2026, 10, 26)
    private fun days(range: LongRange, v: Double) = range.associate { today.minusDays(it) to v }

    @Test
    fun `a signal is its last 30 days against the 3 months before`() {
        val s = signal(Signal.Kind.HRV, days(0L..29L, 49.0) + days(30L..119L, 45.0) + days(120L..200L, 90.0), today)!!
        assertEquals(49.0 to 45.0, s.now to s.usual)
        assertEquals(4.0, s.change)
        assertTrue(!s.steady)
        assertEquals(45.0 to 49.0, s.course.first() to s.course.last())
        assertEquals(6.0, signal(Signal.Kind.HRV, days(0L..29L, 48.6) + days(30L..119L, 43.4), today)!!.change) // 49 against 43
        assertTrue(signal(Signal.Kind.SPO2, days(0L..29L, 96.2) + days(30L..119L, 95.8), today)!!.steady)
    }

    @Test
    fun `a signal without a past has no change, and without a present is none`() {
        assertNull(signal(Signal.Kind.HRV, days(0L..35L, 49.0), today)!!.change)
        assertNull(signal(Signal.Kind.HRV, days(40L..90L, 49.0), today))
    }

    @Test
    fun `weight is held against the weigh-in three months before the last`() {
        val s = weightSignal(listOf(today to 79.4, today.minusDays(95) to 80.5, today.minusDays(200) to 85.0, today.minusDays(40) to 80.0))!!
        assertEquals(80.5, s.usual)
        assertEquals(today.minusDays(95), s.since)
        assertEquals(listOf(80.5, 80.0, 79.4), s.course)
        assertNull(weightSignal(listOf(today to 79.4))!!.change)
        assertNull(weightSignal(emptyList()))
    }

    @Test
    fun `weight in pounds adds up in pounds`() {
        val s = weightSignal(listOf(today to 79.4, today.minusDays(95) to 80.5), Units.IMPERIAL)!!
        assertEquals("175.0 lb", s.withUnit(s.now))
        assertEquals(-2.5, s.change!!, 1e-9) // 175.0 against 177.5
        assertEquals("2.5 lb", s.withUnit(-s.change!!))
        assertTrue(!s.steady)
    }

    @Test
    fun `a tip stops asking for more once there is nothing to gain`() {
        assertEquals("About 1,800 more a day, a walk of 20 minutes.", tip(Term.STEPS, 7240.0))
        assertEquals("About 25 more minutes a night. From 6h 30m on it adds nothing.", tip(Term.SHORT_SLEEP, 366.0))
        assertTrue(tip(Term.STRENGTH, 0.0).startsWith("One session"))
        assertTrue(tip(Term.STRENGTH, 76.0).startsWith("You have most of it"))
        listOf(Term.STEPS to 9600.0, Term.REGULARITY to 91.0, Term.STRENGTH to 180.0).forEach { (t, v) -> assertTrue(tip(t, v).startsWith("You have all of it"), "$t") }
    }

    @Test
    fun `years are told in halves`() {
        assertEquals(listOf(null, "half a year", "1 year", "1½ years", "2 years"), listOf(0.2, -0.3, 0.9, -1.4, 2.1).map(::yearsText))
        assertEquals("Barely moves it", effectText(0.1))
        assertEquals("Takes off 1 year", effectText(-1.1))
    }
}
