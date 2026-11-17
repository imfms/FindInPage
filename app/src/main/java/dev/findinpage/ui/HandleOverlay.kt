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
 *
 * It is always on screen, over whatever the user is doing, so it is kept small and fades
 * to mostly transparent when left alone. Touching it brings it back.
 */
@SuppressLint("ClickableViewAccessibility")
class HandleOverlay(
    private val ctx: Context,
    private val wm: WindowManager,
    private val prefs: Prefs,
    private val onTap: () -> Unit,
) {
    private val density = ctx.resources.displayMetrics.density

    // What can be touched is a little larger than the tab that is drawn.
    private val width = (TOUCH_WIDTH_DP * density).toInt()
    private val height = (TOUCH_HEIGHT_DP * density).toInt()
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

    private val view = FrameLayout(ctx)
    private val tab = FrameLayout(ctx)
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
        view.contentDescription = ctx.getString(R.string.cd_handle)

        tab.setBackgroundResource(R.drawable.bg_handle)
        val icon = ImageView(ctx)
        icon.setImageResource(R.drawable.ic_search)
        val iconSize = (ICON_DP * density).toInt()
        tab.addView(icon, FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER))
        view.addView(
            tab,
            FrameLayout.LayoutParams(
                (TAB_WIDTH_DP * density).toInt(),
                (TAB_HEIGHT_DP * density).toInt(),
                Gravity.END or Gravity.CENTER_VERTICAL,
            ),
        )

        view.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.rawY
                    downAt = lp.y
                    dragging = false
                    wake()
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
                    restSoon()
                }
                MotionEvent.ACTION_CANCEL -> restSoon()
            }
            true
        }
    }

    fun show() {
        if (shown) return
        place()
        shown = wm.addSafely(view, lp)
        // Shown clearly for a moment so it can be found, then it steps back.
        wake()
        restSoon()
    }

    fun hide() {
        if (!shown) return
        tab.animate().cancel()
        wm.removeSafely(view)
        shown = false
    }

    /** Call when the screen size changed (rotation) to keep the handle on screen. */
    fun reposition() {
        if (!shown) return
        place()
        wm.updateSafely(view, lp)
    }

    /** Fully visible, at once. */
    private fun wake() {
        tab.animate().cancel()
        tab.alpha = 1f
    }

    /** Fades to mostly transparent once it has been left alone for a little while. */
    private fun restSoon() {
        tab.animate().cancel()
        tab.animate().alpha(IDLE_ALPHA).setStartDelay(IDLE_AFTER_MS).setDuration(FADE_MS).start()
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

    private companion object {
        const val TAB_WIDTH_DP = 22
        const val TAB_HEIGHT_DP = 30
        const val ICON_DP = 14
        const val TOUCH_WIDTH_DP = 32
        const val TOUCH_HEIGHT_DP = 48

        /** How see-through the tab is when left alone, and how soon it gets that way. */
        const val IDLE_ALPHA = 0.35f
        const val IDLE_AFTER_MS = 2500L
        const val FADE_MS = 400L
    }
}
