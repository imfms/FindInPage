package dev.findinpage.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The stretches of the page that have been read, in document coordinates.
 *
 * Usually one stretch that grows as the page is scrolled. When the user flings past part of
 * the page, that part was never read, so a second stretch starts further on and a gap is
 * left between them. Occurrences may be hiding in a gap, which is why stepping from one
 * occurrence to the next is only allowed within a single stretch.
 */
class Spans {

    class Span(var from: Float, var to: Float)

    private val items = ArrayList<Span>()

    val size: Int get() = items.size

    fun clear() = items.clear()

    fun first(): Span? = items.firstOrNull()

    fun last(): Span? = items.lastOrNull()

    /** Every stretch read so far, in page order. */
    fun all(): List<Span> = items.map { Span(it.from, it.to) }

    /** The one stretch, when everything read so far is contiguous. */
    fun single(): Span? = if (items.size == 1) items[0] else null

    /** Records [from]..[to] as read, joining it with every stretch it touches. */
    fun add(from: Float, to: Float) {
        var a = from
        var b = to
        val it = items.iterator()
        while (it.hasNext()) {
            val s = it.next()
            if (s.from <= b + JOIN && s.to >= a - JOIN) {
                a = min(a, s.from)
                b = max(b, s.to)
                it.remove()
            }
        }
        var i = 0
        while (i < items.size && items[i].from < a) i++
        items.add(i, Span(a, b))
    }

    /** The stretch that contains [position], if it has been read. */
    fun at(position: Float): Span? = items.firstOrNull { position >= it.from - JOIN && position <= it.to + JOIN }

    /** The stretch containing [position], or failing that the one closest to it. */
    fun near(position: Float): Span? = at(position) ?: items.minByOrNull {
        if (position < it.from) abs(it.from - position) else abs(position - it.to)
    }

    private companion object {
        /** Stretches this close are treated as touching. */
        const val JOIN = 2f
    }
}
