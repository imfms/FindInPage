package dev.findinpage.ui

import android.util.Log
import android.view.View
import android.view.WindowManager

/**
 * Adding and removing overlay windows can fail while the service is being shut down by the
 * system (its window token is already gone). That must never crash the service.
 */
internal fun WindowManager.addSafely(view: View, params: WindowManager.LayoutParams): Boolean =
    try {
        addView(view, params)
        true
    } catch (e: RuntimeException) {
        Log.w("FindInPage", "could not add overlay window: ${e.message}")
        false
    }

internal fun WindowManager.removeSafely(view: View) {
    try {
        removeViewImmediate(view)
    } catch (e: RuntimeException) {
        Log.w("FindInPage", "could not remove overlay window: ${e.message}")
    }
}

internal fun WindowManager.updateSafely(view: View, params: WindowManager.LayoutParams) {
    try {
        updateViewLayout(view, params)
    } catch (e: RuntimeException) {
        Log.w("FindInPage", "could not update overlay window: ${e.message}")
    }
}
