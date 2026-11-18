package dev.findinpage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShiftTest {

    private val viewportTop = 100
    private val viewportBottom = 1100

    /** A text block at [top]..[top + height], cut to the viewport the way the system reports it. */
    private fun block(key: Long, top: Int, height: Int = 60): Anchor? {
        val bottom = top + height
        if (bottom <= viewportTop || top >= viewportBottom) return null
        val t = maxOf(top, viewportTop)
        val b = minOf(bottom, viewportBottom)
        return Anchor(key, t, b, t <= viewportTop + 1, b >= viewportBottom - 1)
    }

    /** Twenty distinct paragraphs 100px apart, scrolled by [scroll]. */
    private fun page(scroll: Int, extra: List<Anchor> = emptyList()): List<Anchor> =
        (0 until 40).mapNotNull { block(1000L + it, 100 + it * 100 - scroll) } + extra

    @Test
    fun identicalReadsAreTheSame() {
        assertTrue(Shift.same(page(0), page(0)))
        assertFalse(Shift.same(page(0), page(10)))
        assertEquals(0, Shift.measure(page(0), page(0)))
    }

    @Test
    fun measuresForwardAndBackwardScroll() {
        assertEquals(430, Shift.measure(page(0), page(430)))
        assertEquals(-430, Shift.measure(page(900), page(470)))
    }

    @Test
    fun usesTheBottomEdgeWhenTheTopIsCutOff() {
        // Scrolling by 730 leaves only blocks whose tops were visible before; scroll a little
        // more so the first visible block is cut at the top in the second read.
        assertEquals(745, Shift.measure(page(0), page(745)))
    }

    @Test
    fun noOverlapIsUnknownNotZero() {
        assertNull(Shift.measure(page(0), page(1500)))
    }

    @Test
    fun pinnedHeaderDoesNotMaskMovement() {
        val pinned = listOf(Anchor(7L, 100, 160, true, false), Anchor(8L, 100, 160, true, false))
        assertEquals(300, Shift.measure(page(0, pinned), page(300, pinned)))
    }

    @Test
    fun pinnedHeaderAloneDoesNotClaimNothingMoved() {
        val pinned = listOf(Anchor(7L, 200, 260, false, false))
        assertNull(Shift.measure(page(0, pinned), page(1500, pinned)))
    }

    @Test
    fun wobblingPinnedBarIsNotMovement() {
        // The page moved a whole screen (nothing overlaps) while a pinned bar shifted by 2px.
        val before = page(0, listOf(Anchor(7L, 200, 260, false, false)))
        val after = page(1500, listOf(Anchor(7L, 202, 262, false, false)))
        assertNull(Shift.measure(before, after))
        assertNull(Shift.measure(before, after, expected = 700))
    }

    @Test
    fun knownPinnedTextDoesNotVote() {
        val pinned = listOf(Anchor(7L, 200, 260, false, false))
        // Nothing but the pinned bar is on both reads, and it is ignored: unknown, not zero.
        assertNull(Shift.measure(page(0, pinned), page(0, pinned).filter { it.key == 7L }, ignore = setOf(7L)))
        assertEquals(300, Shift.measure(page(0, pinned), page(300, pinned), ignore = setOf(7L)))
    }

    @Test
    fun aSingleWitnessMustAgreeWithTheDrag() {
        val before = listOf(Anchor(1L, 600, 660, false, false), Anchor(2L, 900, 960, false, false))
        val after = listOf(Anchor(1L, 100, 160, false, false), Anchor(3L, 800, 860, false, false))
        assertEquals(500, Shift.measure(before, after))
        assertEquals(500, Shift.measure(before, after, expected = 520))
        assertNull(Shift.measure(before, after, expected = 40))
    }

    @Test
    fun characterProbesAppearingIsNotAChange() {
        // Nothing moved; the app merely became able to report character positions.
        val probes = (0 until 12).map { Anchor(5000L + it, 300 + it * 40, 340 + it * 40, false, false, probe = true) }
        assertEquals(0, Shift.measure(page(0), page(0, probes)))
        assertEquals(0, Shift.measure(page(0, probes), page(0)))
        assertTrue(Shift.same(page(0), page(0, probes)))
    }

    @Test
    fun sortsPinnedFromMovingText() {
        val pinned = listOf(Anchor(7L, 100, 160, true, false))
        val still = HashSet<Long>()
        val moved = HashSet<Long>()
        Shift.sort(page(0, pinned), page(300, pinned), still, moved)
        assertEquals(setOf(7L), still)
        assertTrue(moved.isNotEmpty())
        assertFalse(7L in moved)
    }

    @Test
    fun textRunningOffBothEndsIsNotTakenForPinned() {
        // One long block that fills the viewport: its visible bounds never change.
        val block = listOf(Anchor(9L, viewportTop, viewportBottom, true, true))
        val still = HashSet<Long>()
        val moved = HashSet<Long>()
        Shift.sort(page(0, block), page(300, block), still, moved)
        assertFalse(9L in still)
        assertFalse(9L in moved)
    }

    @Test
    fun contentGrowingInPlaceIsNotAMoveWhenNothingScrolled() {
        // The last rows of a feed stay put while new rows and a moved footer replace what
        // was below them: much changed, nothing moved.
        val before = (0 until 6).map { Anchor(100L + it, 200 + it * 100, 260 + it * 100, false, false) } +
            listOf(Anchor(900L, 820, 880, false, false))
        val after = (0 until 6).map { Anchor(100L + it, 200 + it * 100, 260 + it * 100, false, false) } +
            (0 until 4).map { Anchor(200L + it, 800 + it * 100, 860 + it * 100, false, it == 3) }
        assertNull(Shift.measure(before, after))
        assertEquals(0, Shift.measure(before, after, unscrolled = true))
        // It never overrides text that did move.
        val moved = after.map { Anchor(it.key, it.top - 300, it.bottom - 300, it.clipTop, it.clipBottom) }
        assertEquals(300, Shift.measure(before, moved, unscrolled = true))
    }

    @Test
    fun aFooterPushedDownByNewRowsIsNotThePageMoving() {
        // Rows stay put; the footer, fully in view both times, moves down by 300px.
        val rows = (0 until 6).map { Anchor(100L + it, 200 + it * 100, 260 + it * 100, false, false) }
        val before = rows + Anchor(900L, 820, 860, false, false)
        val after = rows + (0 until 3).map { Anchor(200L + it, 800 + it * 100, 860 + it * 100, false, false) } +
            Anchor(900L, 1120, 1160, false, false)
        assertEquals(0, Shift.measure(before, after, unscrolled = true))
        assertNull(Shift.measure(before, after))
    }

    @Test
    fun afterOurDragMovedTextWinsOverPinnedText() {
        // Three pinned bits stay put while two overlapping rows moved as far as we dragged.
        val pinned = (0 until 3).map { Anchor(700L + it, 110 + it * 40, 140 + it * 40, false, false) }
        val before = pinned + listOf(Anchor(1L, 800, 860, false, false), Anchor(2L, 900, 960, false, false))
        val after = pinned + listOf(Anchor(1L, 500, 560, false, false), Anchor(2L, 600, 660, false, false))
        assertEquals(300, Shift.measure(before, after, expected = 300))
    }

    @Test
    fun sharedCountsTextOnBothReadsWhereverItIs() {
        assertEquals(3, Shift.shared(page(0), page(0).take(3)))
        // Scrolled: the same text, elsewhere.
        assertTrue(Shift.shared(page(0), page(500)) > 0)
        // A different page entirely.
        assertEquals(0, Shift.shared(page(0), (0 until 5).map { Anchor(90_000L + it, 200 + it * 100, 260 + it * 100, false, false) }))
        // Character probes only count when asked for.
        val probes = listOf(Anchor(5L, 300, 340, false, false, probe = true))
        assertEquals(0, Shift.shared(probes, probes))
        assertEquals(1, Shift.shared(probes, probes, probes = true))
    }

    @Test
    fun repeatedRowsDoNotVote() {
        // A list whose rows all read the same: nothing can be paired, so nothing is claimed.
        fun rows(scroll: Int) = (0 until 40).mapNotNull { block(5L, 100 + it * 100 - scroll) }
        assertNull(Shift.measure(rows(0), rows(200)))
    }

    @Test
    fun smallContentChangeWithoutMovementIsZero() {
        val before = page(0, listOf(Anchor(50L, 500, 540, false, false)))
        val after = page(0, listOf(Anchor(51L, 500, 540, false, false)))
        assertEquals(0, Shift.measure(before, after))
    }
}
