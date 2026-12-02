package app.strap.ui.activity

import app.strap.integrations.GymSet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RankingTest {
    private fun set(w: Double?, reps: Int?, done: Boolean = true, warmup: Boolean = false) = GymSet(w, reps, done, warmup, null, null, null, null, null)

    @Test
    fun aFirstIsNotARecord() = assertNull(Ranking.rank(30.0, listOf(10.0, 20.0)))

    @Test
    fun theTopThreeArePlaced() {
        val others = listOf(10.0, 20.0, 25.0, 40.0)
        assertEquals(1, Ranking.rank(50.0, others))
        assertEquals(2, Ranking.rank(30.0, others))
        assertEquals(3, Ranking.rank(22.0, others))
        assertNull(Ranking.rank(15.0, others))
    }

    @Test
    fun matchingIsNotARecord() = assertNull(Ranking.rank(40.0, listOf(10.0, 20.0, 40.0)))

    @Test
    fun nothingIsNoRecord() = assertNull(Ranking.rank(0.0, listOf(1.0, 2.0, 3.0)))

    @Test
    fun oneRepMaxWeighsRepsAgainstWeight() {
        val five = Ranking.e1rm(set(100.0, 5))!!
        val one = Ranking.e1rm(set(105.0, 1))!!
        assert(five > one)
        assertNull(Ranking.e1rm(set(100.0, 5, warmup = true)))
        assertNull(Ranking.e1rm(set(100.0, 5, done = false)))
    }

    @Test
    fun placingsNameEachMeasure() {
        val p = Ranking.placings(9.0, listOf(1.0, 2.0, 3.0), listOf(Triple("Score", { x: Double -> x }, { v: Double -> "$v" })))
        assertEquals(listOf(Placing("Score", "9.0", 1, 4)), p)
    }
}
