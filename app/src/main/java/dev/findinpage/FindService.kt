package dev.findinpage

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import dev.findinpage.core.Box
import dev.findinpage.core.FindEngine
import dev.findinpage.core.Options
import dev.findinpage.core.ScrollSpeed
import dev.findinpage.ui.FindBar
import dev.findinpage.ui.HandleOverlay
import dev.findinpage.ui.HighlightOverlay
import dev.findinpage.ui.MatchMap
import dev.findinpage.ui.ResultsSheet
import dev.findinpage.ui.SystemBars

/**
 * The accessibility service that hosts everything floating over other apps: the edge
 * handle, the find bar, the highlights and the results list.
 *
 * It needs to be an accessibility service for three things no ordinary app can do: read
 * the text other apps show, scroll them, and draw over them without a separate permission.
 */
class FindService : AccessibilityService(), FindEngine.Host, FindBar.Listener, ResultsSheet.Listener {

    private lateinit var wm: WindowManager
    private lateinit var prefs: Prefs
    private val main = Handler(Looper.getMainLooper())

    private var handle: HandleOverlay? = null
    private var engine: FindEngine? = null
    private var bar: FindBar? = null
    private var marks: HighlightOverlay? = null
    private var map: MatchMap? = null
    private var pageMap: FindEngine.PageMap? = null
    private var sheet: ResultsSheet? = null
    private var state: FindEngine.UiState? = null
    private var markCount = 0

    /** When the screen was last turned (or otherwise reconfigured). */
    private var screenChangedAt = 0L

    /** When a touch last landed outside the bar, in the app. */
    private var lastOutsideTouchAt = 0L

    /** While focus is with the app: whether its keyboard has shown up since. */
    private var appKeyboardSeen = false

    /** App windows that came up while the user typed in the app (suggestion lists); they are not another page. */
    private val typingWindows = HashSet<Int>()

    /** The system's own screens (the notification shade, the lock screen) are in front of the page. */
    private var covered = false
    private var debugCommands: BroadcastReceiver? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(WindowManager::class.java)
        prefs = Prefs(this)
        listen(false)
        syncSystemShortcut()
        handle = HandleOverlay(this, wm, prefs) { openBar() }
        syncHandle()
        accessibilityButtonController.registerAccessibilityButtonCallback(
            object : AccessibilityButtonController.AccessibilityButtonCallback() {
                override fun onClicked(controller: AccessibilityButtonController) = toggleBar()
            }
        )
        if (BuildConfig.DEBUG) registerDebugCommands()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        engine?.onEvent(event)
        val open = bar ?: return
        if (event.packageName == packageName) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                // The user just tapped a text field in the app: let them type there.
                if (covered || SystemClock.uptimeMillis() - lastOutsideTouchAt > TAP_TO_FIELD_MS) return
                val field = event.source ?: return
                if (!field.isEditable || !open.yieldFocus()) return
                appKeyboardSeen = false
                // The tap that focused the field came while the app had no keyboard focus, so
                // its keyboard did not come up. Tap it once more now that it has.
                val at = Rect().also { field.getBoundsInScreen(it) }
                main.postDelayed({ tap(at.exactCenterX(), at.exactCenterY()) }, RETAP_DELAY)
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                val all = runCatching { windows }.getOrDefault(emptyList())
                val typingInApp = open.yielded
                if (typingInApp) {
                    // Once the app's keyboard has come and gone, the user is done typing there.
                    val keyboard = all.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                    if (keyboard) appKeyboardSeen = true else if (appKeyboardSeen) open.reclaimFocus()
                }
                when (pageState(all, typingInApp)) {
                    Page.SHOWN -> uncover()
                    Page.COVERED -> cover()
                    Page.LEFT -> leave()
                    null -> {}
                }
            }
        }
    }

    /** Where the page being searched is, going by the windows on screen. See [pageState]. */
    private enum class Page { SHOWN, COVERED, LEFT }

    /**
     * [Page.SHOWN]: the window being searched is there, with no other app window over it.
     * [Page.COVERED]: no app window is showing at all: the system's own screens are in front
     * (the notification shade, the lock screen). [Page.LEFT]: another app window has taken
     * its place (another screen, another app, the home screen) or come up over it (a dialog,
     * a menu). Null until something has been read.
     *
     * [typingInApp]: the user is typing in the app. Windows that come up then (suggestion
     * lists under the field) are part of typing, and keep not counting afterwards.
     */
    private fun pageState(all: List<AccessibilityWindowInfo>, typingInApp: Boolean = false): Page? {
        val target = engine?.windowId ?: return null
        val apps = all.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && !it.isInPictureInPictureMode }
        val page = apps.firstOrNull { it.id == target } ?: return if (apps.isEmpty()) Page.COVERED else Page.LEFT
        if (typingInApp) apps.forEach { if (it.id != target) typingWindows.add(it.id) }
        val pageBox = Rect().also { page.getBoundsInScreen(it) }
        val box = Rect()
        val over = apps.any {
            it.id != target && it.id !in typingWindows && it.layer > page.layer &&
                Rect.intersects(box.apply { it.getBoundsInScreen(this) }, pageBox)
        }
        return if (over) Page.LEFT else Page.SHOWN
    }

    /** From the engine: what it reads is not the page it was reading. */
    override fun pageLeft() {
        if (bar == null) return
        if (pageState(runCatching { windows }.getOrDefault(emptyList())) == Page.COVERED) cover() else leave()
    }

    /** The system's own screens are in front of the page: keep everything, out of sight, until it is back. */
    private fun cover() {
        val open = bar ?: return
        if (covered) return
        covered = true
        sheet?.hide()
        engine?.paused = true
        marks?.clear()
        map?.hide()
        open.setCovered(true)
    }

    /** The page is in front again: carry on where the search was. */
    private fun uncover() {
        if (!covered) return
        covered = false
        bar?.setCovered(false)
        engine?.paused = false
        syncMap()
    }

    /** The page being searched has gone: close the bar, as browsers do on leaving a page. */
    private fun leave() {
        if (bar == null) return
        if (SystemClock.uptimeMillis() - screenChangedAt < SCREEN_CHANGE_GRACE_MS) {
            // Turning the screen rebuilds the app's window. It is the same page: read it.
            uncover()
            engine?.refresh(always = true)
            return
        }
        main.post { closeBar() }
    }

    private fun tap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, TAP_MS)).build()
        runCatching { dispatchGesture(gesture, null, null) }
    }

    override fun onInterrupt() {}

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        screenChangedAt = SystemClock.uptimeMillis()
        handle?.reposition()
        bar?.onScreenChanged()
        engine?.refresh()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        tearDown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        tearDown()
        super.onDestroy()
    }

    private fun tearDown() {
        // Drop the handle first so closing the bar does not try to bring it back.
        handle?.hide()
        handle = null
        closeBar()
        debugCommands?.let { runCatching { unregisterReceiver(it) } }
        debugCommands = null
        if (instance === this) instance = null
    }

    // ------------------------------------------------------------ open / close

    /** [typing]: with the keyboard up, ready to type. */
    fun openBar(typing: Boolean = true) {
        bar?.let {
            it.setTyping(typing)
            return
        }
        listen(true)
        handle?.hide()
        engine = FindEngine(this, this).also {
            it.maxPages = prefs.maxPages
            it.speed = prefs.scrollSpeed
        }
        marks = HighlightOverlay(this, wm).also { it.show() }
        map = MatchMap(this, wm) { id -> engine?.jumpTo(id) }
        bar = FindBar(this, wm, this).also {
            it.setOptions(prefs.options)
            it.setMaxPages(prefs.maxPages)
            it.setSpeed(prefs.scrollSpeed)
            it.setShowMap(prefs.showMap)
            it.setSelectionEntry(SelectionEntry.isOn(this))
            it.show(typing)
        }
    }

    /**
     * Text selected in another app, handed over from its selection menu: search for it right
     * away, without the keyboard. Waits a moment first so that app is back in front.
     */
    fun findSelected(text: String) {
        val wanted = text.trim().take(MAX_SELECTED)
        main.postDelayed({
            openBar(typing = wanted.isEmpty())
            val open = bar ?: return@postDelayed
            open.setExpanded(false)
            if (wanted.isEmpty()) return@postDelayed
            open.setText(wanted, literal = true)
            // Show where it is on this screen, but do not go looking further: it was just
            // selected here, so it is on screen unless the app splits it up.
            engine?.submit(seek = false)
        }, SELECTION_DELAY)
    }

    fun closeBar() {
        val open = bar ?: return
        sheet?.hide()
        sheet = null
        engine?.shutdown()
        engine = null
        marks?.hide()
        marks = null
        map?.hide()
        map = null
        pageMap = null
        open.hide()
        bar = null
        state = null
        covered = false
        typingWindows.clear()
        listen(false)
        syncHandle()
    }

    fun toggleBar() {
        if (bar == null) openBar() else closeBar()
    }

    /** Opened from the quick settings tile: get the notification shade out of the way first. */
    fun openFromShade() {
        if (Build.VERSION.SDK_INT >= 31) performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        else performGlobalAction(GLOBAL_ACTION_BACK)
        main.postDelayed({ openBar() }, SHADE_DELAY)
    }

    /** Shows or hides the edge handle to match the setting. */
    fun syncHandle() {
        if (prefs.handleEnabled && bar == null) handle?.show() else handle?.hide()
    }

    /** Takes the system's accessibility shortcut for opening the bar, or gives it back, to match the setting. */
    fun syncSystemShortcut() {
        val info = serviceInfo ?: return
        val flag = AccessibilityServiceInfo.FLAG_REQUEST_ACCESSIBILITY_BUTTON
        info.flags = if (prefs.systemShortcut) info.flags or flag else info.flags and flag.inv()
        serviceInfo = info
    }

    /** Scroll and content events are only needed while a search is on; they are frequent, so drop them otherwise. */
    private fun listen(on: Boolean) {
        val info = serviceInfo ?: return
        info.eventTypes = if (on) {
            AccessibilityEvent.TYPE_VIEW_SCROLLED or
                AccessibilityEvent.TYPE_VIEW_CLICKED or
                AccessibilityEvent.TYPE_VIEW_FOCUSED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOWS_CHANGED
        } else {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        }
        serviceInfo = info
    }

    // ------------------------------------------------------------- engine host

    override fun render(state: FindEngine.UiState, marks: List<FindEngine.Mark>, map: FindEngine.PageMap?) {
        if (BuildConfig.DEBUG && (state != this.state || marks.size != markCount)) {
            Log.d(TAG, "state=$state marks=${marks.size}")
        }
        this.state = state
        markCount = marks.size
        bar?.render(state)
        this.marks?.set(if (covered) emptyList() else marks)
        pageMap = map
        syncMap()
        val open = sheet
        val e = engine
        if (open != null && open.shown && e != null) open.update(state.query, e.rows(), state.more)
    }

    /**
     * Shows the strip beside the page, or not: only when switched on, with something found
     * on a page that scrolls, and not while typing, when it would sit over the keyboard.
     * It runs alongside the scrolling area, clear of the bar.
     */
    private fun syncMap() {
        val strip = map ?: return
        val open = bar
        val data = pageMap
        val box = open?.barBox()
        if (!prefs.showMap || covered || open == null || open.typing || data == null || box == null) {
            strip.hide()
            return
        }
        val vp = data.viewport
        val gap = MAP_GAP_DP * resources.displayMetrics.density
        var top = vp.top
        var bottom = vp.bottom
        if (box.centerY > vp.centerY) bottom = minOf(bottom, box.top - gap) else top = maxOf(top, box.bottom + gap)
        strip.set(data, top, bottom, SystemBars.edges(this, wm).right)
    }

    override fun hideMarks() {
        marks?.clear()
    }

    override fun obstruction(top: Boolean): Box? = bar?.obstruction(top)

    override fun dockBar(top: Boolean) {
        bar?.dock(top)
    }

    override fun showResults() {
        if (covered) return
        val e = engine ?: return
        val s = state ?: return
        if (s.query.isBlank()) return
        bar?.setTyping(false)
        val view = sheet ?: ResultsSheet(this, wm, this).also { sheet = it }
        view.show(s.query, e.rows(), e.hasMore())
    }

    // ---------------------------------------------------------------- find bar

    override fun onQuery(text: String, options: Options) {
        engine?.setQuery(text, options)
    }

    override fun onOptions(options: Options) {
        prefs.options = options
    }

    override fun onMaxPages(pages: Int) {
        prefs.maxPages = pages
        engine?.maxPages = pages
    }

    override fun onSpeed(speed: ScrollSpeed) {
        prefs.scrollSpeed = speed
        engine?.speed = speed
    }

    override fun onShowMap(on: Boolean) {
        prefs.showMap = on
        syncMap()
    }

    override fun onLayoutChanged() = syncMap()

    override fun onSelectionEntry(on: Boolean) {
        SelectionEntry.set(this, on)
    }

    override fun onSubmit() {
        engine?.submit()
    }

    override fun onNext(wasTyping: Boolean) {
        engine?.next(wasTyping)
    }

    override fun onPrev(wasTyping: Boolean) {
        engine?.prev(wasTyping)
    }

    override fun onScanAll(wasTyping: Boolean) {
        engine?.sweep(wasTyping)
    }

    override fun onStop() {
        engine?.stop()
    }

    override fun onClose() = closeBar()

    override fun onCounter() = showResults()

    override fun onOutsideTouch() {
        lastOutsideTouchAt = SystemClock.uptimeMillis()
        engine?.onOutsideTouch()
    }

    /** Back, while the bar has focus and is not typing: close one thing, the bar itself last. */
    override fun onBack() {
        val open = bar ?: return
        val list = sheet
        when {
            list != null && list.shown -> list.hide()
            open.isExpanded -> open.setExpanded(false)
            engine?.isWorking == true -> engine?.stop()
            else -> closeBar()
        }
    }

    // ------------------------------------------------------------ results list

    override fun onPick(id: Int) {
        sheet?.hide()
        engine?.jumpTo(id)
    }

    override fun onSweep() {
        sheet?.hide()
        engine?.sweep()
    }

    override fun onDismiss() {
        sheet?.hide()
    }

    // ------------------------------------------------------------------- debug

    /**
     * Debug builds only: lets the find bar be driven from a computer, which is how it is
     * tested on an emulator (adb cannot type Chinese into a text field).
     *
     *     adb shell am broadcast -a dev.findinpage.DEBUG --es cmd query --es q 退款
     */
    private fun registerDebugCommands() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.getStringExtra("cmd")) {
                    "open" -> openBar()
                    "close" -> closeBar()
                    "query" -> {
                        openBar()
                        bar?.setText(intent.getStringExtra("q") ?: "")
                    }
                    // e.g. --ez words true --ez loose true ; anything not given is switched off
                    "options" -> bar?.setOptions(
                        Options(
                            matchCase = intent.getBooleanExtra("case", false),
                            loose = intent.getBooleanExtra("loose", false),
                            words = intent.getBooleanExtra("words", false),
                            regex = intent.getBooleanExtra("regex", false),
                        ),
                        byUser = true,
                    )
                    "panel" -> bar?.setExpanded(intent.getBooleanExtra("open", true))
                    // --es v fast | normal | slow
                    "speed" -> runCatching { ScrollSpeed.valueOf((intent.getStringExtra("v") ?: "").uppercase()) }
                        .onSuccess { bar?.chooseSpeed(it) }
                    "submit" -> bar?.submit()
                    "next" -> bar?.let { b ->
                        val was = b.typing
                        b.setTyping(false)
                        onNext(was)
                    }
                    "prev" -> bar?.let { b ->
                        val was = b.typing
                        b.setTyping(false)
                        onPrev(was)
                    }
                    // As a long press on "next" does: the keyboard goes first.
                    "sweep" -> bar?.let { b ->
                        val was = b.typing
                        b.setTyping(false)
                        onScanAll(was)
                    }
                    "results" -> showResults()
                    "stop" -> engine?.stop()
                    "tree" -> engine?.dumpTree()
                    "dump" -> {
                        Log.i(TAG, "dump state=$state")
                        engine?.rows()?.forEach {
                            Log.i(TAG, "dump row #${it.id} screen=${it.screen}${if (it.current) " *" else ""} ${it.before}[${it.text}]${it.after}")
                        }
                    }
                }
            }
        }
        val filter = IntentFilter(ACTION_DEBUG)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(receiver, filter)
        debugCommands = receiver
    }

    companion object {
        private const val TAG = "FindInPage"
        private const val ACTION_DEBUG = "dev.findinpage.DEBUG"
        private const val SHADE_DELAY = 450L
        private const val SELECTION_DELAY = 250L
        private const val MAP_GAP_DP = 8

        /** A text field focused this soon after a touch in the app was tapped by the user. */
        private const val TAP_TO_FIELD_MS = 1500L
        private const val RETAP_DELAY = 150L
        private const val TAP_MS = 40L

        /** For this long after the screen turns, the app's window being rebuilt does not close the bar. */
        private const val SCREEN_CHANGE_GRACE_MS = 2500L

        /** Longer selections are cut to this many characters. */
        private const val MAX_SELECTED = 200

        /** The running service, or null when it is not enabled in the system settings. */
        var instance: FindService? = null
            private set
    }
}
