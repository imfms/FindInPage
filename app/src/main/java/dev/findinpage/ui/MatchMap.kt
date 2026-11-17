package dev.findinpage.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import dev.findinpage.R
import dev.findinpage.core.FindEngine
import dev.findinpage.core.Zone
import kotlin.math.abs
import kotlin.math.max

/**
 * The thin strip on the right edge that stands for the whole page: the part read so far, the
 * part on screen now, and a tick for every occurrence. Tapping it goes to the nearest one.
 */
class MatchMap(private val ctx: Context, private val wm: WindowManager, private val onPick: (Int) -> Unit) {

    private val density = ctx.resources.displayMetrics.density
    private val view = Strip(ctx)
    private val lp = WindowManager.LayoutParams(
        (TOUCH_WIDTH_DP * density).toInt(),
        1,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    )
    private var shown = false

    init {
        lp.gravity = Gravity.TOP or Gravity.END
        lp.title = "FindInPage map"
        view.contentDescription = ctx.getString(R.string.map_title)
    }

    /**
     * Shows [map] in the screen band from [top] to [bottom], [right] pixels in from the right
     * edge (clear of a navigation bar there). Too short a band, or no map, hides the strip.
     */
    fun set(map: FindEngine.PageMap?, top: Float, bottom: Float, right: Int) {
        if (map == null || bottom - top < MIN_HEIGHT_DP * density) {
            hide()
            return
        }
        val y = top.toInt()
        val height = (bottom - top).toInt()
        val moved = lp.y != y || lp.height != height || lp.x != right
        lp.y = y
        lp.height = height
        lp.x = right
        view.map = map
        if (!shown) {
            shown = wm.addSafely(view, lp)
        } else if (moved) {
            wm.updateSafely(view, lp)
        }
        view.invalidate()
    }

    fun hide() {
        if (!shown) return
        wm.removeSafely(view)
        shown = false
    }

    private inner class Strip(ctx: Context) : View(ctx) {

        var map: FindEngine.PageMap? = null

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private val ink = ctx.getColor(R.color.ink)

        /** Where each tick was last drawn, for finding the one nearest a tap. */
        private var tickIds = IntArray(0)
        private var tickYs = FloatArray(0)

        override fun onDraw(canvas: Canvas) {
            val m = map ?: return
            val d = density
            val right = width - EDGE_GAP_DP * d
            val left = right - TRACK_WIDTH_DP * d
            val top = END_PAD_DP * d
            val bottom = height - END_PAD_DP * d
            // An end of the page not reached yet gets a faint stretch of its own.
            val unknown = UNKNOWN_SHARE * (bottom - top)
            val pageTop = top + if (m.topKnown) 0f else unknown
            val pageBottom = bottom - if (m.bottomKnown) 0f else unknown
            fun place(at: Float): Float =
                if (m.to <= m.from) pageTop
                else (pageTop + (at - m.from) / (m.to - m.from) * (pageBottom - pageTop)).coerceIn(pageTop, pageBottom)

            val radius = TRACK_WIDTH_DP * d / 2
            // Faint where nothing has been read yet, stronger over what has.
            paint.style = Paint.Style.FILL
            paint.color = withAlpha(ink, UNREAD_ALPHA)
            rect.set(left, top, right, bottom)
            canvas.drawRoundRect(rect, radius, radius, paint)
            paint.color = withAlpha(ink, READ_ALPHA)
            for (span in m.read) {
                rect.set(left, place(span.from), right, place(span.to))
                if (rect.height() > 0f) canvas.drawRoundRect(rect, radius, radius, paint)
            }

            // What is on screen now.
            rect.set(left - d, place(m.viewFrom), right + d, max(place(m.viewTo), place(m.viewFrom) + 4 * d))
            paint.color = withAlpha(0xFFFFFF, THUMB_ALPHA)
            canvas.drawRoundRect(rect, radius + d, radius + d, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = d
            paint.color = withAlpha(ink, OUTLINE_ALPHA)
            canvas.drawRoundRect(rect, radius + d, radius + d, paint)

            // The ticks, the current one last so nothing covers it.
            if (tickIds.size != m.ticks.size) {
                tickIds = IntArray(m.ticks.size)
                tickYs = FloatArray(m.ticks.size)
            }
            for ((i, t) in m.ticks.withIndex()) {
                val y = when (t.zone) {
                    Zone.ABOVE -> top
                    Zone.BELOW -> bottom
                    else -> place(t.at)
                }
                tickIds[i] = t.id
                tickYs[i] = y
            }
            for ((i, t) in m.ticks.withIndex()) if (!t.current) tick(canvas, tickYs[i], left, right, t)
            for ((i, t) in m.ticks.withIndex()) if (t.current) tick(canvas, tickYs[i], left, right, t)
        }

        private fun tick(canvas: Canvas, y: Float, left: Float, right: Float, t: FindEngine.Tick) {
            val d = density
            val half = (if (t.current) CURRENT_TICK_DP else TICK_DP) * d / 2
            val out = (if (t.current) 3f else 2f) * d
            rect.set(left - out, y - half, right + out, y + half)
            paint.style = Paint.Style.FILL
            paint.color = withAlpha(if (t.current) Palette.CURRENT else Palette.word(t.term), 0xFF)
            canvas.drawRoundRect(rect, half, half, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = d
            paint.color = withAlpha(ink, if (t.current) 0xFF else OUTLINE_ALPHA)
            canvas.drawRoundRect(rect, half, half, paint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                nearest(event.y)?.let(onPick)
                performClick()
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        private fun nearest(y: Float): Int? {
            var best = -1
            var bestDistance = Float.MAX_VALUE
            for (i in tickYs.indices) {
                val distance = abs(tickYs[i] - y)
                if (distance < bestDistance) {
                    best = i
                    bestDistance = distance
                }
            }
            return if (best >= 0) tickIds[best] else null
        }

        private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)
    }

    private companion object {
        /** What can be touched is wider than what is drawn. */
        const val TOUCH_WIDTH_DP = 18
        const val TRACK_WIDTH_DP = 4f
        const val EDGE_GAP_DP = 4f
        const val END_PAD_DP = 4f
        const val TICK_DP = 3f
        const val CURRENT_TICK_DP = 5f
        const val MIN_HEIGHT_DP = 80

        /**
         * Share of the strip given to an end of the page that has not been reached yet,
         * enough to make plain the page goes on, however little of it has been read.
         */
        const val UNKNOWN_SHARE = 0.25f

        const val UNREAD_ALPHA = 0x1F
        const val READ_ALPHA = 0x59
        const val THUMB_ALPHA = 0xCC
        const val OUTLINE_ALPHA = 0x99
    }
}
