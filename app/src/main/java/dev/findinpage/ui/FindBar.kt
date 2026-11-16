package dev.findinpage.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Region
import android.graphics.drawable.InsetDrawable
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.findinpage.R
import dev.findinpage.core.Box
import dev.findinpage.core.FindEngine
import dev.findinpage.core.Options

/**
 * The floating find bar: text field, counter, previous / next / close. A tab on its corner
 * opens the advanced panel (matching options and settings) above it, and above that sits
 * a one-line notice when there is something to say.
 *
 * It is its own window on top of the app. The window only takes keyboard focus while the
 * user is typing; otherwise keys and the back gesture keep going to the app underneath.
 */
@SuppressLint("ClickableViewAccessibility", "InflateParams")
class FindBar(service: Context, private val wm: WindowManager, private val listener: Listener) {

    interface Listener {
        /** The typed text or the way it is to be matched changed. */
        fun onQuery(text: String, options: Options)

        /** The user switched a matching option; worth remembering for next time. */
        fun onOptions(options: Options)

        /** The user changed how many screens auto-scrolling may go through. */
        fun onMaxPages(pages: Int)
        fun onSubmit()
        fun onNext(wasTyping: Boolean)
        fun onPrev(wasTyping: Boolean)

        /** Read the whole page and show everything found. */
        fun onScanAll(wasTyping: Boolean)
        fun onStop()
        fun onClose()
        fun onCounter()
        fun onOutsideTouch()
    }

    private val ctx = ContextThemeWrapper(service, R.style.Theme_Find_Overlay)
    private val root = LayoutInflater.from(ctx).inflate(R.layout.find_bar, null) as BarRoot
    private val banner: TextView = root.findViewById(R.id.banner)
    private val panel: View = root.findViewById(R.id.panel)
    private val collapse: View = root.findViewById(R.id.collapse)
    private val tabRow: View = root.findViewById(R.id.tab_row)
    private val tab: View = root.findViewById(R.id.tab)
    private val tabIcon: ImageView = root.findViewById(R.id.tab_icon)
    private val pagesLess: View = root.findViewById(R.id.pages_less)
    private val pagesMore: View = root.findViewById(R.id.pages_more)
    private val pagesValue: TextView = root.findViewById(R.id.pages_value)
    private val optionCase: TextView = root.findViewById(R.id.option_case)
    private val optionLoose: TextView = root.findViewById(R.id.option_loose)
    private val optionWords: TextView = root.findViewById(R.id.option_words)
    private val optionRegex: TextView = root.findViewById(R.id.option_regex)
    private val bar: View = root.findViewById(R.id.bar)
    private val icon: ImageView = root.findViewById(R.id.icon)
    private val spinner: View = root.findViewById(R.id.spinner)
    private val input: EditText = root.findViewById(R.id.input)
    private val idleGroup: View = root.findViewById(R.id.idle_group)
    private val counter: TextView = root.findViewById(R.id.counter)
    private val prev: View = root.findViewById(R.id.prev)
    private val next: View = root.findViewById(R.id.next)
    private val close: View = root.findViewById(R.id.close)
    private val scanGroup: View = root.findViewById(R.id.scan_group)
    private val scanText: TextView = root.findViewById(R.id.scan_text)
    private val stop: View = root.findViewById(R.id.stop)

    private val imm = ctx.getSystemService(InputMethodManager::class.java)
    private val density = ctx.resources.displayMetrics.density

    private val lp = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    )

    private var shown = false
    private var dockTop = false
    private var state: FindEngine.UiState? = null
    private var options = Options()
    private var maxPages = PAGE_CHOICES[PAGE_CHOICES.size / 2]
    private var expanded = false

    /** Where the bar rests on screen when docked at the bottom / top and the keyboard is closed. */
    private var restBottom: Box? = null
    private var restTop: Box? = null

    /** True while the text field has the keyboard. */
    var typing = false
        private set

    init {
        lp.gravity = Gravity.BOTTOM
        lp.title = "FindInPage"
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        applyInsets()

        root.onBack = {
            if (typing) {
                setTyping(false)
                true
            } else false
        }
        root.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) listener.onOutsideTouch()
            false
        }
        root.viewTreeObserver.addOnGlobalLayoutListener {
            rememberRest()
            limitTouches()
        }

        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                listener.onQuery(s?.toString() ?: "", options)
                updateBanner()
            }
        })
        input.setOnEditorActionListener { _, actionId, event ->
            val enter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || enter) {
                submit()
                true
            } else false
        }
        input.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN && !typing) setTyping(true)
            false
        }

        optionCase.setOnClickListener { setOptions(options.copy(matchCase = !options.matchCase), byUser = true) }
        optionLoose.setOnClickListener { setOptions(options.copy(loose = !options.loose), byUser = true) }
        optionWords.setOnClickListener { setOptions(options.copy(words = !options.words), byUser = true) }
        optionRegex.setOnClickListener { setOptions(options.copy(regex = !options.regex), byUser = true) }
        showOptions()

        tab.setOnClickListener { setExpanded(true) }
        collapse.setOnClickListener { setExpanded(false) }
        pagesLess.setOnClickListener { stepPages(-1) }
        pagesMore.setOnClickListener { stepPages(1) }
        showPages()

        // Nothing typed yet: there is nowhere to step to.
        prev.alpha = INACTIVE_ALPHA
        next.alpha = INACTIVE_ALPHA

        counter.setOnClickListener { listener.onCounter() }
        prev.setOnClickListener {
            val was = typing
            setTyping(false)
            setExpanded(false)
            listener.onPrev(was)
        }
        next.setOnClickListener {
            val was = typing
            setTyping(false)
            setExpanded(false)
            listener.onNext(was)
        }
        // Holding "next" down is the shortcut for reading the whole page.
        next.setOnLongClickListener {
            if (input.text.isBlank()) return@setOnLongClickListener false
            val was = typing
            setTyping(false)
            setExpanded(false)
            listener.onScanAll(was)
            true
        }
        close.setOnClickListener { listener.onClose() }
        stop.setOnClickListener { listener.onStop() }
    }

    fun show() {
        if (shown) return
        arrange()
        shown = wm.addSafely(root, lp)
        if (shown) setTyping(true)
    }

    fun hide() {
        if (!shown) return
        if (typing) imm.hideSoftInputFromWindow(root.windowToken, 0)
        typing = false
        wm.removeSafely(root)
        shown = false
    }

    /**
     * Sets how the typed text is matched. [byUser] is true for a tap on one of the switches:
     * the search is then run again and the choice reported so it can be remembered.
     */
    fun setOptions(value: Options, byUser: Boolean = false) {
        options = value
        showOptions()
        if (byUser) {
            listener.onOptions(value)
            listener.onQuery(input.text.toString(), value)
            updateBanner()
        }
    }

    private fun showOptions() {
        optionCase.isSelected = options.matchCase
        optionRegex.isSelected = options.regex
        // A regular expression says for itself what to do about spaces and alternatives.
        for ((chip, on) in listOf(optionLoose to options.loose, optionWords to options.words)) {
            chip.isSelected = on && !options.regex
            chip.isEnabled = !options.regex
            chip.alpha = if (options.regex) INACTIVE_ALPHA else 1f
        }
        // With the switches out of sight, the magnifier and the tab still say something is switched on.
        icon.setColorFilter(ctx.getColor(if (options.anyOn) R.color.accent else R.color.on_ink_dim))
        tabIcon.setColorFilter(ctx.getColor(if (options.anyOn) R.color.accent else R.color.on_ink_dim))
    }

    /** Opens or closes the advanced panel. Open, it stands where the tab was. */
    fun setExpanded(on: Boolean) {
        if (expanded == on) return
        expanded = on
        panel.visibility = if (on) View.VISIBLE else View.GONE
        tabRow.visibility = if (on) View.GONE else View.VISIBLE
    }

    /** Sets the auto-scroll limit shown in the panel, to the nearest value it offers. */
    fun setMaxPages(pages: Int) {
        maxPages = PAGE_CHOICES.minByOrNull { kotlin.math.abs(it - pages) } ?: pages
        showPages()
    }

    private fun stepPages(by: Int) {
        val at = PAGE_CHOICES.indexOf(maxPages).coerceAtLeast(0)
        val to = (at + by).coerceIn(0, PAGE_CHOICES.size - 1)
        if (to == at) return
        maxPages = PAGE_CHOICES[to]
        showPages()
        listener.onMaxPages(maxPages)
    }

    private fun showPages() {
        pagesValue.text = ctx.getString(R.string.max_pages_value, maxPages)
        val at = PAGE_CHOICES.indexOf(maxPages)
        pagesLess.isEnabled = at > 0
        pagesLess.alpha = if (at > 0) 1f else INACTIVE_ALPHA
        pagesMore.isEnabled = at < PAGE_CHOICES.size - 1
        pagesMore.alpha = if (at < PAGE_CHOICES.size - 1) 1f else INACTIVE_ALPHA
    }

    fun setText(value: String) {
        input.setText(value)
        input.setSelection(input.text.length)
    }

    /** Runs the search for what is typed: closes the keyboard and jumps to the first occurrence. */
    fun submit() {
        if (input.text.isBlank()) return
        setTyping(false)
        setExpanded(false)
        listener.onSubmit()
    }

    fun setTyping(on: Boolean) {
        if (!shown || typing == on) return
        typing = on
        if (!on) {
            imm.hideSoftInputFromWindow(root.windowToken, 0)
            input.clearFocus()
        }
        lp.flags = if (on) lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        else lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        applyInsets()
        wm.updateSafely(root, lp)
        if (on) {
            input.requestFocus()
            input.setSelection(input.text.length)
            // The window needs a moment to gain focus before the keyboard can be asked for.
            for (delay in longArrayOf(60, 220, 500)) {
                root.postDelayed({ if (typing && shown) imm.showSoftInput(input, 0) }, delay)
            }
        }
    }

    /** The screen was rotated: the system bars are on different edges now. */
    fun onScreenChanged() {
        if (!shown) return
        restBottom = null
        restTop = null
        applyInsets()
        wm.updateSafely(root, lp)
    }

    /** Moves the bar to the top or bottom edge. Used to uncover text at the very end of a page. */
    fun dock(top: Boolean) {
        if (dockTop == top) return
        dockTop = top
        arrange()
        lp.gravity = if (top) Gravity.TOP else Gravity.BOTTOM
        applyInsets()
        if (shown) wm.updateSafely(root, lp)
    }

    /** Screen area the bar covers when resting at the given edge. */
    fun obstruction(top: Boolean): Box? {
        if (!shown) return null
        (if (top) restTop else restBottom)?.let { return it }
        // Not laid out there yet (the bar opened above the keyboard): estimate from its size.
        val height = if (root.height > 0) root.height.toFloat() else 92 * density
        val width = ctx.resources.displayMetrics.widthPixels.toFloat()
        val (areaTop, areaBottom) = usableArea()
        return if (top) Box(0f, areaTop, width, areaTop + height) else Box(0f, areaBottom - height, width, areaBottom)
    }

    fun render(s: FindEngine.UiState) {
        state = s
        val active = s.query.isNotBlank()
        val scanning = s.activity != FindEngine.Activity.NONE

        idleGroup.visibility = if (scanning) View.GONE else View.VISIBLE
        scanGroup.visibility = if (scanning) View.VISIBLE else View.GONE
        icon.visibility = if (scanning) View.INVISIBLE else View.VISIBLE
        spinner.visibility = if (scanning) View.VISIBLE else View.GONE

        counter.visibility = if (active && s.ready) View.VISIBLE else View.GONE
        counter.text = when {
            s.count == 0 -> if (s.more) "0+" else "0/0"
            else -> (if (s.index > 0) s.index.toString() else "–") + "/" + s.count + (if (s.more) "+" else "")
        }
        prev.alpha = if (active) 1f else INACTIVE_ALPHA
        next.alpha = if (active) 1f else INACTIVE_ALPHA

        if (scanning) {
            scanText.text = when (s.activity) {
                FindEngine.Activity.SWEEPING -> ctx.getString(R.string.scan_sweep, s.pages)
                FindEngine.Activity.TRAVELLING -> ctx.getString(R.string.scan_travel, s.pages)
                else -> ctx.getString(if (s.direction > 0) R.string.scan_seek_down else R.string.scan_seek_up, s.pages)
            }
        }
        updateBanner()
    }

    private fun updateBanner() {
        val s = state
        val empty = input.text.isBlank()

        var notice: String? = null
        if (s != null && !empty) {
            val total = ctx.getString(if (s.more) R.string.total_so_far else R.string.total_exact, s.count)
            notice = when {
                s.activity == FindEngine.Activity.SEEKING || s.activity == FindEngine.Activity.SWEEPING ->
                    ctx.getString(R.string.banner_scanning)
                s.activity != FindEngine.Activity.NONE -> null
                else -> when (s.notice) {
                    FindEngine.Notice.NONE -> null
                    FindEngine.Notice.NOT_ON_SCREEN -> ctx.getString(R.string.banner_not_on_screen, s.query)
                    FindEngine.Notice.NOT_FOUND -> ctx.getString(R.string.banner_not_found, s.query)
                    FindEngine.Notice.AT_BOTTOM -> ctx.getString(R.string.banner_bottom, total)
                    FindEngine.Notice.AT_TOP -> ctx.getString(R.string.banner_top, total)
                    FindEngine.Notice.GAVE_UP -> ctx.getString(R.string.banner_gave_up, s.pages)
                    FindEngine.Notice.UNREADABLE -> ctx.getString(R.string.banner_unreadable)
                    FindEngine.Notice.TOO_SLOW -> ctx.getString(R.string.banner_too_slow)
                    FindEngine.Notice.BAD_PATTERN ->
                        if (s.problemAt >= 0) ctx.getString(R.string.banner_bad_pattern_at, s.problemAt + 1)
                        else ctx.getString(R.string.banner_bad_pattern)
                }
            }
        }
        if (notice != null) banner.text = notice
        banner.visibility = if (notice != null) View.VISIBLE else View.GONE
    }

    /**
     * Stacks the pieces so the bar itself is always nearest the screen edge, with the tab
     * (or the panel that replaces it) next to it and the notice furthest out.
     */
    private fun arrange() {
        root.removeAllViews()
        val gap = (8 * density).toInt()
        // The lip is drawn small and low so it does not draw the eye. Where the window can
        // let touches through around it (see limitTouches), the area that responds to a
        // touch is a good deal larger than what is drawn.
        val tabVisible = (TAB_VISIBLE_DP * density).toInt()
        val tabHeight = if (Build.VERSION.SDK_INT >= 33) (44 * density).toInt() else (TAB_FALLBACK_DP * density).toInt()
        val order = if (dockTop) listOf(bar, tabRow, panel, banner) else listOf(banner, panel, tabRow, bar)
        for (v in order) {
            val height = when {
                v === bar -> (56 * density).toInt()
                v === tabRow -> tabHeight
                else -> ViewGroup.LayoutParams.WRAP_CONTENT
            }
            val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height)
            if (v === banner || v === panel) {
                if (dockTop) params.topMargin = gap else params.bottomMargin = gap
            }
            root.addView(v, params)
        }

        // The tab touches the bar: it rises from the bar's top edge, or hangs from its bottom
        // edge when the bar is docked at the top, and points the way the panel will open.
        val spare = tabHeight - tabVisible
        val side = (TAB_SIDE_DP * density).toInt()
        val shape = ctx.getDrawable(if (dockTop) R.drawable.bg_tab_down else R.drawable.bg_tab_up)
        tab.background = if (dockTop) InsetDrawable(shape, side, 0, side, spare) else InsetDrawable(shape, side, spare, side, 0)
        val inset = 0
        tabIcon.layoutParams = (tabIcon.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = Gravity.CENTER_HORIZONTAL or (if (dockTop) Gravity.TOP else Gravity.BOTTOM)
            topMargin = if (dockTop) inset else 0
            bottomMargin = if (dockTop) 0 else inset
        }
        tabIcon.rotation = if (dockTop) 180f else 0f
        collapse.rotation = if (dockTop) 180f else 0f
    }

    /**
     * Lets touches through to the app everywhere in this window except on what is actually
     * drawn. Without this the window swallows touches on its transparent parts, which with
     * the tab is a strip across the whole screen. Needs Android 13.
     */
    private fun limitTouches() {
        if (Build.VERSION.SDK_INT < 33 || !shown) return
        val region = Region()
        val at = IntArray(2)
        for (v in listOf(banner, panel, tab, bar)) {
            if (!v.isShown || v.width == 0) continue
            v.getLocationInWindow(at)
            region.op(at[0], at[1], at[0] + v.width, at[1] + v.height, Region.Op.UNION)
        }
        root.rootSurfaceControl?.setTouchableRegion(if (region.isEmpty) null else region)
    }

    /**
     * Keeps the bar clear of the system bars, and while typing lets the window make room
     * for the keyboard so the bar rides on top of it.
     */
    private fun applyInsets() {
        val bars = SystemBars.edges(ctx, wm)
        val pad = (12 * density).toInt()
        root.setPadding(pad + bars.left, pad, pad + bars.right, pad)
        if (Build.VERSION.SDK_INT >= 30) {
            lp.fitInsetsTypes = WindowInsets.Type.systemBars() or (if (typing) WindowInsets.Type.ime() else 0)
        }
        // With bottom gravity, y is the distance from the bottom edge. The keyboard's own
        // inset already includes the navigation bar, so no extra room is needed while typing.
        lp.y = when {
            dockTop -> bars.top
            typing -> 0
            else -> bars.bottom
        }
    }

    private fun rememberRest() {
        if (!shown || typing || root.height == 0) return
        val at = IntArray(2)
        root.getLocationOnScreen(at)
        val box = Box(
            (at[0] + root.paddingLeft).toFloat(),
            (at[1] + root.paddingTop).toFloat(),
            (at[0] + root.width - root.paddingRight).toFloat(),
            (at[1] + root.height - root.paddingBottom).toFloat(),
        )
        if (dockTop) restTop = box else restBottom = box
    }

    /** Top and bottom of the screen area not taken by the status and navigation bars. */
    private fun usableArea(): Pair<Float, Float> {
        val bars = SystemBars.edges(ctx, wm)
        return bars.top.toFloat() to (bars.screen - bars.bottom).toFloat()
    }

    private companion object {
        /** How faint a control is while it cannot be used. */
        const val INACTIVE_ALPHA = 0.4f

        /** The values the auto-scroll limit can be stepped through. */
        val PAGE_CHOICES = intArrayOf(10, 20, 50, 100, 200, 500)

        /** Height of the lip as drawn, and how far its drawn part is inset from each side of its touch area. */
        const val TAB_VISIBLE_DP = 14
        const val TAB_SIDE_DP = 12

        /** Height of the lip's touch area where touches cannot be let through around it. */
        const val TAB_FALLBACK_DP = 20
    }
}
