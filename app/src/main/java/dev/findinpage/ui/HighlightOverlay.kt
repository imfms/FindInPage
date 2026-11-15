package dev.findinpage.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.view.View
import android.view.WindowManager
import dev.findinpage.core.FindEngine

/**
 * A see-through, untouchable layer over the whole screen that paints the highlights.
 * It draws on top of the app's text, so the fills are translucent to keep the text readable.
 */
class HighlightOverlay(ctx: Context, private val wm: WindowManager) {

    private val view = MarksView(ctx)
    private var shown = false

    fun show() {
        if (shown) return
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        )
        lp.title = "FindInPage highlights"
        if (Build.VERSION.SDK_INT >= 30) {
            lp.fitInsetsTypes = 0
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        shown = wm.addSafely(view, lp)
    }

    fun hide() {
        if (!shown) return
        wm.removeSafely(view)
        shown = false
    }

    fun set(marks: List<FindEngine.Mark>) {
        if (marks.isEmpty() && view.marks.isEmpty()) return
        view.marks = marks
        view.invalidate()
    }

    fun clear() = set(emptyList())

    private class MarksView(ctx: Context) : View(ctx) {

        var marks: List<FindEngine.Mark> = emptyList()

        private val density = resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val origin = IntArray(2)
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            if (marks.isEmpty()) return
            getLocationOnScreen(origin)
            canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
            // The current occurrence goes last so its outline is never painted over.
            for (m in marks) if (!m.current) draw(canvas, m)
            for (m in marks) if (m.current) draw(canvas, m)
        }

        private fun draw(canvas: Canvas, m: FindEngine.Mark) {
            val radius = 3 * density
            rect.set(m.box.left - 1.5f * density, m.box.top - density, m.box.right + 1.5f * density, m.box.bottom + density)
            val color = if (m.current) CURRENT else OTHER
            if (m.coarse) {
                // Only the block is known, not the words: a light wash and an outline.
                fill.color = withAlpha(color, 0x30)
                canvas.drawRoundRect(rect, radius, radius, fill)
                line.color = withAlpha(color, 0xFF)
                line.strokeWidth = (if (m.current) 2.5f else 1.5f) * density
                canvas.drawRoundRect(rect, radius, radius, line)
                return
            }
            fill.color = withAlpha(color, if (m.current) 0x80 else 0x66)
            canvas.drawRoundRect(rect, radius, radius, fill)
            if (m.current) {
                line.color = INK
                line.strokeWidth = 2 * density
                canvas.drawRoundRect(rect, radius, radius, line)
                // A pale hairline outside the dark one keeps it visible on dark pages.
                rect.inset(-1.5f * density, -1.5f * density)
                line.color = 0x99FFFFFF.toInt()
                line.strokeWidth = density
                canvas.drawRoundRect(rect, radius + density, radius + density, line)
            }
        }

        private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)

        private companion object {
            const val OTHER = 0xFFE58F
            const val CURRENT = 0xFF9F1C
            const val INK = 0xFF17191E.toInt()
        }
    }
}
