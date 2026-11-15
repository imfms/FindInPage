package dev.findinpage.core

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.util.Log
import android.view.ViewConfiguration
import dev.findinpage.BuildConfig
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Scrolls the app under the overlay by dragging on the screen, the way a finger would.
 *
 * A drag works in every app, moves the page by a chosen distance, and is cancelled by the
 * system the moment the user touches the screen, which is exactly the "touch to stop"
 * behaviour wanted while auto-scrolling.
 */
class Scroller(private val service: AccessibilityService) {

    enum class Outcome { COMPLETED, CANCELLED, FAILED }

    /** A drag has to travel this far before apps start scrolling; it does not count as scroll. */
    val slop: Int = ViewConfiguration.get(service).scaledTouchSlop

    /**
     * Drags from ([x], [fromY]) to ([x], [toY]), then holds there before lifting so the page
     * stops dead instead of coasting.
     */
    suspend fun drag(x: Float, fromY: Float, toY: Float): Outcome =
        // Never abandon a drag half-way: the first stroke leaves the finger down, and only
        // the second one lifts it. Callers check for cancellation once this returns.
        withContext(NonCancellable) {
            val move = Path().apply {
                moveTo(x, fromY)
                lineTo(x, toY)
            }
            val moving = GestureDescription.StrokeDescription(move, 0, MOVE_MS, true)
            val first = dispatch(moving)
            if (first != Outcome.COMPLETED) return@withContext first

            // Resting perfectly still sends no touch events at all, and on many Android
            // versions lifting after silence still flings with the speed of the last
            // movement. A tiny sideways wobble keeps events coming that say "not moving".
            val rest = Path().apply {
                moveTo(x, toY)
                repeat(WOBBLES) {
                    lineTo(x + WOBBLE_PX, toY)
                    lineTo(x, toY)
                }
            }
            dispatch(moving.continueStroke(rest, 0, REST_MS, false))
        }

    private suspend fun dispatch(stroke: GestureDescription.StrokeDescription): Outcome =
        suspendCancellableCoroutine { continuation ->
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(description: GestureDescription) {
                    if (continuation.isActive) continuation.resume(Outcome.COMPLETED)
                }

                override fun onCancelled(description: GestureDescription) {
                    if (BuildConfig.DEBUG) Log.d("FindInPage", "drag cancelled by the system")
                    if (continuation.isActive) continuation.resume(Outcome.CANCELLED)
                }
            }
            val accepted = runCatching { service.dispatchGesture(gesture, callback, null) }.getOrDefault(false)
            if (!accepted && continuation.isActive) continuation.resume(Outcome.FAILED)
        }

    companion object {
        const val MOVE_MS = 220L

        /** Longer than the 100 ms window apps measure fling speed over. */
        const val REST_MS = 140L
        private const val WOBBLES = 4
        private const val WOBBLE_PX = 3f

        /** How long a whole drag occupies the touch screen. */
        const val TOTAL_MS = MOVE_MS + REST_MS
    }
}
