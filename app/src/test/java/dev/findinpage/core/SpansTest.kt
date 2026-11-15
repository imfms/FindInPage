package dev.findinpage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SpansTest {

    @Test
    fun overlappingReadsGrowOneStretch() {
        val spans = Spans()
        spans.add(0f, 1000f)
        spans.add(700f, 1700f)
        spans.add(1400f, 2400f)
        val only = spans.single()
        assertNotNull(only)
        assertEquals(0f, only!!.from, 0.01f)
        assertEquals(2400f, only.to, 0.01f)
    }

    @Test
    fun skippingAheadLeavesAGap() {
        val spans = Spans()
        spans.add(0f, 1000f)
        spans.add(5000f, 6000f)
        assertEquals(2, spans.size)
        assertNull(spans.single())
        assertNull(spans.at(3000f))
        assertEquals(0f, spans.at(500f)!!.from, 0.01f)
        assertEquals(5000f, spans.at(5500f)!!.from, 0.01f)
    }

    @Test
    fun readingTheGapJoinsTheStretches() {
        val spans = Spans()
        spans.add(0f, 1000f)
        spans.add(2000f, 3000f)
        spans.add(900f, 2100f)
        assertEquals(1, spans.size)
        assertEquals(3000f, spans.single()!!.to, 0.01f)
    }

    @Test
    fun stretchesStayInPageOrder() {
        val spans = Spans()
        spans.add(5000f, 6000f)
        spans.add(0f, 1000f)
        spans.add(2500f, 3000f)
        assertEquals(0f, spans.first()!!.from, 0.01f)
        assertSame(spans.at(2700f), spans.near(2000f))
        assertSame(spans.at(500f), spans.near(1100f))
    }
}
