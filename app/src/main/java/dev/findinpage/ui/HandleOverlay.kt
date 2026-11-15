package dev.findinpage.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import dev.findinpage.Prefs
import dev.findinpage.R
import kotlin.math.abs

/**
 * The small tab on the right screen edge that opens the find bar.
 * Tap to open; drag up or down to move it out of the way.
 */
@SuppressLint("ClickableViewAccessibility")
class HandleOverlay(
    private val ctx: Context,
    private val wm: WindowManager,
    private val prefs: Prefs,
    private val onTap: () -> Unit,
) {
    private val density = ctx.resources.displayMetrics.density
    private val width = (40 * density).toInt()
    private val height = (72 * density).toInt()
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

    private val view = FrameLayout(ctx)
    private val lp = WindowManager.LayoutParams(
        width,
        height,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT,
    )

    private var shown = false
    private var downY = 0f
    private var downAt = 0
    private var dragging = false

    init {
        lp.gravity = Gravity.END or Gravity.TOP
        lp.title = "FindInPage handle"
        view.setBackgroundResource(R.drawable.bg_handle)
        view.alpha = 0.92f
        view.contentDescription = ctx.getString(R.string.cd_handle)
        val icon = ImageView(ctx)
        icon.setImageResource(R.drawable.ic_search)
        val size = (20 * density).toInt()
        view.addView(icon, FrameLayout.LayoutParams(size, size, Gravity.CENTER))

        view.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.rawY
                    downAt = lp.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = e.rawY - downY
                    if (!dragging && abs(dy) > slop) dragging = true
                    if (dragging) {
                        lp.y = clampY((downAt + dy).toInt())
                        wm.updateSafely(view, lp)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) prefs.handleY = lp.y.toFloat() / range() else onTap()
                }
            }
            true
        }
    }

    fun show() {
        if (shown) return
        place()
        shown = wm.addSafely(view, lp)
    }

    fun hide() {
        if (!shown) return
        wm.removeSafely(view)
        shown = false
    }

    /** Call when the screen size changed (rotation) to keep the handle on screen. */
    fun reposition() {
        if (!shown) return
        place()
        wm.updateSafely(view, lp)
    }

    private fun place() {
        lp.y = clampY((prefs.handleY * range()).toInt())
        // Keep clear of a navigation bar that sits on the right edge (landscape).
        lp.x = SystemBars.edges(ctx, wm).right
    }

    private fun range(): Float = (ctx.resources.displayMetrics.heightPixels - height).toFloat().coerceAtLeast(1f)

    private fun clampY(y: Int): Int {
        val margin = (48 * density).toInt()
        val max = (range() - margin).toInt().coerceAtLeast(margin)
        return y.coerceIn(margin, max)
    }
}
