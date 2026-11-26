package dev.findinpage.core

/** A rectangle in pixels. Plain data so the bookkeeping can be unit-tested off-device. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    fun shifted(dy: Float): Box = if (dy == 0f) this else Box(left, top + dy, right, bottom + dy)

    fun intersects(o: Box): Boolean = left < o.right && o.left < right && top < o.bottom && o.top < bottom
}

/** Where a piece of text sits relative to the part of the screen that scrolls. */
object Zone {
    /** Outside the scrolling area, above its middle (title bars, tabs). */
    const val ABOVE = 0

    /** Inside the scrolling area. If nothing scrolls, everything is here. */
    const val SCROLL = 1

    /** Outside the scrolling area, below its middle (bottom navigation). */
    const val BELOW = 2
}

/**
 * A text node inside the scrolling area, reduced to what is needed to tell how far the
 * content moved between two reads: an identity ([key]) and its vertical edges.
 * An edge that coincides with the viewport edge may be cut off and is not trusted.
 */
class Anchor(
    val key: Long,
    val top: Int,
    val bottom: Int,
    val clipTop: Boolean,
    val clipBottom: Boolean,
    /**
     * A single character inside a text node rather than the node itself. These come and go
     * with what the app is ready to report, so their mere presence or absence means nothing.
     */
    val probe: Boolean = false,
)

/** One occurrence of the query as it appears on screen in a single read. */
class Hit(
    /** Same for the same character position in the same text; not unique across list rows. */
    val key: Long,
    /** Screen coordinates, one box per visual line. */
    val boxes: List<Box>,
    val before: String,
    val text: String,
    val after: String,
    val zone: Int,
    /** Only the bounds of the whole text node are known, not of the matched characters. */
    val coarse: Boolean,
    /** Cut off by the viewport edge: drawn, but not counted until it is fully in view. */
    val partial: Boolean,
    /** [Anchor.key] of the text node it is in, or 0. Used to spot text that is pinned in place. */
    val anchor: Long = 0L,
    /** Which of the query's words this is, from 0. Decides the highlight colour. */
    val term: Int = 0,
) {
    /** The same hit, known to sit in an element that stays put while the page scrolls under it. */
    fun pinned(viewport: Box): Hit {
        val zone = if (boxes.isNotEmpty() && boxes[0].centerY >= viewport.centerY) Zone.BELOW else Zone.ABOVE
        return Hit(key, boxes, before, text, after, zone, coarse, partial = false, anchor = anchor, term = term)
    }
}

/** Everything one read of the screen produced. */
class Snapshot(
    val windowId: Int,
    val pkg: String,
    /** Visible bounds of the scrolling area, or null when nothing on screen scrolls vertically. */
    val viewport: Box?,
    /** Whether the scrolling area reports it can scroll further; null when it does not say. */
    val canForward: Boolean?,
    val canBackward: Boolean?,
    val anchors: List<Anchor>,
    val hits: List<Hit>,
    /** Some character positions were not ready yet (web content loads them lazily); read again soon. */
    val pendingDetail: Boolean,
    /** The query is a regular expression that took too long on this screen's text; nothing was matched. */
    val slow: Boolean = false,
    /**
     * Things floating over the scrolling area that take a touch (an add button, say). A drag
     * that starts on one of them does not reach the page.
     */
    val obstacles: List<Box> = emptyList(),
)
