package dev.findinpage.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** An occurrence the session knows about, whether or not it is on screen right now. */
class Match internal constructor(val id: Int, val key: Long, val zone: Int) {
    /**
     * Position in document coordinates: screen position plus how far the page was scrolled
     * when it was seen. For text outside the scrolling area these are plain screen coordinates.
     */
    var top = 0f
        internal set
    var bottom = 0f
        internal set
    var left = 0f
        internal set
    var boxes: List<Box> = emptyList()
        internal set

    var before = ""
        internal set
    var text = ""
        internal set
    var after = ""
        internal set
    var coarse = false
        internal set

    /** [Hit.anchor] of the hit it came from. */
    var anchor = 0L
        internal set

    /** [Hit.term] of the hit it came from. */
    var term = 0
        internal set

    /** Where it was on screen in the read numbered [seen]. */
    var screen: List<Box> = emptyList()
        internal set
    var seen = 0
        internal set

    val height: Float get() = if (boxes.isEmpty()) 0f else boxes[0].height
}

/**
 * All occurrences found so far, in reading order.
 *
 * The page cannot be read beyond what is on screen, so the list grows as the page is
 * scrolled. Every read is folded in with [merge]; an occurrence that was already known
 * is recognised by its text position and its place in the document, not by the view that
 * shows it, because lists reuse views for different rows.
 */
class MatchList {

    val items = ArrayList<Match>()
    private val byKey = HashMap<Long, ArrayList<Match>>()
    private var nextId = 1

    /** Number of the latest read folded in. */
    var stamp = 0
        private set

    fun clear() {
        items.clear()
        byKey.clear()
        stamp++
    }

    fun isOnScreen(m: Match): Boolean = m.seen == stamp

    /** The page is moving and was not read properly: nothing can be said to be on screen. */
    fun nothingOnScreen() {
        stamp++
    }

    fun remove(m: Match) {
        items.remove(m)
        byKey[m.key]?.remove(m)
    }

    /**
     * Folds one read into the list and returns the occurrences now on screen, in reading order.
     * [offset] is how far the page is scrolled at this read, in the same units as [Match.top].
     */
    fun merge(hits: List<Hit>, offset: Float): List<Match> {
        stamp++
        for (h in hits) {
            if (h.partial || h.boxes.isEmpty()) continue
            val dy = if (h.zone == Zone.SCROLL) offset else 0f
            val first = h.boxes[0]
            val top = first.top + dy
            val bottom = first.bottom + dy
            var m = find(h.key, h.zone, top, bottom, first.left, first.height, h.coarse)
            if (m != null && m.seen == stamp) continue // the same spot reported twice in one read
            val isNew = m == null
            if (m == null) {
                if (items.size >= MAX_MATCHES) continue
                m = Match(nextId++, h.key, h.zone)
            }
            val moved = isNew || abs(m.top - top) > 0.5f || abs(m.left - first.left) > 0.5f
            m.top = top
            m.bottom = bottom
            m.left = first.left
            m.boxes = if (dy == 0f) h.boxes else h.boxes.map { it.shifted(dy) }
            m.before = h.before
            m.text = h.text
            m.after = h.after
            m.coarse = h.coarse
            m.anchor = h.anchor
            m.term = h.term
            m.screen = h.boxes
            m.seen = stamp
            if (isNew) {
                byKey.getOrPut(h.key) { ArrayList(1) }.add(m)
                insert(m)
            } else if (moved) {
                items.remove(m)
                insert(m)
            }
        }
        // [items] is kept in reading order, so filtering it keeps that order.
        return items.filter { it.seen == stamp }
    }

    /**
     * Drops occurrences recorded as part of the page whose text turned out to be pinned in
     * place; they are re-added as fixed text by the next [merge].
     */
    fun dropScrolling(anchors: Set<Long>) {
        val it = items.iterator()
        while (it.hasNext()) {
            val m = it.next()
            if (m.zone == Zone.SCROLL && m.anchor in anchors) {
                it.remove()
                byKey[m.key]?.remove(m)
            }
        }
    }

    /**
     * Drops occurrences that should be on screen but were not in the latest read: the app
     * changed its content. [viewTop]..[viewBottom] is the scrolling area in document
     * coordinates, or null when nothing scrolls. Returns true if anything was dropped.
     */
    fun prune(viewTop: Float?, viewBottom: Float?): Boolean {
        var dropped = false
        val it = items.iterator()
        while (it.hasNext()) {
            val m = it.next()
            if (m.seen == stamp) continue
            val expected = m.zone != Zone.SCROLL || viewTop == null || viewBottom == null ||
                (m.top >= viewTop + 2f && m.bottom <= viewBottom - 2f)
            if (expected) {
                it.remove()
                byKey[m.key]?.remove(m)
                dropped = true
            }
        }
        return dropped
    }

    /**
     * When the scroll distance was only estimated, known occurrences seen again land slightly
     * off their recorded place. Returns the correction to add to [offset] that puts them back,
     * or 0 when there is nothing to go by.
     *
     * Corrections up to [maxAbs] are taken from any occurrence. When the estimate may have
     * slipped further, up to [wide]: then only from occurrences that are the one of their
     * kind both on screen and among those known, and only when two or more of them agree,
     * so that two different places with the same text are not taken for one.
     */
    fun realign(hits: List<Hit>, offset: Float, maxAbs: Float, wide: Float = maxAbs): Float {
        val near = realignNear(hits, offset, maxAbs)
        if (near != 0f || wide <= maxAbs) return near
        val onScreen = HashMap<Long, Int>()
        for (h in hits) onScreen[h.key] = (onScreen[h.key] ?: 0) + 1
        val diffs = ArrayList<Float>()
        for (h in hits) {
            if (h.partial || h.zone != Zone.SCROLL || h.boxes.isEmpty() || onScreen[h.key] != 1) continue
            val known = byKey[h.key]?.filter { it.zone == Zone.SCROLL } ?: continue
            val m = known.singleOrNull() ?: continue
            val first = h.boxes[0]
            if (abs(m.left - first.left) > LEFT_TOLERANCE) continue
            val d = m.top - (first.top + offset)
            if (abs(d) <= wide) diffs.add(d)
        }
        if (diffs.size < 2) return 0f
        val median = diffs.sorted()[diffs.size / 2]
        return if (diffs.all { abs(it - median) <= 3f }) median else 0f
    }

    private fun realignNear(hits: List<Hit>, offset: Float, maxAbs: Float): Float {
        val diffs = ArrayList<Float>()
        for (h in hits) {
            if (h.partial || h.zone != Zone.SCROLL || h.boxes.isEmpty()) continue
            val first = h.boxes[0]
            val top = first.top + offset
            var best: Float? = null
            for (m in byKey[h.key] ?: continue) {
                if (m.zone != Zone.SCROLL || abs(m.left - first.left) > LEFT_TOLERANCE) continue
                val d = m.top - top
                if (abs(d) <= maxAbs && (best == null || abs(d) < abs(best))) best = d
            }
            if (best != null) diffs.add(best)
        }
        if (diffs.isEmpty()) return 0f
        diffs.sort()
        val median = diffs[diffs.size / 2]
        val agreeing = diffs.count { abs(it - median) <= 3f }
        return if (agreeing * 2 > diffs.size) median else 0f
    }

    private fun find(key: Long, zone: Int, top: Float, bottom: Float, left: Float, height: Float, coarse: Boolean): Match? {
        val candidates = byKey[key] ?: return null
        val tolerance = max(8f, 0.8f * height)
        var best: Match? = null
        var bestDistance = Float.MAX_VALUE
        for (m in candidates) {
            if (m.zone != zone || abs(m.left - left) > LEFT_TOLERANCE) continue
            // Either edge may be the trustworthy one when a tall block is cut off by the viewport.
            val d = min(abs(m.top - top), abs(m.bottom - bottom))
            if (d <= tolerance && d < bestDistance) {
                best = m
                bestDistance = d
            }
        }
        if (best != null) return best
        // Web content hands out character positions a moment after the text itself, so the
        // same occurrence can show up first as its whole block and then as the exact words
        // inside that block. That is one occurrence, not two.
        for (m in candidates) {
            if (m.zone != zone || m.coarse == coarse) continue
            val inside = if (m.coarse) top >= m.top - tolerance && bottom <= m.bottom + tolerance
            else m.top >= top - tolerance && m.bottom <= bottom + tolerance
            if (inside) return m
        }
        return null
    }

    private fun insert(m: Match) {
        var i = items.size
        while (i > 0 && precedes(m, items[i - 1])) i--
        items.add(i, m)
    }

    /** Reading order: areas top to bottom, then lines top to bottom, then left to right. */
    private fun precedes(a: Match, b: Match): Boolean {
        if (a.zone != b.zone) return a.zone < b.zone
        val sameLine = abs(a.top - b.top) <= 0.5f * min(a.height, b.height)
        return if (sameLine) a.left < b.left else a.top < b.top
    }

    companion object {
        const val MAX_MATCHES = 5000
        private const val LEFT_TOLERANCE = 3f
    }
}
