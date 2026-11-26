package dev.findinpage.core

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlin.math.max
import kotlin.math.min

/**
 * Reads the text currently on screen in the app the user is looking at and finds where the
 * query occurs. This is the only place that talks to the accessibility node tree.
 */
class ScreenReader(private val service: AccessibilityService) {

    class Result(val snapshot: Snapshot, val container: AccessibilityNodeInfo?)

    private class TextNode(
        val node: AccessibilityNodeInfo,
        val text: String,
        /** False when the text is a content description, which has no per-character positions. */
        val isText: Boolean,
        val bounds: Rect,
        val depth: Int,
        val hasChildren: Boolean,
        /** Bit i is set when scrollable number i is an ancestor of (or is) this node. */
        val scrollers: Long,
    ) {
        /** Identity for telling how far this text moved between two reads. */
        val anchorKey: Long = (text.hashCode().toLong() * 31 + bounds.left) * 31 + bounds.right
    }

    private class Scrollable(val node: AccessibilityNodeInfo, val ancestors: Long, val bounds: Rect)

    /** Something that takes a touch, and which scrollables it is inside (bits as in [TextNode.scrollers]). */
    private class Touchable(val bounds: Rect, val scrollers: Long)

    private var lastWindowId = -1

    /**
     * Returns null when there is no app window to read.
     * [fresh] drops cached nodes first; use it right after scrolling programmatically.
     */
    fun read(query: Query, fresh: Boolean): Result? {
        if (fresh && Build.VERSION.SDK_INT >= 33) runCatching { service.clearCache() }
        val root = targetRoot() ?: return null
        val window = Rect().also { root.getBoundsInScreen(it) }

        val texts = ArrayList<TextNode>()
        val scrollables = ArrayList<Scrollable>()
        val touchables = ArrayList<Touchable>()
        walk(root, texts, scrollables, touchables)

        val pick = pickContainer(scrollables, window)
        val container = if (pick >= 0) scrollables[pick] else null
        val containerBit = if (pick >= 0) 1L shl pick else 0L
        val viewport = container?.bounds

        var canForward: Boolean? = null
        var canBackward: Boolean? = null
        if (container != null) {
            val ids = container.node.actionList.map { it.id }
            val forward = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in ids || android.R.id.accessibilityActionScrollDown in ids
            val backward = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in ids || android.R.id.accessibilityActionScrollUp in ids
            if (forward || backward) {
                canForward = forward
                canBackward = backward
            }
        }

        val anchors = ArrayList<Anchor>()
        if (viewport != null) {
            for (t in texts) {
                if ((t.scrollers and containerBit) == 0L) continue
                if (anchors.size >= MAX_ANCHORS) break
                val clipTop = t.bounds.top <= viewport.top + 1
                val clipBottom = t.bounds.bottom >= viewport.bottom - 1
                anchors.add(Anchor(t.anchorKey, t.bounds.top, t.bounds.bottom, clipTop, clipBottom))
                // A block of text cut off by the viewport has an edge that sits at the
                // viewport edge wherever the page is scrolled to, and one cut off at both
                // ends looks the same everywhere. Track some of its characters as well.
                if ((clipTop || clipBottom) && t.isText && characterKey(t.node) != null) {
                    characterAnchors(t, viewport, anchors)
                }
            }
        }

        val hits = ArrayList<Hit>()
        var pending = false
        var slow = false
        var found: List<List<Found>> = emptyList()
        if (!query.isBlank) {
            try {
                found = query.findInAll(texts.map { it.text }, MATCH_BUDGET_MS)
            } catch (e: Query.TooSlow) {
                slow = true
            }
        }
        if (found.isNotEmpty()) {
            val seen = HashSet<Long>()
            var detailed = 0
            for ((index, t) in texts.withIndex()) {
                if (hits.size >= MAX_HITS) break
                val here = found[index]
                if (here.isEmpty()) continue
                if (t.hasChildren && repeatedBelow(texts, found, index)) continue

                val inContainer = viewport != null && (t.scrollers and containerBit) != 0L
                val zone = when {
                    viewport == null || inContainer -> Zone.SCROLL
                    t.bounds.exactCenterY() < viewport.exactCenterY() -> Zone.ABOVE
                    else -> Zone.BELOW
                }
                val clip = if (inContainer) viewport!! else window

                var precise = false
                if (t.isText && detailed < MAX_DETAILED_NODES && characterKey(t.node) != null) {
                    detailed++
                    val added = preciseHits(t, here, zone, clip, inContainer, canForward, canBackward, hits, seen)
                    if (added == null) pending = true else precise = true
                }
                if (!precise) coarseHit(t, here[0], zone, clip, inContainer, canForward, canBackward, hits, seen)
            }
        }

        val snapshot = Snapshot(
            windowId = root.windowId,
            pkg = root.packageName?.toString() ?: "",
            viewport = viewport?.let { Box(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) },
            canForward = canForward,
            canBackward = canBackward,
            anchors = anchors,
            hits = hits,
            pendingDetail = pending,
            slow = slow,
            obstacles = if (viewport != null) obstacles(touchables, viewport, containerBit) else emptyList(),
        )
        return Result(snapshot, container?.node)
    }

    /** Debug aid: logs every text node of the target window with what it offers. */
    fun dump() {
        val root = targetRoot() ?: return
        val texts = ArrayList<TextNode>()
        val scrollables = ArrayList<Scrollable>()
        walk(root, texts, scrollables, ArrayList())
        for (s in scrollables) {
            Log.i(TAG, "tree scrollable ${s.node.className} ${s.bounds} actions=${s.node.actionList.map { it.id }}")
        }
        for (t in texts) {
            if (t.isText && characterKey(t.node) != null) {
                // Where the node says it is, against where its first and last characters say they are.
                val n = min(t.text.length, 400)
                val rects = characterBounds(t.node, 0, n, t.text.length)
                val first = rects?.firstOrNull { it != null }
                val last = rects?.lastOrNull { it != null }
                Log.i(TAG, "tree chars of ${t.bounds.top}..${t.bounds.bottom}: first=${first?.top?.toInt()}..${first?.bottom?.toInt()} last($n)=${last?.top?.toInt()}..${last?.bottom?.toInt()} nulls=${rects?.count { it == null }}")
                val extras = t.node.extras
                Log.i(TAG, "tree extras " + extras.keySet().filter { !it.endsWith("LOCATION_KEY") }.joinToString { k -> "$k=${extras.get(k)}" })
            }
            Log.i(TAG, "tree ${"  ".repeat(min(t.depth, 12))}${t.node.className} ${t.bounds} text=${t.isText} kids=${t.hasChildren} chars=${characterKey(t.node) != null} \"${t.text.take(24).replace('\n', ' ')}\"")
        }
    }

    /** The app window to search: the one the user is using, never our own overlays or the keyboard. */
    private fun targetRoot(): AccessibilityNodeInfo? {
        val apps = runCatching { service.windows }.getOrDefault(emptyList())
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val window = apps.firstOrNull { it.isFocused }
            ?: apps.firstOrNull { it.isActive }
            // While the find bar has keyboard focus no app window is focused: stay on the last one.
            ?: apps.firstOrNull { it.id == lastWindowId }
            ?: apps.maxByOrNull { it.layer }
        // Failing that, the window in front, but only if it is an app's: the notification
        // shade or the lock screen in front of the page is not a page to search.
        val root = window?.root
            ?: service.rootInActiveWindow?.takeIf {
                it.packageName != service.packageName &&
                    (it.window?.type ?: AccessibilityWindowInfo.TYPE_APPLICATION) == AccessibilityWindowInfo.TYPE_APPLICATION
            }
        if (root != null) lastWindowId = root.windowId
        return root
    }

    /** Depth-first in drawing order, which for most layouts is reading order. */
    /**
     * What floats over the scrolling area and would take a touch meant for it: things that
     * can be tapped, are not part of the scrolling content, and overlap it without covering
     * it whole (what covers it whole holds it, like the window itself).
     */
    private fun obstacles(touchables: List<Touchable>, viewport: Rect, containerBit: Long): List<Box> {
        val out = ArrayList<Box>()
        for (t in touchables) {
            if ((t.scrollers and containerBit) != 0L) continue
            if (!Rect.intersects(t.bounds, viewport) || t.bounds.contains(viewport)) continue
            out.add(Box(t.bounds.left.toFloat(), t.bounds.top.toFloat(), t.bounds.right.toFloat(), t.bounds.bottom.toFloat()))
        }
        return out
    }

    private fun walk(
        root: AccessibilityNodeInfo,
        texts: MutableList<TextNode>,
        scrollables: MutableList<Scrollable>,
        touchables: MutableList<Touchable>,
    ) {
        class Frame(val node: AccessibilityNodeInfo, val depth: Int, val scrollers: Long)

        val stack = ArrayDeque<Frame>()
        stack.addLast(Frame(root, 0, 0L))
        var visited = 0
        while (stack.isNotEmpty() && visited < MAX_NODES) {
            val frame = stack.removeLast()
            val node = frame.node
            visited++
            if (!node.isVisibleToUser) continue

            var scrollers = frame.scrollers
            if (node.isScrollable && scrollables.size < 62) {
                val bounds = Rect().also { node.getBoundsInScreen(it) }
                scrollables.add(Scrollable(node, scrollers, bounds))
                scrollers = scrollers or (1L shl (scrollables.size - 1))
            }
            if ((node.isClickable || node.isLongClickable) && touchables.size < MAX_TOUCHABLES) {
                val bounds = Rect().also { node.getBoundsInScreen(it) }
                if (!bounds.isEmpty) touchables.add(Touchable(bounds, scrollers))
            }

            val childCount = node.childCount
            var text = node.text?.toString()
            var isText = true
            if (text.isNullOrBlank() && childCount == 0) {
                text = node.contentDescription?.toString()
                isText = false
            }
            if (!text.isNullOrBlank()) {
                val bounds = Rect().also { node.getBoundsInScreen(it) }
                if (!bounds.isEmpty) texts.add(TextNode(node, text, isText, bounds, frame.depth, childCount > 0, scrollers))
            }

            for (i in childCount - 1 downTo 0) {
                val child = node.getChild(i) ?: continue
                stack.addLast(Frame(child, frame.depth + 1, scrollers))
            }
        }
    }

    /**
     * Web content often reports a link or heading and, below it, the same words again as a
     * plain text node. The deeper node has the better positions, so the outer one is skipped.
     */
    private fun repeatedBelow(texts: List<TextNode>, found: List<List<Found>>, index: Int): Boolean {
        val outer = texts[index]
        var i = index + 1
        while (i < texts.size && texts[i].depth > outer.depth) {
            if (found[i].isNotEmpty() && outer.text.contains(texts[i].text.trim(), ignoreCase = true)) return true
            i++
        }
        return false
    }

    /**
     * The area that scrolls the page: the largest vertically scrolling node, or a nested one
     * that covers most of it (a list filling a scrolling wrapper).
     */
    private fun pickContainer(scrollables: List<Scrollable>, window: Rect): Int {
        val minArea = window.width().toLong() * window.height() / 6
        var best = -1
        var bestArea = 0L
        for ((i, s) in scrollables.withIndex()) {
            val area = s.bounds.width().toLong() * s.bounds.height()
            if (area < minArea || area <= bestArea || !scrollsVertically(s, window)) continue
            best = i
            bestArea = area
        }
        if (best < 0) return -1
        var pick = best
        for (i in best + 1 until scrollables.size) {
            val s = scrollables[i]
            if ((s.ancestors and (1L shl best)) == 0L) continue
            val area = s.bounds.width().toLong() * s.bounds.height()
            if (area * 4 >= bestArea * 3 && scrollsVertically(s, window)) pick = i
        }
        return pick
    }

    private fun scrollsVertically(s: Scrollable, window: Rect): Boolean {
        val className = s.node.className?.toString() ?: ""
        if ("ViewPager" in className || "HorizontalScrollView" in className) return false
        val ids = s.node.actionList.map { it.id }
        val vertical = android.R.id.accessibilityActionScrollDown in ids || android.R.id.accessibilityActionScrollUp in ids ||
            (Build.VERSION.SDK_INT >= 29 && (android.R.id.accessibilityActionPageDown in ids || android.R.id.accessibilityActionPageUp in ids))
        if (vertical) return true
        val sideways = android.R.id.accessibilityActionScrollLeft in ids || android.R.id.accessibilityActionScrollRight in ids ||
            (Build.VERSION.SDK_INT >= 29 && (android.R.id.accessibilityActionPageLeft in ids || android.R.id.accessibilityActionPageRight in ids))
        if (sideways) return false
        // Something that calls itself scrollable but offers no way to scroll it either has
        // nowhere to go right now or is not a list at all (a home screen, for one, where a
        // drag would open the app drawer). Dragging on it is not worth the risk.
        if (AccessibilityNodeInfo.ACTION_SCROLL_FORWARD !in ids && AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD !in ids) return false
        s.node.collectionInfo?.let { if (it.rowCount in 0..1 && it.columnCount > 1) return false }
        if (s.bounds.height() < window.height() / 4 && s.bounds.width() > s.bounds.height() * 2) return false
        return true
    }

    /**
     * The name under which this node offers per-character positions, or null if it does not.
     * Native views use the platform name; web content built against some AndroidX versions
     * uses a differently spelled one (android.core... instead of android...), with matching
     * argument names.
     */
    private fun characterKey(node: AccessibilityNodeInfo): String? =
        node.availableExtraData?.firstOrNull { it.endsWith(CHARACTER_KEY_SUFFIX) }

    /**
     * Adds one hit per occurrence using per-character positions.
     * Returns null when the node supports them but did not deliver any (not loaded yet).
     */
    private fun preciseHits(
        t: TextNode,
        found: List<Found>,
        zone: Int,
        clip: Rect,
        inContainer: Boolean,
        canForward: Boolean?,
        canBackward: Boolean?,
        out: MutableList<Hit>,
        seen: MutableSet<Long>,
    ): Int? {
        var added = 0
        var delivered = false
        var i = 0
        while (i < found.size) {
            // One request covers a run of occurrences that sit close together.
            val from = found[i].start
            var j = i
            while (j + 1 < found.size && found[j + 1].end - from <= MAX_CHARS_PER_REQUEST) j++
            // A single occurrence can be long (a regular expression may match whole paragraphs).
            val length = min(found[j].end - from, MAX_CHARS_PER_OCCURRENCE)
            val rects = characterBounds(t.node, from, length, t.text.length)
            if (rects != null) {
                delivered = true
                for (k in i..j) {
                    val hit = buildHit(t, found[k], rects, from, zone, clip, inContainer, canForward, canBackward) ?: continue
                    if (seen.add(spot(hit))) {
                        out.add(hit)
                        added++
                    }
                }
            }
            i = j + 1
        }
        return if (delivered) added else null
    }

    /**
     * Adds an anchor for every [PROBE_EVERY]th character of [t] that is in the viewport.
     * The same characters are picked on every read, so two reads that overlap share anchors.
     */
    private fun characterAnchors(t: TextNode, viewport: Rect, out: MutableList<Anchor>) {
        val base = t.text.hashCode().toLong() * 31 + 7
        var start = 0
        var added = 0
        var reachedVisible = false
        while (start < t.text.length && added < MAX_PROBES) {
            val length = min(PROBE_CHUNK, t.text.length - start)
            val rects = characterBounds(t.node, start, length, t.text.length) ?: return
            var anyVisible = false
            var i = 0
            while (i < rects.size && added < MAX_PROBES) {
                val r = rects[i]
                if (r != null && r.height() > 0f && r.bottom > viewport.top && r.top < viewport.bottom) {
                    anyVisible = true
                    val top = r.top.toInt()
                    val bottom = r.bottom.toInt()
                    out.add(Anchor(base * 31 + (start + i), top, bottom, top <= viewport.top + 1, bottom >= viewport.bottom - 1, probe = true))
                    added++
                }
                i += PROBE_EVERY
            }
            // The visible characters are one run; once past it there is nothing more to find.
            if (anyVisible) reachedVisible = true else if (reachedVisible) return
            start += length
        }
    }

    /**
     * Screen positions of [length] characters of [node] from [start], null entries for
     * characters that are not visible. Null when the node has nothing to offer right now.
     */
    private fun characterBounds(node: AccessibilityNodeInfo, start: Int, length: Int, textLength: Int): Array<RectF?>? {
        val key = characterKey(node) ?: return null
        // Always ask for at least two characters, so an answer that is not real (below)
        // can be told from a real one.
        var from = start
        var count = length
        if (count == 1 && textLength >= 2) {
            count = 2
            if (start + 2 > textLength) from = start - 1
        }
        val prefix = key.removeSuffix("KEY")
        val args = Bundle()
        args.putInt(prefix + "ARG_START_INDEX", from)
        args.putInt(prefix + "ARG_LENGTH", count)
        if (!node.refreshWithExtraData(key, args)) return null
        @Suppress("DEPRECATION")
        val raw = node.extras.getParcelableArray(key) ?: return null
        if (raw.size < count) return null
        val rects = Array(raw.size) { raw[it] as? RectF }
        if (isPlaceholder(rects)) return null
        return if (from == start && count == length) rects else rects.copyOfRange(start - from, start - from + length)
    }

    /**
     * Web content works out character positions lazily. Asked before it has, it answers
     * with the box of the whole text block for every character. Taking that for real would
     * put highlights in the wrong place and, worse, make the text seem to jump when the
     * real positions arrive. No two real characters share a box.
     */
    private fun isPlaceholder(rects: Array<RectF?>): Boolean {
        var first: RectF? = null
        var others = 0
        for (r in rects) {
            if (r == null) continue
            if (first == null) {
                first = r
                continue
            }
            if (r != first) return false
            others++
        }
        return others > 0
    }

    /** [rects] holds the positions of the node's characters from index [base] on. */
    private fun buildHit(
        t: TextNode,
        f: Found,
        rects: Array<RectF?>,
        base: Int,
        zone: Int,
        clip: Rect,
        inContainer: Boolean,
        canForward: Boolean?,
        canBackward: Boolean?,
    ): Hit? {
        val first = f.start - base
        val last = min(f.end - base, rects.size) - 1
        if (first < 0 || last < first) return null
        // Characters that are not laid out or not visible come back as null.
        var partial = rects[first] == null || rects[last] == null
        val lines = ArrayList<RectF>()
        var line: RectF? = null
        for (c in first..last) {
            val r = rects[c] ?: continue
            if (r.width() <= 0f || r.height() <= 0f) continue
            if (line != null && r.centerY() >= line.top && r.centerY() <= line.bottom) {
                line.union(r)
            } else {
                line = RectF(r)
                lines.add(line)
            }
        }
        val boxes = ArrayList<Box>(lines.size)
        for (l in lines) {
            // Web content reports positions for text outside the viewport too.
            if (l.bottom <= clip.top || l.top >= clip.bottom || l.right <= clip.left || l.left >= clip.right) {
                partial = true
                continue
            }
            if (l.top < clip.top || l.bottom > clip.bottom) partial = true
            boxes.add(Box(max(l.left, clip.left.toFloat()), max(l.top, clip.top.toFloat()), min(l.right, clip.right.toFloat()), min(l.bottom, clip.bottom.toFloat())))
        }
        if (boxes.isEmpty()) return null
        if (inContainer && touchesScrollableEdge(boxes, clip, canForward, canBackward)) partial = true
        return hit(t, f, boxes, zone, coarse = false, partial = partial)
    }

    /** One hit for the whole node when only its bounds are known. */
    private fun coarseHit(
        t: TextNode,
        f: Found,
        zone: Int,
        clip: Rect,
        inContainer: Boolean,
        canForward: Boolean?,
        canBackward: Boolean?,
        out: MutableList<Hit>,
        seen: MutableSet<Long>,
    ) {
        val b = Rect(t.bounds)
        if (!b.intersect(clip)) return
        val boxes = listOf(Box(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat()))
        // A short block touching the edge will come fully into view later; a tall one may never.
        val short = b.height() * 3 < clip.height()
        val partial = inContainer && short && touchesScrollableEdge(boxes, clip, canForward, canBackward)
        val hit = hit(t, f, boxes, zone, coarse = true, partial = partial)
        if (seen.add(spot(hit))) out.add(hit)
    }

    private fun hit(t: TextNode, f: Found, boxes: List<Box>, zone: Int, coarse: Boolean, partial: Boolean): Hit {
        // What matched can be long with a regular expression; the list only needs its start.
        val shownEnd = min(f.end, f.start + MAX_SHOWN_MATCH)
        return Hit(
            key = t.text.hashCode().toLong() * 1_000_003L + f.start,
            boxes = boxes,
            before = context(t.text, max(0, f.start - CONTEXT_BEFORE), f.start),
            text = context(t.text, f.start, shownEnd) + (if (shownEnd < f.end) "…" else ""),
            after = context(t.text, f.end, min(t.text.length, f.end + CONTEXT_AFTER)),
            zone = zone,
            coarse = coarse,
            partial = partial,
            anchor = t.anchorKey,
            term = f.term,
        )
    }

    /**
     * Text flush with the viewport edge is probably cut off, unless the page cannot scroll
     * any further that way, in which case this is as visible as it will ever get.
     */
    private fun touchesScrollableEdge(boxes: List<Box>, clip: Rect, canForward: Boolean?, canBackward: Boolean?): Boolean {
        val atTop = boxes.first().top <= clip.top + 1 && canBackward != false
        val atBottom = boxes.last().bottom >= clip.bottom - 1 && canForward != false
        return atTop || atBottom
    }

    private fun spot(h: Hit): Long {
        val b = h.boxes[0]
        return ((b.left.toLong() * 8191 + b.top.toLong()) * 8191 + b.right.toLong()) * 31 + h.text.lowercase().hashCode()
    }

    private fun context(text: String, from: Int, to: Int): String =
        text.substring(from, to).replace('\n', ' ').replace('\r', ' ')

    companion object {
        private const val TAG = "FindInPage"
        private const val CHARACTER_KEY_SUFFIX = ".extra.DATA_TEXT_CHARACTER_LOCATION_KEY"
        private const val MAX_NODES = 6000
        
        /** Tappable things recorded per read; list rows count too, so leave room. */
        private const val MAX_TOUCHABLES = 600
        private const val MAX_ANCHORS = 600
        private const val MAX_HITS = 500
        private const val MAX_DETAILED_NODES = 200
        private const val MAX_CHARS_PER_REQUEST = 2000

        /** The most characters one request for positions may cover; a platform limit. */
        private const val MAX_CHARS_PER_OCCURRENCE = 20000
        private const val MAX_SHOWN_MATCH = 40

        /** How long matching the whole screen may take before a regular expression is given up on. */
        private const val MATCH_BUDGET_MS = 400L

        /** Must be a multiple of [PROBE_EVERY] so the same characters are probed in every chunk. */
        private const val PROBE_CHUNK = 16000
        private const val PROBE_EVERY = 8
        private const val MAX_PROBES = 160
        private const val CONTEXT_BEFORE = 12
        private const val CONTEXT_AFTER = 18
    }
}
