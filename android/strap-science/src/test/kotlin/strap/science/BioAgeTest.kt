package strap.science

import strap.science.BioAge.History
import strap.science.BioAge.Inputs
import strap.science.BioAge.Need
import strap.science.BioAge.NightRow
import strap.science.BioAge.Term
import java.time.LocalDate
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// OpenStrap's worked examples (docs/algorithms/healthspan.md §7), then Ridge's window rules.
class BioAgeTest {
    private fun years(e: BioAge.Estimate, t: Term) = e.part(t)!!.years

    @Test
    fun `A, close to average, reads about 34 to 38`() {
        val e = BioAge.estimate(Inputs(35.0, "male", 58.0, 7000.0, 75.0, 400.0, 0.0, vo2max = 44.0))
        assertEquals(-0.07, years(e, Term.RESTING_HR), 0.005)
        assertEquals(1.22, years(e, Term.STEPS), 0.005)
        assertEquals(-0.93, years(e, Term.VO2MAX), 0.005)
        assertEquals(0.71, years(e, Term.REGULARITY), 0.005)
        assertEquals(0.0, years(e, Term.SHORT_SLEEP))
        assertEquals(0.0, years(e, Term.STRENGTH))
        assertEquals(35.6, e.age, 0.05)
        assertEquals(34 to 38, e.low.roundToInt() to e.high.roundToInt())
        assertEquals(0.61, e.part(Term.STEPS)!!.low, 0.005)
        assertEquals(1.5, e.part(Term.STEPS)!!.high, 1e-9)
    }

    @Test
    fun `B, healthy, reads about 31 to 35`() {
        val e = BioAge.estimate(Inputs(35.0, "male", 55.0, 10000.0, 87.0, 450.0, 40.0, vo2max = 46.4))
        assertEquals(-0.35, years(e, Term.RESTING_HR), 0.005)
        assertEquals(-0.86, years(e, Term.STEPS), 0.005)
        assertEquals(-1.45, years(e, Term.VO2MAX), 0.005)
        assertEquals(-0.49, years(e, Term.REGULARITY), 0.005)
        // Ridge's strength term is Zhang 2026 (D55), about half OpenStrap's -2.03 from Momma 2022.
        assertEquals(-1.00, years(e, Term.STRENGTH), 0.005)
        assertEquals(-0.54, e.part(Term.STRENGTH)!!.high, 0.005)
        assertEquals(32.5, e.age, 0.05)
        assertEquals(31 to 35, e.low.roundToInt() to e.high.roundToInt())
        assertTrue(!e.fitnessCapped)
    }

    @Test
    fun `C, unfit, hits the fitness limit and reads about 36 to 40`() {
        val e = BioAge.estimate(Inputs(35.0, "male", 80.0, 4000.0, 75.0, 400.0, 0.0, vo2max = 30.0))
        assertEquals(2.00, years(e, Term.RESTING_HR), 0.005)
        assertEquals(1.5, years(e, Term.STEPS), 1e-9)
        assertEquals(2.0, years(e, Term.VO2MAX), 1e-9)
        assertTrue(e.fitnessCapped)
        assertEquals(38.4, e.age, 0.05)
        assertEquals(36 to 40, e.low.roundToInt() to e.high.roundToInt())
    }

    @Test
    fun `someone at every median reads their own age, and Ridge leaves VO2max out`() {
        val e = BioAge.estimate(Inputs(35.0, "male", 58.75, 7803.0, 80.9, 420.0, 0.0))
        assertEquals(35.0, e.age, 0.01)
        assertEquals(null, e.part(Term.VO2MAX))
    }

    @Test
    fun `steps blend from 55 to 65 and short sleep only ever adds`() {
        fun steps(age: Double, n: Double) = years(BioAge.estimate(Inputs(age, "male", 58.0, n, 80.9, 420.0, 0.0)), Term.STEPS)
        assertEquals(1.22, steps(55.0, 7000.0), 0.01)
        assertEquals(-0.14, steps(60.0, 7000.0), 0.01)
        assertEquals(-1.51, steps(65.0, 7000.0), 0.01)
        assertEquals(-2.0, steps(65.0, 9000.0), 0.01)
        assertEquals(4.0, years(BioAge.estimate(Inputs(35.0, "male", 58.0, 7803.0, 80.9, 300.0, 0.0)), Term.SHORT_SLEEP))
        assertEquals(0.0, years(BioAge.estimate(Inputs(35.0, "male", 58.0, 7803.0, 80.9, 600.0, 0.0)), Term.SHORT_SLEEP))
    }

    @Test
    fun `strength earns credit as Zhang 2026 measured it, and more never takes it back`() {
        fun strength(m: Double) = years(BioAge.estimate(Inputs(35.0, "male", 58.0, 7803.0, 80.9, 420.0, m)), Term.STRENGTH)
        assertEquals(0.0, strength(0.0))
        assertEquals(-0.56, strength(12.0), 0.01)
        assertEquals(-1.03, strength(42.0), 0.01)
        assertEquals(-1.15, strength(102.0), 0.01)
        assertEquals(strength(102.0), strength(300.0))
        (0..300 step 5).map { strength(it.toDouble()) }.zipWithNext { a, b -> assertTrue(b <= a + 1e-9) }
    }

    @Test
    fun `what is left to gain is the distance to a habit's best, inside the shared limits`() {
        val i = Inputs(35.0, "male", 58.75, 5000.0, 75.1, 420.0, 0.0)
        assertEquals(0.6 * (1.5 + 0.856), BioAge.gain(i, Term.STEPS), 0.01)
        assertEquals(0.6 * 1.15, BioAge.gain(i, Term.STRENGTH), 0.01)
        assertEquals(0.0, BioAge.gain(i, Term.SHORT_SLEEP))
        assertEquals(0.0, BioAge.gain(i, Term.RESTING_HR))
        assertEquals(0.0, BioAge.gain(i.with(Term.REGULARITY, 95.0), Term.REGULARITY))
        // At the ±5-year limit nothing small moves the shown age.
        assertEquals(0.0, BioAge.gain(Inputs(35.0, "male", 110.0, 3000.0, 50.0, 270.0, 0.0), Term.STRENGTH), 1e-9)
    }

    @Test
    fun `the resting-HR reference follows age and sex between band midpoints`() {
        assertEquals(68.75, BioAge.rhrReference(35.0, "male"), 1e-9)
        assertEquals(74.0, BioAge.rhrReference(22.0, "female"))
        assertEquals(70.0, BioAge.rhrReference(79.0, "female"))
        assertEquals(39.7, BioAge.vo2Reference(35.0, "male"), 1e-9)
    }

    private val asOf = LocalDate.of(2026, 10, 26)
    private val dob = LocalDate.of(1991, 4, 26)
    private fun days(n: Long) = (1..n).map { asOf.minusDays(it) }

    private fun window(n: Long, steps: Double = 7803.0, strengthPerDay: Double = 0.0) = BioAge.asOf(
        asOf, dob, "male",
        History(
            rhr = days(n).associateWith { 58.75 },
            wornSteps = days(n).associateWith { steps },
            nights = days(n).associateWith { NightRow(420.0, 80.9) },
            strengthMin = days(n).associateWith { strengthPerDay },
        ),
    )

    @Test
    fun `a full window gives a firm estimate, a month an early one, less nothing`() {
        val full = (window(180) as Card.Shown).value
        assertTrue(!full.early)
        assertEquals(full.age - 2, full.low, 1e-9)
        val early = (window(40) as Card.Shown).value
        assertTrue(early.early)
        assertEquals(early.age + 4, early.high, 1e-9)
        assertEquals("bioage_too_early", (window(20) as Card.Withheld).reason)
    }

    @Test
    fun `strength minutes become a weekly figure, and gaps in the data withhold`() {
        val e = (window(180, strengthPerDay = 40.0 / 7) as Card.Shown).value
        assertEquals(40.0, e.inputs.strengthMinPerWeek, 1e-9)
        // Sessions from before the strap's first day are left out of both sides of the average.
        val newStrap = BioAge.asOf(asOf, dob, "male", History(days(42).associateWith { 58.0 }, days(42).associateWith { 8000.0 },
            days(42).associateWith { NightRow(420.0, 80.0) }, days(180).associateWith { 10.0 }))
        assertEquals(70.0, (newStrap as Card.Shown).value.inputs.strengthMinPerWeek, 1e-9)
        val gappy = BioAge.asOf(asOf, dob, "male", History(days(180).associateWith { 58.0 }, days(180).filterIndexed { i, _ -> i % 3 == 0 }.associateWith { 8000.0 },
            days(180).associateWith { NightRow(420.0, 80.0) }, emptyMap()))
        assertEquals("bioage_few_step_days", (gappy as Card.Withheld).reason)
        assertEquals("bioage_needs_profile", (BioAge.asOf(asOf, dob, null, History(emptyMap(), emptyMap(), emptyMap(), emptyMap())) as Card.Withheld).reason)
    }

    /** [old] steps and strength until four weeks ago, [now] since. */
    private fun changed(n: Long, old: Pair<Double, Double>, now: Pair<Double, Double>) = History(
        days(n).associateWith { 58.75 },
        days(n).associateWith { if (it >= asOf.minusDays(28)) now.first else old.first },
        days(n).associateWith { NightRow(420.0, 80.9) },
        days(n).associateWith { if (it >= asOf.minusDays(28)) now.second else old.second },
    )

    @Test
    fun `the last four weeks give their own age, once there is more than them`() {
        val h = changed(180, 5000.0 to 0.0, 9000.0 to 10.0)
        val firm = (BioAge.asOf(asOf, dob, "male", h) as Card.Shown).value
        val recent = BioAge.recent(asOf, firm, h)!!
        assertEquals(9000.0, recent.inputs.steps, 1e-9)
        assertEquals(70.0, recent.inputs.strengthMinPerWeek, 1e-9)
        assertTrue(recent.age < firm.age - 1 && recent.early)
        val short = changed(50, 5000.0 to 0.0, 9000.0 to 10.0)
        assertEquals(null, BioAge.recent(asOf, (BioAge.asOf(asOf, dob, "male", short) as Card.Shown).value, short))
        val gone = History(h.rhr.filterKeys { it < asOf.minusDays(13) }, h.wornSteps, h.nights, h.strengthMin)
        assertEquals(15, gone.rhr.keys.count { it >= asOf.minusDays(28) })
        assertTrue(BioAge.recent(asOf, firm, gone) != null)
        assertEquals(null, BioAge.recent(asOf, firm, History(h.rhr.filterKeys { it < asOf.minusDays(20) }, h.wornSteps, h.nights, h.strengthMin)))
    }

    @Test
    fun `weeks are the days as they were, empty before the strap and zero without training`() {
        val h = changed(180, 5000.0 to 0.0, 9000.0 to 10.0)
        assertEquals(List(22) { 5000.0 } + List(4) { 9000.0 }, BioAge.weekly(asOf, 26, Term.STEPS, h).map { it ?: 5000.0 })
        assertEquals(listOf(0.0, 70.0), BioAge.weekly(asOf, 26, Term.STRENGTH, h).slice(21..22))
        val new = History(days(10).associateWith { 58.0 }, emptyMap(), emptyMap(), days(180).associateWith { 10.0 })
        assertEquals(listOf(null, null, 30.0, 70.0), BioAge.weekly(asOf, 4, Term.STRENGTH, new))
        assertEquals(listOf(null, null, 58.0, 58.0), BioAge.weekly(asOf, 4, Term.RESTING_HR, new))
        assertEquals(null, BioAge.figures(asOf, 28, new).steps)
    }

    @Test
    fun `what is missing is counted, against a month at least`() {
        val h = History(days(19).associateWith { 58.0 }, days(9).associateWith { 8000.0 }, days(19).associateWith { NightRow(420.0, 80.0) }, emptyMap())
        val n = BioAge.needs(asOf, h)
        assertEquals(listOf(19 to 30, 19 to 15, 9 to 15, 3 to 2, 19 to 15), Need.entries.map(n::getValue))
        assertEquals(0 to 30, BioAge.needs(asOf, History(emptyMap(), emptyMap(), emptyMap(), emptyMap())).getValue(Need.DAYS))
    }
}
