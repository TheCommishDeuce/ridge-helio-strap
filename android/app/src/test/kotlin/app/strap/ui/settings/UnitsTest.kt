package app.strap.ui.settings

import app.strap.sync.JournalEntry
import app.strap.ui.today.journalHeadline
import app.strap.ui.today.lastNightCheck
import org.junit.After
import org.junit.Before
import org.junit.Test
import strap.science.IllnessCard
import strap.science.IllnessCheck
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UnitsTest {
    private val locale = Locale.getDefault()
    private val m = Units.METRIC
    private val i = Units.IMPERIAL

    @Before
    fun english() = Locale.setDefault(Locale.US)

    @After
    fun back() = Locale.setDefault(locale)

    @Test
    fun `distances, short ones in the smaller unit`() {
        assertEquals("5.2 km" to "3.2 mi", m.distance(5_200.0) to i.distance(5_200.0))
        assertEquals("0.6 km" to "0.4 mi", m.distance(640.0) to i.distance(640.0))
        assertEquals("640 m" to "0.4 mi", m.shortDistance(640) to i.shortDistance(640))
        assertEquals("260 m" to "850 ft", m.shortDistance(260) to i.shortDistance(260))
        assertEquals("1.0 km" to "0.6 mi", m.shortDistance(1_000) to i.shortDistance(1_000))
    }

    /** The store keeps a weight as a 32-bit float of kilograms: what was typed must read back. */
    @Test
    fun `every weight typed in pounds reads back as typed`() {
        for (tenths in 450..8800) {
            val typed = tenths / 10.0
            assertEquals("%.1f".format(typed), "%.1f".format(i.weight(i.toKg(typed).toFloat().toDouble())))
        }
        assertEquals(80.0, m.toKg(80.0))
    }

    @Test
    fun `a logged weight says its unit, everything else keeps its own`() {
        fun entry(kind: String, amount: Double, unit: String) = JournalEntry("1", kind, Instant.EPOCH, amount, unit, null)
        val weight = entry("weight", i.toKg(150.0).toFloat().toDouble(), "kg")
        assertEquals("Weight · 150 lb", journalHeadline(weight, i))
        assertEquals("Weight · 68 kg", journalHeadline(entry("weight", 68.0, "kg"), m))
        assertEquals("Weight · 68.4 kg", journalHeadline(entry("weight", 68.4f.toDouble(), "kg"), m))
        assertEquals("Caffeine · 95 mg", journalHeadline(entry("caffeine", 95.0, "mg"), i))
    }

    @Test
    fun `height in feet and inches`() {
        assertEquals("178 cm" to "5 ft 10 in", m.height(178.0) to i.height(178.0))
        assertEquals("6 ft 0 in", i.height(182.5)) // 71.85 in: never "5 ft 12 in"
        assertEquals(5 to 10, Units.feetAndInches(parseHeight("5", "10")!!.toDouble()))
        assertEquals(177.8f, parseHeight("5", "10"))
        assertEquals(parseHeight("6", "0"), parseHeight("6", ""))
        assertEquals(178f, parseHeight("178"))
        for (none in listOf("" to "10", "5" to "12", "5" to "x", "12" to "0", "2" to "0")) assertNull(parseHeight(none.first, none.second), "$none")
        assertNull(parseHeight("17"))
    }

    @Test
    fun `a change of temperature is scaled, not shifted`() {
        assertEquals(95.0, i.temperature(35.0))
        assertEquals(0.9, i.temperatureChange(0.5), 1e-9)
        assertEquals(35.0 to 0.5, m.temperature(35.0) to m.temperatureChange(0.5))
        val night = LocalDate.of(2026, 12, 29)
        val card = IllnessCard(night, "watch", false, 2.4, 0.35, emptyList(), "as the science wrote it")
        assertEquals("as the science wrote it", card.text(m))
        assertTrue("skin temperature +0.63°F" in card.text(i), card.text(i))
        assertTrue("Breathing rate +2.4 bpm" in card.text(i))
        val check = IllnessCheck(rrDelta = 0.1, tempDelta = 0.35, nights = 14, needed = 14)
        assertTrue("+0.35°C" in lastNightCheck(night, night.plusDays(1), check, m)!!)
        assertTrue("+0.63°F" in lastNightCheck(night, night.plusDays(1), check, i)!!)
    }
}
