package dev.findinpage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchListTest {

    private fun hit(key: Long, left: Float, top: Float, zone: Int = Zone.SCROLL, partial: Boolean = false) =
        Hit(key, listOf(Box(left, top, left + 60f, top + 40f)), "before ", "hit", " after", zone, false, partial)

    @Test
    fun keepsReadingOrder() {
        val list = MatchList()
        list.merge(listOf(hit(3, 200f, 500f), hit(1, 50f, 100f), hit(2, 300f, 100f)), 0f)
        assertEquals(listOf(1L, 2L, 3L), list.items.map { it.key })
    }

    @Test
    fun recognisesTheSameOccurrenceAfterScrolling() {
        val list = MatchList()
        list.merge(listOf(hit(1, 50f, 900f)), 0f)
        // Scrolled forward by 600: the same occurrence is now 600px higher on screen.
        val visible = list.merge(listOf(hit(1, 50f, 300f), hit(2, 50f, 1000f)), 600f)
        assertEquals(2, list.items.size)
        assertEquals(2, visible.size)
        assertEquals(900f, list.items[0].top, 0.01f)
        assertEquals(1600f, list.items[1].top, 0.01f)
    }

    @Test
    fun identicalRowsStayDistinct() {
        // A list where every row reads the same: same key, different places.
        val list = MatchList()
        list.merge((0 until 5).map { hit(9, 50f, 100f + it * 150f) }, 0f)
        list.merge((0 until 5).map { hit(9, 50f, 100f + it * 150f) }, 450f)
        // Rows at 100..700 then 550..1150 in document space: two overlap.
        assertEquals(8, list.items.size)
        assertEquals(list.items.map { it.top }.sorted(), list.items.map { it.top })
    }

    @Test
    fun partialHitsAreNotCounted() {
        val list = MatchList()
        val visible = list.merge(listOf(hit(1, 50f, 100f, partial = true), hit(2, 50f, 300f)), 0f)
        assertEquals(1, list.items.size)
        assertEquals(1, visible.size)
    }

    @Test
    fun fixedAreasComeFirstAndLastAndDoNotScroll() {
        val list = MatchList()
        val above = hit(1, 50f, 40f, Zone.ABOVE)
        val below = hit(2, 50f, 1200f, Zone.BELOW)
        list.merge(listOf(below, hit(3, 50f, 500f), above), 0f)
        list.merge(listOf(below, hit(4, 50f, 500f), above), 800f)
        assertEquals(listOf(1L, 3L, 4L, 2L), list.items.map { it.key })
        assertEquals(40f, list.items[0].top, 0.01f)
        assertEquals(1200f, list.items[3].top, 0.01f)
    }

    @Test
    fun pinnedTextStopsCountingAsPartOfThePage() {
        val list = MatchList()
        val viewport = Box(0f, 100f, 700f, 1100f)
        // A bar pinned at the top of the page, first taken for ordinary page content.
        val bar = Hit(1, listOf(Box(20f, 110f, 80f, 150f)), "", "x", "", Zone.SCROLL, false, false, anchor = 77L)
        list.merge(listOf(bar, hit(2, 50f, 600f)), 0f)
        assertEquals(2, list.items.size)

        list.dropScrolling(setOf(77L))
        list.merge(listOf(bar.pinned(viewport), hit(3, 50f, 600f)), 500f)
        list.merge(listOf(bar.pinned(viewport), hit(4, 50f, 600f)), 1000f)

        // Still one entry for the bar, and it comes before everything in the page.
        assertEquals(listOf(1L, 2L, 3L, 4L), list.items.map { it.key })
        assertEquals(Zone.ABOVE, list.items[0].zone)
    }

    @Test
    fun wholeBlockThenExactWordsIsOneOccurrence() {
        val list = MatchList()
        // First only the paragraph's bounds are known, then the words inside it.
        list.merge(listOf(Hit(5, listOf(Box(40f, 300f, 700f, 500f)), "", "x", "", Zone.SCROLL, true, false)), 0f)
        val first = list.items[0]
        list.merge(
            listOf(
                Hit(5, listOf(Box(200f, 340f, 260f, 380f)), "", "x", "", Zone.SCROLL, false, false),
                Hit(6, listOf(Box(300f, 440f, 360f, 480f)), "", "x", "", Zone.SCROLL, false, false),
            ),
            0f,
        )
        assertEquals(2, list.items.size)
        assertSame(first, list.items[0])
        assertTrue(!first.coarse)
    }

    @Test
    fun onScreenTracksTheLatestRead() {
        val list = MatchList()
        list.merge(listOf(hit(1, 50f, 100f)), 0f)
        val first = list.items[0]
        assertTrue(list.isOnScreen(first))
        list.merge(listOf(hit(2, 50f, 100f)), 2000f)
        assertTrue(!list.isOnScreen(first))
        val back = list.merge(listOf(hit(1, 50f, 100f)), 0f)
        assertSame(first, back[0])
    }

    @Test
    fun realignCorrectsAnEstimatedScroll() {
        val list = MatchList()
        list.merge(listOf(hit(1, 50f, 900f), hit(2, 50f, 1000f)), 0f)
        // Really scrolled 600 but estimated 580: known occurrences look 20px off.
        val fix = list.realign(listOf(hit(1, 50f, 300f), hit(2, 50f, 400f)), 580f, 40f)
        assertEquals(20f, fix, 0.01f)
        list.merge(listOf(hit(1, 50f, 300f), hit(2, 50f, 400f)), 580f + fix)
        assertEquals(2, list.items.size)
    }

    @Test
    fun realignFarNeedsTwoOccurrencesOfTheirOwnKindThatAgree() {
        val list = MatchList()
        list.merge(listOf(hit(1, 50f, 900f), hit(2, 50f, 1300f)), 0f)
        // The estimate slipped 660px: too far for the near correction.
        assertEquals(0f, list.realign(listOf(hit(1, 50f, 300f), hit(2, 50f, 700f)), -60f, 40f), 0.01f)
        assertEquals(660f, list.realign(listOf(hit(1, 50f, 300f), hit(2, 50f, 700f)), -60f, 40f, wide = 2000f), 0.01f)
        // One occurrence alone is not enough...
        assertEquals(0f, list.realign(listOf(hit(1, 50f, 300f)), -60f, 40f, wide = 2000f), 0.01f)
        // ...nor two that disagree.
        assertEquals(0f, list.realign(listOf(hit(1, 50f, 300f), hit(2, 50f, 500f)), -60f, 40f, wide = 2000f), 0.01f)
        // Text that is known in more than one place says nothing about which one this is.
        list.merge(listOf(hit(1, 50f, 400f)), 3000f)
        assertEquals(0f, list.realign(listOf(hit(1, 50f, 300f), hit(2, 50f, 700f)), -60f, 40f, wide = 2000f), 0.01f)
    }

    @Test
    fun tallBlockCutAtTheTopIsMatchedByItsBottomEdge() {
        val list = MatchList()
        // A coarse block 400px tall, fully visible, then scrolled so its top is cut at y=100.
        list.merge(listOf(Hit(5, listOf(Box(0f, 300f, 700f, 700f)), "", "x", "", Zone.SCROLL, true, false)), 0f)
        list.merge(listOf(Hit(5, listOf(Box(0f, 100f, 700f, 400f)), "", "x", "", Zone.SCROLL, true, false)), 300f)
        assertEquals(1, list.items.size)
    }
}
