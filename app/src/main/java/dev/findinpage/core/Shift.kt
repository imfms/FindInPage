package dev.findinpage.core

import kotlin.math.abs
import kotlin.math.max

/**
 * Measures how far the content of the scrolling area moved between two reads by pairing up
 * text nodes that appear in both and comparing their edges.
 */
object Shift {

    private const val PINNED_JITTER = 2

    /** How far a single-witness distance may be from the distance we dragged, in pixels. */
    private const val EXPECTED_SLACK = 64

    /** True when both reads saw exactly the same text at exactly the same place. */
    fun same(a: List<Anchor>, b: List<Anchor>): Boolean {
        var i = 0
        var j = 0
        while (true) {
            // Character probes come and go; only the text nodes themselves are compared.
            while (i < a.size && a[i].probe) i++
            while (j < b.size && b[j].probe) j++
            if (i == a.size || j == b.size) return i == a.size && j == b.size
            val x = a[i++]
            val y = b[j++]
            if (x.key != y.key || x.top != y.top || x.bottom != y.bottom) return false
        }
    }

    /**
     * How many pieces of text appear in both reads, wherever they are. [probes]: count the
     * single characters tracked in long text blocks too.
     */
    fun shared(a: List<Anchor>, b: List<Anchor>, probes: Boolean = false): Int {
        val keys = HashSet<Long>(a.size * 2)
        for (x in a) if (probes || !x.probe) keys.add(x.key)
        var n = 0
        for (y in b) if ((probes || !y.probe) && keys.remove(y.key)) n++
        return n
    }

    /**
     * Sorts the text that appears in both reads into what stayed exactly where it was
     * ([still]) and what moved ([moved]). Only meaningful when the page itself moved: then
     * the text that stayed is pinned in place (a sticky header, a fixed bar on a web page).
     */
    fun sort(prev: List<Anchor>, cur: List<Anchor>, still: MutableSet<Long>, moved: MutableSet<Long>) {
        val prevUnique = HashMap<Long, Anchor?>(prev.size * 2)
        for (a in prev) prevUnique[a.key] = if (prevUnique.containsKey(a.key)) null else a
        val curCount = HashMap<Long, Int>(cur.size * 2)
        for (b in cur) curCount[b.key] = (curCount[b.key] ?: 0) + 1
        for (b in cur) {
            if (curCount[b.key] != 1) continue
            val a = prevUnique[b.key] ?: continue
            // An edge cut off by the viewport sits at the viewport edge wherever the text
            // really is, so only edges that are fully in view say anything.
            val dy = when {
                !a.clipTop && !b.clipTop -> a.top - b.top
                !a.clipBottom && !b.clipBottom -> a.bottom - b.bottom
                else -> continue
            }
            // Web pages place pinned elements with sub-pixel rounding, so allow a pixel or two.
            if (abs(dy) <= PINNED_JITTER) still.add(b.key) else moved.add(b.key)
        }
    }

    /**
     * Pixels the content moved up between [prev] and [cur] (positive = scrolled forward),
     * 0 when it clearly did not move, or null when the two reads cannot be related.
     *
     * Only text that is unique in both reads votes, so repeated list rows cannot pair up
     * with each other. Pinned elements inside the scrolling area (sticky headers, fixed web
     * page bars) stay put, sometimes wobbling by a pixel or two; they must neither outvote
     * content that really moved nor be mistaken for movement themselves. Those already
     * known to be pinned are passed in [ignore].
     *
     * [expected] is how far we ourselves just dragged the page, when we did. A distance
     * supported by a single piece of text is only believed if it roughly agrees with that.
     *
     * [unscrolled]: nothing reported scrolling in between. Then text that stayed put means
     * the page did not move, however much else changed (a feed adding rows in place).
     */
    fun measure(
        prev: List<Anchor>,
        cur: List<Anchor>,
        expected: Int? = null,
        ignore: Set<Long> = emptySet(),
        unscrolled: Boolean = false,
    ): Int? {
        if (prev.isEmpty() || cur.isEmpty()) return null

        val prevUnique = HashMap<Long, Anchor?>(prev.size * 2)
        for (a in prev) prevUnique[a.key] = if (prevUnique.containsKey(a.key)) null else a
        val curCount = HashMap<Long, Int>(cur.size * 2)
        for (b in cur) curCount[b.key] = (curCount[b.key] ?: 0) + 1

        val votes = HashMap<Int, Int>()
        var appeared = 0
        var paired = 0
        for (b in cur) {
            if (curCount[b.key] != 1 || b.key in ignore) continue
            if (!prevUnique.containsKey(b.key)) {
                if (!b.probe) appeared++
                continue
            }
            val a = prevUnique[b.key] ?: continue
            if (!b.probe) paired++
            val dy = when {
                !a.clipTop && !b.clipTop -> a.top - b.top
                !a.clipBottom && !b.clipBottom -> a.bottom - b.bottom
                else -> continue
            }
            votes[dy] = (votes[dy] ?: 0) + 1
        }
        var prevUniqueCount = 0
        for ((key, v) in prevUnique) if (v != null && !v.probe && key !in ignore) prevUniqueCount++
        val gone = prevUniqueCount - paired

        fun around(dy: Int): Int = (votes[dy] ?: 0) + (votes[dy - 1] ?: 0) + (votes[dy + 1] ?: 0)

        var still = 0
        var moved = 0
        var movedVotes = 0
        var movedOwn = 0
        for ((dy, own) in votes) {
            if (abs(dy) <= PINNED_JITTER) {
                still += own
                continue
            }
            val total = around(dy)
            if (total > movedVotes || (total == movedVotes && own > movedOwn)) {
                moved = dy
                movedVotes = total
                movedOwn = own
            }
        }

        val changed = appeared + gone
        val ours = expected != null
        val plausible = !ours || abs(moved - expected!!) <= max(EXPECTED_SLACK, abs(expected) / 2)
        return when {
            // After a drag of ours, text that moved is the page; what stayed is pinned to it.
            // Otherwise the page moved only if most of the text moved with it: a feed adding
            // rows in place shifts its footer and little else.
            movedVotes >= 2 && (ours || movedVotes >= still) -> moved
            movedVotes == 1 && plausible && (still == 0 || (changed > 0 && (ours || still < 2))) -> moved
            movedVotes == 0 && still > 0 && (changed * 4 <= still || unscrolled) -> 0
            !ours && unscrolled && still > movedVotes -> 0
            else -> null
        }
    }
}
