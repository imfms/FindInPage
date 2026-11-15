package dev.findinpage.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Point
import android.os.Build
import android.view.Surface
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.max

/**
 * How much of each screen edge the status and navigation bars take.
 *
 * Accessibility overlays sit above the system bars, so the system does not keep them out of
 * the bars' way the way it does for app windows; each overlay has to leave the room itself.
 */
object SystemBars {

    /** [screen] is the full height of the display, bars included. */
    class Edges(val top: Int, val bottom: Int, val left: Int, val right: Int, val screen: Int)

    @SuppressLint("InternalInsetResource", "DiscouragedApi")
    fun edges(ctx: Context, wm: WindowManager): Edges {
        var top = 0
        var bottom = 0
        var left = 0
        var right = 0
        val screenWidth: Int
        val screenHeight: Int
        val usable = ctx.resources.displayMetrics
        @Suppress("DEPRECATION")
        val rotation = wm.defaultDisplay.rotation
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = wm.currentWindowMetrics
            val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            top = bars.top
            bottom = bars.bottom
            left = bars.left
            right = bars.right
            screenWidth = metrics.bounds.width()
            screenHeight = metrics.bounds.height()
        } else {
            val real = Point()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealSize(real)
            screenWidth = real.x
            screenHeight = real.y
        }
        // Where the insets come back empty, fall back to "screen minus the part apps may use".
        bottom = max(bottom, screenHeight - usable.heightPixels)
        val side = screenWidth - usable.widthPixels
        if (side > 0 && left == 0 && right == 0) {
            // In landscape the navigation bar sits on the side that was the bottom.
            if (rotation == Surface.ROTATION_270) left = side else right = side
        }
        if (top == 0) {
            val id = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
            if (id != 0) top = ctx.resources.getDimensionPixelSize(id)
        }
        return Edges(top, max(0, bottom), left, right, screenHeight)
    }
}
