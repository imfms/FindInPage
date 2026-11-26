package dev.findinpage.core

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import dev.findinpage.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The find session: what is being searched for, which occurrences are known, which one is
 * current, and how to get to the next one, scrolling the page when this screen has no more.
 *
 * Everything here runs on the main thread except reading the screen, which is slow and is
 * done on its own thread.
 */
class FindEngine(private val service: AccessibilityService, private val host: Host) {

    interface Host {
        /** [map] is null when there is nothing to show beside the page (nothing found, or nothing scrolls). */
        fun render(state: UiState, marks: List<Mark>, map: PageMap?)

        /** Take the highlights down at once; the page is about to move under them. */
        fun hideMarks()

        /**
         * The page being searched seems to have gone: there is another window to read, the
         * part that scrolls was replaced by another one, or there is no app window at all.
         * Not called for the first read, nor when only scrolling or loading more. The host
         * either closes the search or, if the system is only covering the page for now,
         * sets [paused] before returning.
         */
        fun pageLeft()

        /** Screen area the find bar covers when docked at the top or the bottom, if known. */
        fun obstruction(top: Boolean): Box?

        fun dockBar(top: Boolean)

        fun showResults()
    }

    enum class Notice {
        NONE, NOT_ON_SCREEN, NOT_FOUND, AT_BOTTOM, AT_TOP,
        /** At the bottom (top) with nothing found, but the part of the page above (below) is still unread. */
        AT_BOTTOM_UNREAD_ABOVE, AT_TOP_UNREAD_BELOW,
        GAVE_UP, UNREADABLE, BAD_PATTERN, TOO_SLOW,
    }

    enum class Activity { NONE, SEEKING, SWEEPING, TRAVELLING }

    data class UiState(
        val query: String,
        /** False until the screen has been read for the current query. */
        val ready: Boolean,
        /** 1-based position of the current occurrence among the known ones; 0 when there is none. */
        val index: Int,
        val count: Int,
        /** Parts of the page have not been read yet, so [count] may grow. */
        val more: Boolean,
        val activity: Activity,
        val direction: Int,
        val pages: Int,
        val notice: Notice,
        /**
         * With [Notice.BAD_PATTERN]: where in the typed text the regular expression goes
         * wrong, or -1 if that is not known.
         */
        val problemAt: Int = -1,
    )

    /** [term] is which of the query's words it is, for its colour. */
    class Mark(val box: Box, val current: Boolean, val coarse: Boolean, val term: Int)

    /**
     * Where the occurrences are in the whole page, for the strip beside it. Positions are
     * in the page's own coordinates, the ones [Match.top] uses.
     */
    class PageMap(
        /** The part of the screen the page scrolls in. */
        val viewport: Box,
        /** The page from top to bottom as far as it is known; an end not known yet is where reading stopped. */
        val from: Float,
        val to: Float,
        val topKnown: Boolean,
        val bottomKnown: Boolean,
        /** The stretches read so far; the rest has not been seen. */
        val read: List<Spans.Span>,
        /** What is on screen now. */
        val viewFrom: Float,
        val viewTo: Float,
        val ticks: List<Tick>,
    )

    /** One occurrence on the strip. [zone] says whether [at] means anything (pinned text has no place in the page). */
    class Tick(val id: Int, val at: Float, val zone: Int, val term: Int, val current: Boolean)

    class Row(
        val id: Int,
        val before: String,
        val text: String,
        val after: String,
        /** Which screenful of the page it is on, from 1; 0 for text outside the scrolling area. */
        val screen: Int,
        val current: Boolean,
        val term: Int,
    )

    private enum class Step { MOVED, BLOCKED, CANCELLED, FAILED }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val readerThread = HandlerThread("find-reader").apply { start() }
    private val readerDispatcher = Handler(readerThread.looper).asCoroutineDispatcher()
    private val reader = ScreenReader(service)
    private val scroller = Scroller(service)
    private val density = service.resources.displayMetrics.density

    /**
     * How many screens one run of auto-scrolling may go through before it stops. Pages that
     * load more as they are scrolled have no end, so there has to be a limit; the user sets it.
     */
    var maxPages = 100

    /** How fast auto-scrolling goes; the user sets it. */
    var speed = ScrollSpeed.NORMAL

    /** What is being searched for. [query] is its text as typed, for showing back to the user. */
    private var query = ""
    private var matcher = Query.NONE

    /**
     * The typed text is a regular expression that does not parse. While it is merely being
     * typed nothing is said ([pendingProblem]); it becomes [problem] if it stays that way.
     * Until it parses, the last query that did stays in effect.
     */
    private var problem: Query.Problem? = null
    private var pendingProblem: Query.Problem? = null
    private var problemJob: Job? = null

    /** The regular expression was too slow on this page; it is not tried again until the query changes. */
    private var slow = false
    private val list = MatchList()
    private var visible: List<Match> = emptyList()
    private var loose: List<Hit> = emptyList()
    private var cur: Match? = null

    private var snap: Snapshot? = null
    private var container: AccessibilityNodeInfo? = null

    /** How far the page is scrolled relative to where this session started tracking it. */
    private var offset = 0f

    /** The parts of the page read so far, in the same coordinates as [offset]. */
    private val spans = Spans()

    /** Where the page starts and ends, once seen. */
    private var topAt: Float? = null
    private var bottomAt: Float? = null

    /**
     * Whether [topAt] / [bottomAt] is where the page itself said it could go no further, as
     * opposed to where a drag got nowhere. Only then does the page later saying it can go on,
     * from that same place, mean it has grown (a feed that loaded more).
     */
    private var topClaimed = false
    private var bottomClaimed = false

    /**
     * How far the page's word that it can go no further up / down can be taken. Most pages
     * say so truthfully, but some lists (ColorOS's own, for one) never say they can scroll
     * back up, wherever they are. So that word is only taken once it is borne out: by the
     * page saying at some point that it can go that way (then its answer changes, so it means
     * something), or by a drag that way getting nowhere. It is given up for good once the
     * page says it cannot go on where what lies beyond has already been seen, or a drag goes
     * where it said it could not.
     */
    private enum class Claim { UNTESTED, HOLDS, BROKEN }
    private var topClaim = Claim.UNTESTED
    private var bottomClaim = Claim.UNTESTED

    /** Where the page said it ends while its word was still untested; taken as the end once it holds. */
    private var saidTop: Float? = null
    private var saidBottom: Float? = null

    /** [offset] was carried through reads taken while the page was moving and may be a little off. */
    private var drifted = false

    /** Bumped whenever tracking starts over, so long operations notice the page changed under them. */
    private var epoch = 0

    /** Text nodes seen to stay put while the page scrolled under them (sticky headers and the like). */
    private val pinned = HashSet<Long>()

    private var ready = false
    private var unreadable = false
    private var notice = Notice.NONE
    private var activity = Activity.NONE
    private var direction = 1
    private var pages = 0
    private var dockTop = false

    /**
     * Held from the moment a scroll of ours starts until the page has been read again.
     * A page that moved without being read would throw off every position worked out after
     * it, so that stretch is never interrupted and never overlaps with another read.
     */
    private val moving = Mutex()

    private var op: Job? = null
    private var refreshJob: Job? = null
    private var refreshAgain = false
    private var busy = false
    private var detailRetries = 0

    private var lastScrollAt = 0L

    /** Whether anything in the app reported scrolling since the last read. */
    private var scrollSeen = false

    /** Whether anything in the app reported scrolling some distance since the last read (lists that just appear report none). */
    private var movedSeen = false
    private var eventDy = 0
    private var lastScrollY = -1
    private var gestureUntil = 0L
    private var touchesThisDrag = 0

    // ---------------------------------------------------------------- commands

    fun setQuery(text: String, options: Options) {
        val parsed = Query.parse(text, options)
        problemJob?.cancel()
        if (parsed.problem != null) {
            // Probably half typed: keep what is on screen, and only say so if it stays wrong.
            pendingProblem = parsed.problem
            problemJob = scope.launch {
                delay(PROBLEM_DELAY)
                complain()
            }
            return
        }
        pendingProblem = null
        val hadProblem = problem != null
        problem = null
        if (parsed.sameAs(matcher)) {
            if (hadProblem) publish()
            return
        }
        matcher = parsed
        query = text
        slow = false
        cancelOp()
        refreshJob?.cancel()
        startOver()
        snap = null
        visible = emptyList()
        loose = emptyList()
        ready = false
        notice = Notice.NONE
        detailRetries = 0
        publish()
        scheduleRefresh(if (parsed.isBlank) 0 else TYPING_DELAY)
    }

    /** If the typed text is a broken regular expression, says so now. True if it is. */
    private fun complain(): Boolean {
        val wrong = pendingProblem ?: return false
        problemJob?.cancel()
        problem = wrong
        publish()
        return true
    }

    /**
     * The search key: go to the first occurrence, looking further down if this screen has
     * none. With [seek] false it only brings the first one on this screen into clear view.
     */
    fun submit(seek: Boolean = true) {
        if (complain()) return
        launchOp {
            if (matcher.isBlank) return@launchOp
            keyboardPause()
            val c = cur
            if (c != null) travelTo(c) else if (seek) go(1)
        }
    }

    /** [afterKeyboard]: the keyboard was open a moment ago and is closing. */
    fun next(afterKeyboard: Boolean = false) {
        if (complain()) return
        launchOp {
            if (afterKeyboard) keyboardPause()
            go(1)
        }
    }

    fun prev(afterKeyboard: Boolean = false) {
        if (complain()) return
        launchOp {
            if (afterKeyboard) keyboardPause()
            go(-1)
        }
    }

    /** While the keyboard closes, the find bar drops to the screen edge and the app may lay out again. */
    private suspend fun keyboardPause() {
        delay(KEYBOARD_DELAY)
        integrate(read(fresh = true), null)
        publish()
    }

    fun jumpTo(id: Int) = launchOp {
        val m = list.items.firstOrNull { it.id == id } ?: return@launchOp
        delay(OVERLAY_DELAY) // the results list is closing; touches must not land on it
        awaitQuiet()
        notice = Notice.NONE
        cur = m
        publish()
        travelTo(m)
    }

    /**
     * Reads the whole page: from what is on screen down to the end, then back up from where
     * that stretch began to the top. Ends where it started and shows the results.
     */
    fun sweep(afterKeyboard: Boolean = false) {
        if (complain()) return
        launchOp { sweepNow(afterKeyboard) }
    }

    private suspend fun sweepNow(afterKeyboard: Boolean) {
        if (matcher.isBlank) return
        // Either the keyboard is closing or the results list is; let it get out of the way.
        if (afterKeyboard) keyboardPause() else delay(OVERLAY_DELAY)
        awaitQuiet()
        ensureRead()
        val home = cur
        val startEpoch = epoch
        activity = Activity.SWEEPING
        pages = 0
        notice = Notice.NONE
        var stopped = false
        for (dir in intArrayOf(1, -1)) {
            direction = dir
            publish()
            // Where the page was last found to still grow, so it is not waited on twice.
            var grewAt = Float.NaN
            while (!stopped) {
                val here = hereSpan() ?: break
                val atEnd = if (dir > 0) reachesBottom(here) else reachesTop(here)
                val frontier = if (dir > 0) here.to else here.from
                if (atEnd) {
                    if (frontier == grewAt || stillEnds(dir)) break
                    grewAt = frontier
                    continue
                }
                if (!approach(dir, frontier)) {
                    stopped = true
                    break
                }
                val r = step(dir, Float.MAX_VALUE, patient = true)
                if (epoch != startEpoch || r == Step.CANCELLED || r == Step.FAILED) stopped = true
                pages++
                if (pages >= maxPages) stopped = true
                publish()
            }
            if (stopped) break
        }
        activity = Activity.NONE
        if (epoch == startEpoch && !stopped) {
            val back = home?.takeIf { it in list.items } ?: list.items.firstOrNull()
            if (back != null) {
                cur = back
                publish()
                travelTo(back)
            }
        }
        publish()
        host.showResults()
    }

    /** The window being searched, once it has been read. Kept when the query changes. */
    var windowId: Int? = null
        private set

    /**
     * While the system's own screens cover the page (the notification shade, the lock screen):
     * nothing is read or scrolled, and everything found so far is kept. Once uncovered, the
     * page is read again and the search carries on from where it was.
     */
    var paused = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                // Drags would land on whatever is in front of the page.
                cancelOp()
                refreshJob?.cancel()
            } else {
                scheduleRefresh(0)
            }
        }

    /** An operation (auto-scrolling, scanning, going to an occurrence) is under way. */
    val isWorking: Boolean get() = op != null

    fun stop() {
        if (op == null) return
        cancelOp()
        publish()
        scheduleRefresh(AFTER_OP_DELAY)
    }

    /** A touch landed outside the find bar. While auto-scrolling that means "stop". */
    fun onOutsideTouch() {
        if (activity == Activity.NONE) return
        // Each drag of ours shows up here once, when its finger goes down. Anything else,
        // between drags or on top of one, is the user.
        val ours = SystemClock.uptimeMillis() <= gestureUntil && ++touchesThisDrag == 1
        trace { "outside touch: activity=$activity ours=$ours" }
        if (!ours) stop()
    }

    /** Reads the screen again. [always]: also with nothing typed, to keep track of the window. */
    fun refresh(always: Boolean = false) {
        if (always || !matcher.isBlank) scheduleRefresh(0)
    }

    fun rows(): List<Row> {
        val height = snap?.viewport?.height?.takeIf { it > 0f }
        val origin = topAt ?: spans.first()?.from ?: 0f
        return list.items.map { m ->
            val screen = when {
                m.zone != Zone.SCROLL -> 0
                // Nothing scrolls: everything is on the one screen there is.
                height == null -> 1
                else -> max(1, floor((m.top - origin) / height).toInt() + 1)
            }
            Row(m.id, m.before, m.text, m.after, screen, m === cur, m.term)
        }
    }

    /** True while parts of the page are still unread. */
    fun hasMore(): Boolean = snap != null && !complete()

    /** Debug aid: writes the text nodes of the window being searched to the log. */
    fun dumpTree() {
        scope.launch { withContext(readerDispatcher) { reader.dump() } }
    }

    fun shutdown() {
        scope.cancel()
        readerThread.quitSafely()
    }

    // ------------------------------------------------------------------ events

    fun onEvent(event: AccessibilityEvent) {
        // Our own overlays produce events too; only the window being searched matters.
        // (Compared by window, not by package, so the app's own demo pages can be searched.)
        if (event.packageName == service.packageName && event.windowId != snap?.windowId) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                lastScrollAt = SystemClock.uptimeMillis()
                scrollSeen = true
                // Before Android 9 events do not say how far; take every one as movement.
                if (Build.VERSION.SDK_INT < 28 || event.scrollDeltaY.let { it != 0 && it != -1 }) movedSeen = true
                val page = trackScroll(event)
                if (busy || matcher.isBlank) return
                if (page) host.hideMarks()
                scheduleRefresh(SCROLL_DELAY)
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                if (!busy && !matcher.isBlank) scheduleRefresh(CONTENT_DELAY)
            }
        }
    }

    /** Adds up how far the page says it scrolled. Returns true when the event is about the page itself. */
    private fun trackScroll(event: AccessibilityEvent): Boolean {
        val page = container ?: return false
        val source = runCatching { event.source }.getOrNull() ?: return false
        if (source != page) return false
        val reported = if (Build.VERSION.SDK_INT >= 28) event.scrollDeltaY.takeIf { it != -1 } ?: 0 else 0
        val delta = if (event.maxScrollY > 0) {
            // Plain scrolling views and web pages report where they are. Prefer that: while
            // coasting, some views report each change twice, which doubles the distance.
            val moved = if (lastScrollY >= 0) event.scrollY - lastScrollY else reported
            lastScrollY = event.scrollY
            moved
        } else {
            reported
        }
        eventDy += delta
        return true
    }

    // ----------------------------------------------------------------- reading

    private fun scheduleRefresh(delayMs: Long) {
        if (busy || paused) return
        if (refreshJob?.isActive == true) {
            refreshAgain = true
            return
        }
        refreshJob = scope.launch {
            delay(delayMs)
            do {
                refreshAgain = false
                if (moving.isLocked) break // a scroll of ours is under way and will read the page itself
                val inMotion = SystemClock.uptimeMillis() - lastScrollAt < MOVING_WINDOW
                integrate(read(fresh = false), null, settled = !inMotion)
                publish(showMarks = !inMotion)
                when {
                    inMotion -> {
                        refreshAgain = true
                        delay(MOVING_PAUSE)
                    }
                    snap?.pendingDetail == true && detailRetries < MAX_DETAIL_RETRIES -> {
                        detailRetries++
                        refreshAgain = true
                        delay(DETAIL_PAUSE)
                    }
                    refreshAgain -> delay(IDLE_PAUSE) // apps that change constantly must not keep us spinning
                }
            } while (refreshAgain)
        }
    }

    private suspend fun read(fresh: Boolean): ScreenReader.Result? {
        // A pattern already found too slow here is not run again; the page is still read.
        val q = if (slow) Query.NONE else matcher
        return withContext(readerDispatcher) {
            try {
                reader.read(q, fresh)
            } catch (e: Exception) {
                Log.w(TAG, "reading the screen failed", e)
                null
            }
        }
    }

    private suspend fun ensureRead() {
        if (snap == null || !ready || drifted) integrate(read(fresh = false), null)
    }

    /**
     * Folds a new read into the session: works out how far the page moved since the last
     * one, then updates the known occurrences.
     *
     * [nominal] is how far we tried to scroll, used only when the movement cannot be measured.
     * [settled] is false for a read taken while the page was still moving: text read at the
     * start and at the end of such a read is from slightly different moments, so it is used
     * to keep track of the page position and for nothing else.
     * [stationary]: we left the page alone since the last read, so text that stayed put means
     * it did not move, even if the app reported scrolling (lists do when rows are added).
     */
    private fun integrate(result: ScreenReader.Result?, nominal: Float?, settled: Boolean = true, stationary: Boolean = false) {
        // Read just before the page was covered: it is read again once uncovered.
        if (paused) return
        val s = result?.snapshot
        val prev = snap
        ready = true
        if (s == null) {
            if (prev != null) {
                // There was a page and now there is no app window to read.
                host.pageLeft()
                if (paused) return
            }
            unreadable = true
            snap = null
            windowId = null
            container = null
            visible = emptyList()
            loose = emptyList()
            startOver()
            return
        }
        unreadable = false
        if (prev != null && leftPage(prev, s, result.container, nominal)) {
            host.pageLeft()
            if (paused) return
        }
        windowId = s.windowId

        var reset = prev == null || prev.windowId != s.windowId || (prev.viewport == null) != (s.viewport == null)
        var exact = true
        if (!reset) {
            var dy = Shift.measure(
                prev!!.anchors, s.anchors, nominal?.toInt(), pinned,
                // Lists report scrolling without saying how far, also when rows are merely
                // added; only a distance actually reported rules out that nothing moved.
                unscrolled = stationary || (eventDy == 0 && nominal == null),
            )?.toFloat()
            if (dy != null && settled && abs(dy) >= PINNED_MIN_MOVE_DP * density) notePinned(prev.anchors, s.anchors)
            if (dy == null) {
                // The text on screen cannot tell us: typically no text is on both reads.
                exact = false
                val looksSame = Shift.same(prev.anchors, s.anchors)
                dy = when {
                    eventDy != 0 -> eventDy.toFloat()
                    looksSame && !scrollSeen -> 0f // nothing suggests the page moved at all
                    nominal != null -> nominal
                    else -> null
                }
            }
            if (BuildConfig.DEBUG && dy != 0f) {
                Log.d(TAG, "moved dy=$dy exact=$exact settled=$settled events=$eventDy nominal=$nominal anchors=${prev.anchors.size}->${s.anchors.size}")
            }
            if (dy == null) reset = true else offset += dy
        } else if (BuildConfig.DEBUG) {
            Log.d(TAG, "start over: window ${prev?.windowId}->${s.windowId} viewport ${prev?.viewport}->${s.viewport}")
        }
        eventDy = 0
        scrollSeen = false
        movedSeen = false
        if (reset) startOver()
        if (container != result.container) lastScrollY = -1
        if (s.slow) slow = true
        snap = s
        container = result.container

        if (!settled) {
            drifted = true
            visible = emptyList()
            loose = emptyList()
            list.nothingOnScreen()
            return
        }

        // After estimating or drifting, occurrences that are seen again say where the page really is.
        if (!reset && (!exact || drifted)) {
            offset += list.realign(s.hits, offset, REALIGN_DP * density, wide = s.viewport?.height ?: 0f)
        }
        drifted = false

        val vp = s.viewport
        if (vp == null) {
            spans.clear()
            topAt = 0f
            bottomAt = 0f
        } else {
            val t = offset + vp.top
            val b = offset + vp.bottom
            val slack = CLAIM_SLACK_DP * density
            val seenAbove = spans.first()?.let { it.from < t - slack } == true
            val seenBelow = spans.last()?.let { it.to > b + slack } == true
            spans.add(t, b)
            // Being past where the page was thought to end means it has grown since. So does
            // the page saying it goes on from an end it had itself said was the end. (An end
            // found by a drag getting nowhere is not given up that way: web pages, among
            // others, go on saying they can scroll at the very end.)
            if (topAt?.let { t < it - EDGE } == true) topAt = null
            if (bottomAt?.let { b > it + EDGE } == true) bottomAt = null
            if (topClaimed && s.canBackward == true && topAt?.let { t <= it + EDGE } == true) topAt = null
            if (bottomClaimed && s.canForward == true && bottomAt?.let { b >= it - EDGE } == true) bottomAt = null
            noteClaim(-1, s.canBackward, t, seenAbove)
            noteClaim(1, s.canForward, b, seenBelow)
        }

        val hits = if (vp == null || pinned.isEmpty()) s.hits
        else s.hits.map { if (it.zone == Zone.SCROLL && it.anchor in pinned) it.pinned(vp) else it }
        val was = cur
        val known = list.items.size
        visible = list.merge(hits, offset)
        loose = hits.filter { it.partial }
        trace {
            "read offset=$offset hits=" + hits.joinToString { h ->
                "${h.text}@${h.boxes[0].top.toInt()}" + (if (h.partial) "p" else "") + (if (h.coarse) "c" else "") + (if (h.zone != Zone.SCROLL) "z${h.zone}" else "")
            } + " list ${known}->${list.items.size} pending=${s.pendingDetail}"
        }
        // Only when the page position is certain: a wrong position would make everything
        // known look missing.
        if (exact && s.hits.size < PRUNE_LIMIT && list.prune(vp?.let { offset + it.top }, vp?.let { offset + it.bottom })) {
            trace { "pruned -> ${list.items.size} left: ${list.items.joinToString { "#${it.id}@${it.top.toInt()}" }}" }
            if (cur != null && cur !in list.items) cur = null
        }
        if (cur == null) cur = if (was != null) successorOf(was) else visible.firstOrNull()
    }

    /**
     * Whether [now] shows another page than [before] did: another window, or within the same
     * window the part that scrolls replaced by another one with nothing having scrolled in
     * between, now showing mostly text that was not there before.
     *
     * A page can switch scrolling parts by itself, to an inner one as a bar collapses while
     * it scrolls, so a new part on its own means nothing; with no scrolling in between and
     * mostly new text it is another page. Pages of one website can share a menu, so some
     * text in common is allowed. Mid-fling, web pages now and then report nothing that
     * scrolls for a moment; that is not a new page either.
     */
    private fun leftPage(before: Snapshot, now: Snapshot, newContainer: AccessibilityNodeInfo?, nominal: Float?): Boolean {
        if (before.windowId != now.windowId) return true
        if (newContainer == null || container == newContainer) return false
        if (nominal != null || eventDy != 0 || movedSeen) return false
        if (before.anchors.size < MIN_TEXT_FOR_PAGE) return false
        // Text that moved together means the same page scrolled.
        val dy = Shift.measure(before.anchors, now.anchors, null, pinned, unscrolled = true)
        if (dy != null && dy != 0) return false
        // Characters tracked in long text blocks count as well: the same text shown again keeps them.
        val shared = Shift.shared(before.anchors, now.anchors, probes = true)
        return shared <= 1 || shared * 3 < now.anchors.size * 2
    }

    /** The current occurrence is gone (the app changed its content): carry on from the nearest one. */
    private fun successorOf(was: Match): Match? =
        visible.filter { it.key == was.key }.minByOrNull { abs(it.top - was.top) }
            ?: visible.filter { it.zone == was.zone }.minByOrNull { abs(it.top - was.top) }
            ?: visible.firstOrNull()

    /** The page moved: whatever text did not move with it is pinned in place. */
    private fun notePinned(before: List<Anchor>, now: List<Anchor>) {
        val still = HashSet<Long>()
        val moved = HashSet<Long>()
        Shift.sort(before, now, still, moved)
        pinned.removeAll(moved)
        still.removeAll(pinned)
        // Without anything seen moving, "stayed put" proves nothing.
        if (still.isEmpty() || moved.isEmpty()) return
        pinned.addAll(still)
        trace { "pinned +${still.size} (moved ${moved.size}) -> ${pinned.size}: " + now.filter { it.key in still }.joinToString { "${it.top}..${it.bottom}" } }
        list.dropScrolling(still)
        if (cur != null && cur !in list.items) cur = null
    }

    private fun startOver() {
        pinned.clear()
        list.clear()
        spans.clear()
        cur = null
        offset = 0f
        drifted = false
        topAt = null
        bottomAt = null
        topClaimed = false
        bottomClaimed = false
        topClaim = Claim.UNTESTED
        bottomClaim = Claim.UNTESTED
        saidTop = null
        saidBottom = null
        epoch++
    }

    private fun publish(showMarks: Boolean = true) {
        val active = !matcher.isBlank
        val items = list.items
        val more = hasMore()
        var shown = notice
        val wrong = problem
        if (wrong != null) {
            shown = Notice.BAD_PATTERN
        } else if (active && ready && activity == Activity.NONE && shown == Notice.NONE) {
            shown = when {
                unreadable -> Notice.UNREADABLE
                slow -> Notice.TOO_SLOW
                items.isNotEmpty() -> Notice.NONE
                more -> Notice.NOT_ON_SCREEN
                else -> Notice.NOT_FOUND
            }
        }
        val state = UiState(
            query = query,
            ready = ready,
            index = cur?.let { items.indexOf(it) + 1 } ?: 0,
            count = items.size,
            more = more,
            activity = activity,
            direction = direction,
            pages = pages,
            notice = shown,
            problemAt = wrong?.position ?: -1,
        )
        val marks = ArrayList<Mark>()
        if (active && showMarks) {
            for (m in visible) for (b in m.screen) marks.add(Mark(b, m === cur, m.coarse, m.term))
            for (h in loose) for (b in h.boxes) marks.add(Mark(b, false, h.coarse, h.term))
        }
        host.render(state, marks, pageMap(active))
    }

    private fun pageMap(active: Boolean): PageMap? {
        val vp = snap?.viewport ?: return null
        val items = list.items
        if (!active || items.isEmpty()) return null
        val read = spans.all()
        val from = topAt ?: read.firstOrNull()?.from ?: (offset + vp.top)
        val to = bottomAt ?: read.lastOrNull()?.to ?: (offset + vp.bottom)
        val ticks = items.map { Tick(it.id, it.top, it.zone, it.term, it === cur) }
        return PageMap(vp, from, to, topAt != null, bottomAt != null, read, offset + vp.top, offset + vp.bottom, ticks)
    }

    private fun trace(message: () -> String) {
        if (BuildConfig.DEBUG) Log.d(TAG, message())
    }

    // ------------------------------------------------------------ what is read

    /** The whole page has been read, top to bottom, with no gaps. */
    /**
     * Takes in what the page says about going further [dir] from where it now ends on screen
     * ([edge]); [seenBeyond]: part of the page beyond that edge has been read before.
     */
    private fun noteClaim(dir: Int, says: Boolean?, edge: Float, seenBeyond: Boolean) {
        val claim = if (dir > 0) bottomClaim else topClaim
        when {
            says == null || claim == Claim.BROKEN -> {}
            says -> if (claim == Claim.UNTESTED) holdClaim(dir)
            claim == Claim.HOLDS -> setClaimedEnd(dir, edge)
            // It says nothing lies beyond, but something was seen there.
            seenBeyond -> breakClaim(dir)
            dir > 0 -> saidBottom = edge
            else -> saidTop = edge
        }
    }

    /** The page's word on going further [dir] has been borne out: an end it gave meanwhile stands. */
    private fun holdClaim(dir: Int) {
        if (dir > 0) {
            if (bottomClaim != Claim.UNTESTED) return
            bottomClaim = Claim.HOLDS
            saidBottom?.let { if (bottomAt == null) setClaimedEnd(1, it) }
            saidBottom = null
        } else {
            if (topClaim != Claim.UNTESTED) return
            topClaim = Claim.HOLDS
            saidTop?.let { if (topAt == null) setClaimedEnd(-1, it) }
            saidTop = null
        }
    }

    /** The page's word on going further [dir] has turned out wrong: forget what it said and find the end by trying. */
    private fun breakClaim(dir: Int) {
        trace { "page's word on ${if (dir > 0) "the bottom" else "the top"} is wrong" }
        if (dir > 0) {
            bottomClaim = Claim.BROKEN
            saidBottom = null
            if (bottomClaimed) bottomAt = null
        } else {
            topClaim = Claim.BROKEN
            saidTop = null
            if (topClaimed) topAt = null
        }
    }

    private fun setClaimedEnd(dir: Int, edge: Float) {
        if (dir > 0) {
            bottomAt = edge
            bottomClaimed = true
        } else {
            topAt = edge
            topClaimed = true
        }
    }

    /** What the page says about scrolling further [dir], as far as its word goes: an untested "no" counts as not knowing. */
    private fun says(s: Snapshot, dir: Int): Boolean? {
        val raw = if (dir > 0) s.canForward else s.canBackward
        return if (raw == false && (if (dir > 0) bottomClaim else topClaim) != Claim.HOLDS) null else raw
    }

    private fun complete(): Boolean {
        val s = snap ?: return false
        if (s.viewport == null) return true // nothing scrolls: the screen is the page
        val top = topAt ?: return false
        val bottom = bottomAt ?: return false
        val only = spans.single() ?: return false
        return only.from <= top + EDGE && only.to >= bottom - EDGE
    }

    /** The read stretch that what is on screen belongs to. */
    private fun hereSpan(): Spans.Span? {
        val vp = snap?.viewport ?: return null
        return spans.at(offset + vp.centerY)
    }

    private fun reachesBottom(span: Spans.Span): Boolean = bottomAt?.let { span.to >= it - EDGE } == true

    private fun reachesTop(span: Spans.Span): Boolean = topAt?.let { span.from <= it + EDGE } == true

    // -------------------------------------------------------------- navigation

    private suspend fun go(dir: Int) {
        if (matcher.isBlank) return
        awaitQuiet()
        ensureRead()
        val from = origin()
        val target = targetFrom(from, dir)
        if (target != null) {
            notice = Notice.NONE
            cur = target
            publish()
            travelTo(target)
            return
        }
        var frontier = frontierFrom(from, dir)
        trace { "go dir=$dir from=${from?.id} no target, frontier=$frontier offset=$offset top=$topAt bottom=$bottomAt spans=${spans.size}" }
        // Read to the end already. Unless that is the far side of text pinned beside the
        // page, the page may yet load more.
        val pinnedFar = from != null && ((from.zone == Zone.ABOVE && dir < 0) || (from.zone == Zone.BELOW && dir > 0))
        if (frontier == null && !pinnedFar && !stillEnds(dir)) frontier = frontierFrom(from, dir)
        if (frontier != null) seek(dir, from, frontier) else arriveAtEdge(dir)
    }

    /**
     * The occurrence that "next" and "previous" continue from, or null to continue from what
     * is on screen. The current occurrence counts unless the user has since moved to a part
     * of the page that is not connected to it by anything read: then carrying on from where
     * they are now is what they mean.
     */
    private fun origin(): Match? {
        val c = cur ?: return null
        if (c.zone != Zone.SCROLL || list.isOnScreen(c)) return c
        val here = hereSpan() ?: return c
        return if (spans.near(c.top) === here) c else null
    }

    /**
     * The occurrence after (or before) [from] that can be reached without crossing an unread
     * part of the page, or null when the page has to be read further first.
     *
     * Reading order is: text pinned above the page, the page from top to bottom, text pinned
     * below it.
     */
    private fun targetFrom(from: Match?, dir: Int): Match? {
        val items = list.items
        val vp = snap?.viewport
        if (vp == null) {
            // Nothing scrolls, so everything is on screen: plain list order.
            return if (from == null) (if (dir > 0) items.firstOrNull() else items.lastOrNull())
            else items.getOrNull(items.indexOf(from) + dir)
        }
        if (from != null) {
            val t = items.getOrNull(items.indexOf(from) + dir)
            if (from.zone == Zone.SCROLL) {
                val span = spans.near(from.top) ?: return null
                return when {
                    t == null -> null
                    t.zone == Zone.SCROLL -> t.takeIf { if (dir > 0) it.top <= span.to + EDGE else it.bottom >= span.from - EDGE }
                    // Pinned text comes after the whole page (or before it), not after this stretch.
                    dir > 0 -> t.takeIf { reachesBottom(span) }
                    else -> t.takeIf { reachesTop(span) }
                }
            }
            if (t != null && t.zone == from.zone) return t
            // Past the last pinned occurrence on this side: there is nothing further out...
            if ((from.zone == Zone.ABOVE && dir < 0) || (from.zone == Zone.BELOW && dir > 0)) return null
            // ...and going inward, the page continues with what is on screen.
        }
        val here = hereSpan() ?: return null
        return if (dir > 0) {
            val top = offset + vp.top
            items.firstOrNull { it.zone == Zone.SCROLL && it.top >= top - EDGE && it.top <= here.to + EDGE }
                ?: items.firstOrNull { it.zone == Zone.BELOW }?.takeIf { reachesBottom(here) }
        } else {
            val bottom = offset + vp.bottom
            items.lastOrNull { it.zone == Zone.SCROLL && it.bottom <= bottom + EDGE && it.bottom >= here.from - EDGE }
                ?: items.lastOrNull { it.zone == Zone.ABOVE }?.takeIf { reachesTop(here) }
        }
    }

    /**
     * Where reading has to pick up to find something beyond [from]: the end of the stretch
     * read so far. Null when that stretch already runs to the end of the page.
     */
    private fun frontierFrom(from: Match?, dir: Int): Float? {
        if (from != null && ((from.zone == Zone.ABOVE && dir < 0) || (from.zone == Zone.BELOW && dir > 0))) return null
        val span = (if (from != null && from.zone == Zone.SCROLL) spans.near(from.top) else hereSpan()) ?: return null
        return if (dir > 0) span.to.takeUnless { reachesBottom(span) } else span.from.takeUnless { reachesTop(span) }
    }

    /** Nothing further in this direction. Say so; a second press wraps around. */
    private suspend fun arriveAtEdge(dir: Int) {
        val items = list.items
        val edge = if (dir > 0) Notice.AT_BOTTOM else Notice.AT_TOP
        if (items.isEmpty()) {
            // Nothing so far. If the other side of the page is still unread, say so, and on
            // the next press carry on looking there.
            val otherFrontier = if (complete()) null else frontierFrom(null, -dir)
            if (otherFrontier == null) {
                notice = Notice.NONE
                publish()
                return
            }
            val unread = if (dir > 0) Notice.AT_BOTTOM_UNREAD_ABOVE else Notice.AT_TOP_UNREAD_BELOW
            if (notice != unread) {
                notice = unread
                publish()
                return
            }
            seek(-dir, null, otherFrontier)
            return
        }
        if (notice != edge) {
            notice = edge
            publish()
            return
        }
        notice = Notice.NONE
        val wrap = if (dir > 0) items.first() else items.last()
        cur = wrap
        publish()
        travelTo(wrap)
    }

    /** Reads on from [frontier], a screenful at a time, until an occurrence beyond [from] turns up. */
    private suspend fun seek(dir: Int, from: Match?, frontier: Float) {
        val startEpoch = epoch
        activity = Activity.SEEKING
        direction = dir
        pages = 0
        notice = Notice.NONE
        publish()

        var found: Match? = null
        var last = if (approach(dir, frontier)) Step.MOVED else Step.FAILED
        trace { "seek approach -> $last" }
        while (last == Step.MOVED && epoch == startEpoch) {
            last = step(dir, Float.MAX_VALUE, patient = true)
            trace { "seek step -> $last epoch=${epoch == startEpoch} canForward=${snap?.canForward} canBackward=${snap?.canBackward}" }
            if (epoch != startEpoch || last == Step.CANCELLED || last == Step.FAILED) break
            // If the occurrence we set out from was re-read as a new one, [cur] has followed it.
            val base = if (from == null || from in list.items) from else cur
            found = targetFrom(base, dir)?.takeIf { it !== base }
            if (found != null || last == Step.BLOCKED) break
            pages++
            if (pages >= maxPages) {
                notice = Notice.GAVE_UP
                break
            }
            publish()
        }
        activity = Activity.NONE
        when {
            found != null -> {
                cur = found
                publish()
                travelTo(found)
            }
            last == Step.BLOCKED && epoch == startEpoch -> arriveAtEdge(dir)
            else -> publish()
        }
    }

    /**
     * Scrolls until [frontier], the end of a read stretch, is on screen, so that reading can
     * carry on from there with some overlap. Usually it already is. False when interrupted.
     */
    private suspend fun approach(dir: Int, frontier: Float): Boolean {
        val startEpoch = epoch
        var steps = 0
        while (steps++ < MAX_TRAVEL_STEPS) {
            val vp = snap?.viewport ?: return false
            val edge = if (dir > 0) offset + vp.bottom else offset + vp.top
            val delta = frontier - edge
            if (abs(delta) <= vp.height * (1f - STEP_FRACTION)) return true
            val r = step(if (delta > 0) 1 else -1, abs(delta))
            if (epoch != startEpoch) return false
            if (r == Step.BLOCKED) return true
            if (r != Step.MOVED) return false
        }
        return true
    }

    /** Scrolls until [m] sits clear of the find bar, in the upper part of the screen. */
    private suspend fun travelTo(m: Match) {
        if (dockTop) {
            dockTop = false
            host.dockBar(false)
        }
        val startEpoch = epoch
        var steps = 0
        var blocked = false
        var allowed = MAX_TRAVEL_STEPS
        while (m.zone == Zone.SCROLL && steps < allowed) {
            val vp = snap?.viewport ?: break
            val (safeTop, safeBottom) = clearBand(vp, SAFE_PAD_DP * density)
            val top = m.top - offset
            val bottom = m.bottom - offset
            if (list.isOnScreen(m) && top >= safeTop && bottom <= safeBottom) break
            val want = top - (safeTop + (safeBottom - safeTop) * AIM)
            if (abs(want) < MIN_MOVE_DP * density) break
            // Enough steps to cover the distance twice over, and no more: something that
            // will not come into place (it moves with the screen, say) must not be chased.
            if (steps == 0) allowed = min(MAX_TRAVEL_STEPS, (abs(want) / (vp.height * STEP_FRACTION) * 2).toInt() + 3)
            val dir = if (want > 0) 1 else -1
            if (steps == 1 && abs(want) > vp.height) {
                activity = Activity.TRAVELLING
                direction = dir
            }
            val r = step(dir, abs(want))
            if (epoch != startEpoch) return
            if (r != Step.MOVED) {
                blocked = r == Step.BLOCKED
                break
            }
            steps++
            if (activity == Activity.TRAVELLING) {
                pages = steps
                publish()
            }
        }
        activity = Activity.NONE

        // At the very end of a page the last lines cannot be scrolled out from under the
        // bar, so the bar moves out of the way instead.
        val under = host.obstruction(false)
        if (under != null && list.isOnScreen(m) && m.screen.any { it.intersects(under) } && (blocked || m.zone != Zone.SCROLL)) {
            dockTop = true
            host.dockBar(true)
        }
        publish()
    }

    /**
     * The vertical band of the scrolling area that nothing of ours or of the page's own
     * pinned furniture covers.
     */
    private fun clearBand(vp: Box, pad: Float): Pair<Float, Float> {
        var top = vp.top + pad
        var bottom = vp.bottom - pad
        val bar = host.obstruction(dockTop)
        if (bar != null) {
            if (bar.centerY > vp.centerY) bottom = min(bottom, bar.top - pad) else top = max(top, bar.bottom + pad)
        }
        if (pinned.isNotEmpty()) {
            // A bar pinned inside the page (a web page's fixed header) hides what is under it.
            for (a in snap?.anchors.orEmpty()) {
                if (a.key !in pinned) continue
                if (a.bottom < vp.top + vp.height * PINNED_EDGE_SHARE) top = max(top, a.bottom + pad)
                else if (a.top > vp.bottom - vp.height * PINNED_EDGE_SHARE) bottom = min(bottom, a.top - pad)
            }
        }
        return top to bottom
    }

    /**
     * Scrolls the page once by about [want] pixels (at most most of a screenful) and reads
     * the result.
     */
    private suspend fun step(dir: Int, want: Float, patient: Boolean = false): Step {
        var s = snap ?: return Step.FAILED
        var vp = s.viewport ?: return Step.BLOCKED
        var says = says(s, dir)
        if (says == false && patient && !stillEnds(dir)) {
            s = snap ?: return Step.FAILED
            vp = s.viewport ?: return Step.BLOCKED
            says = says(s, dir)
        }
        // It says it ends here but that is still to be borne out: the drag will tell.
        val testing = (if (dir > 0) bottomClaim else topClaim) == Claim.UNTESTED &&
            (if (dir > 0) s.canForward else s.canBackward) == false
        if (says == false) {
            markEnd(dir, vp)
            return Step.BLOCKED
        }

        val startEpoch = epoch

        // How much movement counts as the page really scrolling. At its end a page still
        // gives a few pixels and springs back, which must not be taken for progress.
        val goal = min(want, vp.height * STEP_FRACTION)
        val enough = max(STILL, goal * PROGRESS_SHARE)
        var progressed = false
        var touched = false
        var dragged = false

        // A drag that gets nowhere usually means the end of the page, but it can also mean
        // the touch went somewhere else (a window of ours that was just closing, say).
        // One more try tells the two apart.
        for (attempt in 0..1) {
            val at = offset
            val outcome = dragOnce(dir, want)
            if (outcome == Scroller.Outcome.FAILED) break
            dragged = true
            if (epoch != startEpoch) {
                publish()
                return Step.FAILED
            }
            if (outcome == Scroller.Outcome.CANCELLED) {
                publish()
                return Step.CANCELLED
            }
            val moved = abs(offset - at)
            if (moved >= STILL) touched = true
            if (moved >= enough) {
                progressed = true
                break
            }
            // Give a page that loads more at its end the chance to do so.
            if (attempt == 0) delay(speed.endWaitMs)
        }

        // Where the drags left the page, does it still say it can go on?
        val stillSays = snap?.let { says(it, dir) }
        if (!progressed && says == true && (!touched || stillSays == true)) {
            // The page says it can scroll but dragging gets (almost) nowhere: something else
            // is taking the touch, or the page fights it. Ask the page to scroll itself.
            val at = offset
            withContext(NonCancellable) {
                moving.withLock {
                    val node = container
                    val action = if (dir > 0) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    val done = node != null && withContext(readerDispatcher) { runCatching { node.performAction(action) }.getOrDefault(false) }
                    if (done) {
                        host.hideMarks()
                        settle()
                        integrate(read(fresh = true), dir * vp.height * ACTION_FRACTION)
                    }
                }
            }
            coroutineContext.ensureActive()
            if (epoch != startEpoch) {
                publish()
                return Step.FAILED
            }
            if (abs(offset - at) >= enough) progressed = true
        }

        if (!progressed) {
            // A drag that way got nowhere: it was right.
            if (testing && dragged) holdClaim(dir)
            snap?.viewport?.let { markEnd(dir, it) }
            publish()
            return Step.BLOCKED
        }
        if (testing) breakClaim(dir)
        publish()
        return Step.MOVED
    }

    /**
     * Where to put the finger down for a drag between [top] and [bottom]: at the edge it
     * starts from, across the middle of the page, unless something floating over the page is
     * there (an add button, a toolbar), which would take the touch instead. Then a little to
     * one side, or failing that, just past it.
     */
    private fun dragStart(vp: Box, dir: Int, top: Float, bottom: Float): Pair<Float, Float> {
        val y = if (dir > 0) bottom else top
        val obstacles = snap?.obstacles.orEmpty()
        if (obstacles.isEmpty()) return vp.centerX to y
        val margin = OBSTACLE_MARGIN_DP * density
        fun blocked(x: Float, y: Float) = obstacles.any {
            x >= it.left - margin && x <= it.right + margin && y >= it.top - margin && y <= it.bottom + margin
        }
        fun freeX(y: Float): Float? = DRAG_COLUMNS.map { vp.left + vp.width * it }.firstOrNull { !blocked(it, y) }
        freeX(y)?.let { return it to y }
        val across = obstacles.filter { y >= it.top - margin && y <= it.bottom + margin }
        val past = if (dir > 0) across.minOf { it.top } - margin else across.maxOf { it.bottom } + margin
        return (freeX(past) ?: vp.centerX) to past
    }

    /** One drag and one read of where the page ended up. FAILED when no drag could be made. */
    private suspend fun dragOnce(dir: Int, want: Float): Scroller.Outcome {
        val outcome = withContext(NonCancellable) {
            moving.withLock {
                val vp = snap?.viewport ?: return@withLock Scroller.Outcome.FAILED
                // Keep the finger inside the page and away from the screen edges, where the
                // system listens for its own gestures.
                val screenHeight = service.resources.displayMetrics.heightPixels.toFloat()
                val (bandTop, bandBottom) = clearBand(vp, DRAG_PAD_DP * density)
                val top = max(bandTop, SCREEN_EDGE_DP * density)
                val bottom = min(bandBottom, screenHeight - SCREEN_EDGE_DP * density)
                val (fromX, fromY) = dragStart(vp, dir, top, bottom)
                val room = (if (dir > 0) fromY - top else bottom - fromY) - scroller.slop
                if (room < MIN_ROOM_DP * density) return@withLock Scroller.Outcome.FAILED

                val distance = min(min(want, room), vp.height * STEP_FRACTION)
                val toY = fromY - dir * (distance + scroller.slop)
                host.hideMarks()
                eventDy = 0
                scrollSeen = false
                movedSeen = false
                gestureUntil = SystemClock.uptimeMillis() + speed.gestureMs + GESTURE_GRACE
                touchesThisDrag = 0
                val result = scroller.drag(fromX, fromY, toY, speed)
                if (result != Scroller.Outcome.FAILED) {
                    settle()
                    integrate(read(fresh = true), if (result == Scroller.Outcome.COMPLETED) dir * distance else null)
                    awaitDetail()
                }
                result
            }
        }
        coroutineContext.ensureActive()
        return outcome
    }

    /**
     * Web content delivers character positions a moment after the text. Until they arrive a
     * hit may be missing or imprecise, so give it a moment before deciding what was found.
     */
    private suspend fun awaitDetail() {
        var tries = 0
        while (snap?.pendingDetail == true && tries < MAX_DETAIL_RETRIES) {
            tries++
            delay(DETAIL_PAUSE)
            integrate(read(fresh = false), null)
        }
    }

    /**
     * The page seems to end this way. Feeds and chats load more once their end is reached,
     * so at a speed that waits for that ([ScrollSpeed.loadWaitMs]), give the page a moment
     * and look again. True if it still ends; false if it now says it can go further, in
     * which case where it was thought to end is forgotten.
     */
    private suspend fun stillEnds(dir: Int): Boolean {
        val wait = speed.loadWaitMs
        if (wait <= 0L || snap?.viewport == null) return true
        delay(wait)
        integrate(read(fresh = true), null, stationary = true)
        val says = snap?.let { if (dir > 0) it.canForward else it.canBackward }
        // Only a page that says so for itself has grown; one that does not say was found to
        // end by trying, and trying again is up to the caller.
        if (says != true) return true
        if (dir > 0) bottomAt = null else topAt = null
        publish()
        return false
    }

    /** The page would not go further this way: this is where it ends. */
    private fun markEnd(dir: Int, vp: Box) {
        if (dir > 0) {
            bottomAt = offset + vp.bottom
            bottomClaimed = false
        } else {
            topAt = offset + vp.top
            topClaimed = false
        }
    }

    /** Waits for the page to come to rest after a scroll. */
    private suspend fun settle() {
        val pace = speed
        delay(pace.settleMinMs)
        val deadline = SystemClock.uptimeMillis() + pace.settleMaxMs
        while (SystemClock.uptimeMillis() < deadline && SystemClock.uptimeMillis() - lastScrollAt < pace.settleQuietMs) delay(30)
    }

    /** If a scroll from an interrupted operation is still under way, let it finish and be read first. */
    private suspend fun awaitQuiet() {
        moving.withLock { }
    }

    // --------------------------------------------------------------- operations

    private fun launchOp(block: suspend () -> Unit) {
        if (paused) return
        op?.cancel()
        refreshJob?.cancel()
        busy = true
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "find operation failed", e)
            } finally {
                if (op === job) {
                    op = null
                    busy = false
                    activity = Activity.NONE
                    publish()
                    scheduleRefresh(AFTER_OP_DELAY)
                }
            }
        }
        op = job
        job.start()
    }

    private fun cancelOp() {
        op?.cancel()
        op = null
        busy = false
        activity = Activity.NONE
    }

    companion object {
        private const val TAG = "FindInPage"

        private const val TYPING_DELAY = 120L

        /** How long a regular expression may stay broken while being typed before it is pointed out. */
        private const val PROBLEM_DELAY = 900L
        private const val KEYBOARD_DELAY = 280L
        private const val SCROLL_DELAY = 60L
        private const val CONTENT_DELAY = 140L
        private const val AFTER_OP_DELAY = 220L
        private const val OVERLAY_DELAY = 150L
        private const val MOVING_WINDOW = 130L
        private const val MOVING_PAUSE = 70L
        private const val DETAIL_PAUSE = 180L
        private const val IDLE_PAUSE = 350L
        private const val MAX_DETAIL_RETRIES = 3

        private const val GESTURE_GRACE = 80L

        /** Share of the scrolling area's height covered per auto-scroll step; the rest overlaps. */
        private const val STEP_FRACTION = 0.72f
        private const val ACTION_FRACTION = 0.9f

        /** A drag has to move the page by at least this share of what was asked to count as scrolling. */
        private const val PROGRESS_SHARE = 0.2f

        /** Where in the clear band the current occurrence is placed, from its top. */
        private const val AIM = 0.36f

        /** Pinned text within this share of the viewport's height from an edge is treated as a bar there. */
        private const val PINNED_EDGE_SHARE = 0.3f

        private const val SAFE_PAD_DP = 28f
        private const val DRAG_PAD_DP = 16f

        /** Keep the finger down at least this far from things floating over the page. */
        private const val OBSTACLE_MARGIN_DP = 8f

        /** Where across the page a drag may start, in order of preference (share of its width). */
        private val DRAG_COLUMNS = floatArrayOf(0.5f, 0.3f, 0.7f, 0.15f, 0.85f)
        private const val SCREEN_EDGE_DP = 64f
        private const val MIN_ROOM_DP = 72f
        private const val MIN_MOVE_DP = 6f
        private const val REALIGN_DP = 20f
        private const val PINNED_MIN_MOVE_DP = 24f

        private const val EDGE = 4f


        /** How much of the page beyond its edge must have been read before its saying it ends there counts as wrong. */

        private const val CLAIM_SLACK_DP = 24f
        private const val STILL = 3f
        private const val PRUNE_LIMIT = 400

        /** A screen with less text than this (still loading, say) is not taken as a page that was left. */
        private const val MIN_TEXT_FOR_PAGE = 3

        private const val MAX_TRAVEL_STEPS = 250
    }
}
