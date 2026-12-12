package io.github.mangi.eta.ui.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartSpecParserTest {
    @Test
    fun rejectsNonFiniteAndOutOfFloatRangeValues() {
        val spec = ChartSpecParser.parse("""{"type":"line","values":[1,1e999,-1e999,2]}""")
        assertNotNull(spec)
        assertEquals(listOf(1f, 2f), spec!!.series.single().values)
        assertTrue(spec.maxValue.isFinite())
        assertTrue(spec.minValue.isFinite())
    }

    @Test
    fun rejectsSeriesContainingOnlyNonFiniteValues() {
        assertNull(ChartSpecParser.parse("""{"type":"donut","values":[1e999,-1e999]}"""))
    }

    @Test
    fun parsesNegativeFiniteValuesForAxisCharts() {
        val spec = ChartSpecParser.parse("""{"type":"bar","values":[-10,5]}""")
        assertEquals(-10f, spec!!.minValue)
        assertEquals(5f, spec.maxValue)
    }

    @Test
    fun donutDropsNegativeSlicesAndRejectsNoPositiveTotal() {
        val spec = ChartSpecParser.parse("""{"type":"donut","values":[10,-5,20]}""")
        assertEquals(listOf(10f, 20f), spec!!.series.single().values)
        assertNull(ChartSpecParser.parse("""{"type":"donut","values":[-10,0]}"""))
    }
}
