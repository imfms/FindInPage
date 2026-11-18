package dev.findinpage.ui

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.LinearLayout

/**
 * Root of the find bar. Takes the back key (before the keyboard does, so the first back
 * while typing closes the keyboard) and reports a finger coming down on the bar.
 */
class BarRoot @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    /** Back was pressed. Returns true when it was used up, which while the bar is open it always is. */
    var onBack: (() -> Boolean)? = null

    /** A finger came down on the bar itself (not outside it). */
    var onTouchDown: (() -> Unit)? = null

    override fun dispatchKeyEventPreIme(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && onBack != null) {
            // Act on the release; the press is taken as well, so nothing else sees half of it.
            if (event.action == KeyEvent.ACTION_DOWN) return true
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled && onBack?.invoke() == true) return true
        }
        return super.dispatchKeyEventPreIme(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) onTouchDown?.invoke()
        return super.dispatchTouchEvent(event)
    }
}
