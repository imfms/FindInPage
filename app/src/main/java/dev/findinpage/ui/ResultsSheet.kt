package dev.findinpage.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView
import dev.findinpage.R
import dev.findinpage.core.FindEngine

/** Bottom sheet listing every occurrence found so far, each with a little of its surroundings. */
@SuppressLint("InflateParams")
class ResultsSheet(service: Context, private val wm: WindowManager, private val listener: Listener) {

    interface Listener {
        fun onPick(id: Int)
        fun onSweep()
        fun onDismiss()
    }

    private val ctx = ContextThemeWrapper(service, R.style.Theme_Find_Overlay)
    private val root = LayoutInflater.from(ctx).inflate(R.layout.results_sheet, null)
    private val panel: View = root.findViewById(R.id.panel)
    private val title: TextView = root.findViewById(R.id.title)
    private val hint: TextView = root.findViewById(R.id.hint)
    private val sweep: View = root.findViewById(R.id.sweep)
    private val list: ListView = root.findViewById(R.id.list)
    private val adapter = RowAdapter()

    var shown = false
        private set

    init {
        root.setOnClickListener { listener.onDismiss() }
        root.findViewById<View>(R.id.sheet_close).setOnClickListener { listener.onDismiss() }
        sweep.setOnClickListener { listener.onSweep() }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ -> listener.onPick(adapter.rows[position].id) }
    }

    fun show(query: String, rows: List<FindEngine.Row>, more: Boolean) {
        panel.layoutParams = panel.layoutParams.apply {
            height = (ctx.resources.displayMetrics.heightPixels * 0.62f).toInt()
        }
        val bars = SystemBars.edges(ctx, wm)
        root.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        update(query, rows, more)
        val current = rows.indexOfFirst { it.current }
        if (current > 0) list.setSelection(current - 1)
        if (shown) return
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        )
        lp.title = "FindInPage results"
        shown = wm.addSafely(root, lp)
    }

    fun update(query: String, rows: List<FindEngine.Row>, more: Boolean) {
        title.text = ctx.getString(R.string.sheet_title, query, rows.size.toString() + if (more) "+" else "")
        hint.setText(
            when {
                more -> R.string.sheet_hint_more
                rows.isEmpty() -> R.string.sheet_hint_none
                else -> R.string.sheet_hint_all
            }
        )
        sweep.visibility = if (more) View.VISIBLE else View.GONE
        adapter.rows = rows
        adapter.notifyDataSetChanged()
    }

    fun hide() {
        if (!shown) return
        wm.removeSafely(root)
        shown = false
    }

    private inner class RowAdapter : BaseAdapter() {
        var rows: List<FindEngine.Row> = emptyList()

        private val inkColor = ctx.getColor(R.color.ink)

        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int): Long = rows[position].id.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(ctx).inflate(R.layout.result_row, parent, false)
            val row = rows[position]

            val snippet = SpannableStringBuilder()
            if (row.before.length >= CONTEXT_FULL_BEFORE) snippet.append('…')
            snippet.append(row.before)
            val from = snippet.length
            snippet.append(row.text)
            val to = snippet.length
            snippet.append(row.after)
            if (row.after.length >= CONTEXT_FULL_AFTER) snippet.append('…')
            snippet.setSpan(BackgroundColorSpan(Palette.word(row.term) or OPAQUE), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            snippet.setSpan(ForegroundColorSpan(inkColor), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            snippet.setSpan(StyleSpan(Typeface.BOLD), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            view.findViewById<TextView>(R.id.snippet).text = snippet

            var meta = if (row.screen > 0) ctx.getString(R.string.row_screen, row.screen) else ctx.getString(R.string.row_fixed)
            if (row.current) meta += ctx.getString(R.string.row_current)
            view.findViewById<TextView>(R.id.meta).text = meta

            if (row.current) view.setBackgroundResource(R.drawable.bg_row_current) else view.background = null
            return view
        }
    }

    private companion object {
        // The reader cuts the surroundings to these lengths; reaching them means there was more.
        const val CONTEXT_FULL_BEFORE = 12
        const val CONTEXT_FULL_AFTER = 18
        const val OPAQUE = 0xFF000000.toInt()
    }
}
