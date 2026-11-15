package dev.findinpage.ui

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.widget.LinearLayout

/** Root of the find bar. Catches the back key before the keyboard does. */
class BarRoot @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    /** Returns true when back was used up (it ended typing). */
    var onBack: (() -> Boolean)? = null

    override fun dispatchKeyEventPreIme(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP && onBack?.invoke() == true) return true
        }
        return super.dispatchKeyEventPreIme(event)
    }
}
