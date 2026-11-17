package dev.findinpage

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView

/**
 * Three pages to try the find bar on, each built the way real apps commonly are:
 * one long block of text, a list that reuses its rows, and a web page.
 */
class DemoActivity : Activity() {

    private lateinit var content: FrameLayout
    private val tabs = ArrayList<TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.fitsSystemWindows = true
        root.setBackgroundColor(getColor(R.color.page))

        val header = LinearLayout(this)
        header.gravity = Gravity.CENTER_VERTICAL
        header.setPadding(dp(20), 0, dp(12), 0)
        val title = TextView(this)
        title.setText(R.string.demo_title)
        title.textSize = 18f
        title.setTypeface(null, Typeface.BOLD)
        title.setTextColor(getColor(R.color.page_text))
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val pages = listOf(R.string.demo_long to ::longText, R.string.demo_list to ::list, R.string.demo_web to ::web)
        for ((label, build) in pages) {
            val tab = TextView(this)
            tab.setText(label)
            tab.textSize = 15f
            tab.gravity = Gravity.CENTER
            tab.setPadding(dp(14), 0, dp(14), 0)
            tab.setOnClickListener { select(tab, build()) }
            tabs.add(tab)
            header.addView(tab, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)))
        }
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))

        val line = View(this)
        line.setBackgroundColor(getColor(R.color.page_line))
        root.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))

        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        val start = intent.getIntExtra(EXTRA_PAGE, 0).coerceIn(0, pages.size - 1)
        select(tabs[start], pages[start].second())
    }

    private fun select(tab: TextView, page: View) {
        for (t in tabs) {
            val on = t === tab
            t.setTextColor(getColor(if (on) R.color.page_text else R.color.page_text_dim))
            t.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
        }
        content.removeAllViews()
        content.addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** The whole agreement as a single text view inside a scroll view. */
    private fun longText(): View {
        val density = resources.displayMetrics.density
        val text = SpannableStringBuilder()
        fun heading(s: String, size: Float) {
            val from = text.length
            text.append(s).append('\n')
            text.setSpan(StyleSpan(Typeface.BOLD), from, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(RelativeSizeSpan(size), from, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        heading(DemoContent.TITLE, 1.6f)
        for ((name, paragraphs) in DemoContent.sections) {
            text.append('\n')
            heading(name, 1.15f)
            for (p in paragraphs) text.append(p).append("\n\n")
        }
        val view = TextView(this)
        view.text = text
        view.textSize = 15f
        view.setTextColor(getColor(R.color.page_text))
        view.setLineSpacing(0f, 1.5f)
        val pad = (20 * density).toInt()
        view.setPadding(pad, pad, pad, (120 * density).toInt())
        val scroll = ScrollView(this)
        scroll.addView(view)
        return scroll
    }

    /**
     * A long list whose rows are reused as it scrolls, with many rows reading exactly the same.
     * Like a feed, it loads more rows a moment after its end is reached, as if fetching them
     * from a server; that is what the "slow" scroll speed is for.
     */
    private fun list(): View {
        val rows = ArrayList<String>()
        fun addRows(count: Int) {
            val from = rows.size + 1
            for (n in from until from + count) rows.add("订单 #${1000 + n}　${DemoContent.orderStatus(n)}")
        }
        addRows(LIST_FIRST)

        val list = ListView(this)
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows)
        val footer = TextView(this)
        val pad = (20 * resources.displayMetrics.density).toInt()
        footer.setPadding(pad, pad, pad, pad)
        footer.gravity = Gravity.CENTER
        footer.setTextColor(getColor(R.color.page_text_dim))
        footer.setText(R.string.demo_loading)
        list.addFooterView(footer, null, false)
        list.adapter = adapter
        list.clipToPadding = false
        list.setPadding(0, 0, 0, (120 * resources.displayMetrics.density).toInt())

        var loading = false
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView, state: Int) {}

            override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                if (loading || rows.size >= LIST_MAX || first + visible < total) return
                loading = true
                view.postDelayed({
                    addRows(minOf(LIST_PAGE, LIST_MAX - rows.size))
                    adapter.notifyDataSetChanged()
                    if (rows.size >= LIST_MAX) footer.setText(R.string.demo_no_more)
                    loading = false
                }, LIST_LOAD_MS)
            }
        })
        return list
    }

    /** The same agreement as a web page with a bar pinned to the top. */
    private fun web(): View {
        val web = WebView(this)
        web.loadDataWithBaseURL(null, DemoContent.html(), "text/html", "utf-8", null)
        return web
    }

    companion object {
        /** Which page to open on: 0 long text, 1 list, 2 web. */
        const val EXTRA_PAGE = "page"

        private const val LIST_FIRST = 60
        private const val LIST_PAGE = 40
        private const val LIST_MAX = 160
        private const val LIST_LOAD_MS = 1500L
    }
}
