package dev.findinpage.core

/**
 * How fast auto-scrolling goes. Slower gives each screen more time to come to rest and to
 * load, and at what looks like the end of a page waits for more of it to load. Faster gets
 * through a long page that does not load anything sooner.
 */
enum class ScrollSpeed(
    /** How long the drag itself takes, and how long the finger then rests before lifting. */
    val moveMs: Long,
    val restMs: Long,
    /** After a drag, wait at least [settleMinMs], until nothing has scrolled for [settleQuietMs], but no longer than [settleMaxMs]. */
    val settleMinMs: Long,
    val settleQuietMs: Long,
    val settleMaxMs: Long,
    /** When a drag gets nowhere, how long to wait before trying once more. */
    val endWaitMs: Long,
    /**
     * When the page says it has ended while looking for more, how long to wait for it to
     * load more (feeds and chats do once their end is reached) before believing it.
     */
    val loadWaitMs: Long,
) {
    // The rest is kept above 100 ms in every case: apps measure fling speed over the last
    // 100 ms of a touch, and resting that long makes the page stop dead.
    FAST(moveMs = 130, restMs = 110, settleMinMs = 40, settleQuietMs = 50, settleMaxMs = 400, endWaitMs = 120, loadWaitMs = 0),
    NORMAL(moveMs = 220, restMs = 140, settleMinMs = 100, settleQuietMs = 90, settleMaxMs = 700, endWaitMs = 150, loadWaitMs = 0),
    SLOW(moveMs = 320, restMs = 160, settleMinMs = 350, settleQuietMs = 200, settleMaxMs = 1500, endWaitMs = 1200, loadWaitMs = 1500);

    /** How long one drag occupies the touch screen. */
    val gestureMs: Long get() = moveMs + restMs
}
