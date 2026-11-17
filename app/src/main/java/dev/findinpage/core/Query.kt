package dev.findinpage.core

import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import com.google.re2j.Pattern
import com.google.re2j.PatternSyntaxException

/**
 * How the typed text is to be read. With everything off it is searched for as typed,
 * ignoring case.
 */
data class Options(
    /** Upper and lower case must match. */
    val matchCase: Boolean = false,
    /** Whitespace and punctuation in the page (and in the typed text) are skipped over. */
    val loose: Boolean = false,
    /** Spaces separate several words; any one of them is a match. */
    val words: Boolean = false,
    /**
     * The typed text is a regular expression, in RE2 syntax: everything usual except
     * backreferences and lookaround. [loose] and [words] do not apply then.
     */
    val regex: Boolean = false,
) {
    val anyOn: Boolean get() = matchCase || loose || words || regex
}

/** One place the query occurs in a piece of text: characters [start] until [end], and which of the query's words it is. */
class Found(val start: Int, val end: Int, val term: Int)

/** The typed text and [Options], prepared for searching. */
class Query private constructor(
    val text: String,
    val options: Options,
    private val terms: List<String>,
    private val pattern: Pattern?,
    /** Set when the text is a regular expression that does not parse. Such a query finds nothing. */
    val problem: Problem?,
) {
    /** [position] is the index in the typed text near which it goes wrong, or -1 if unknown. */
    class Problem(val position: Int)

    /**
     * The regular expression takes too long on this page's text. Rare: the engine used never
     * backtracks, so this takes a great deal of text or a very large pattern.
     */
    class TooSlow : RuntimeException()

    /** Nothing to search for. */
    val isBlank: Boolean get() = pattern == null && terms.isEmpty()

    fun sameAs(other: Query): Boolean = text == other.text && options == other.options

    /** Every occurrence in [text], in order and never overlapping. */
    fun findIn(text: String): List<Found> {
        if (pattern != null) return findPattern(pattern, text)
        if (terms.isEmpty()) return emptyList()
        val ignoreCase = !options.matchCase
        val all = ArrayList<Found>()
        if (options.loose) {
            // Search a copy with the skipped characters taken out, then map back.
            val kept = StringBuilder(text.length)
            val origin = IntArray(text.length)
            for (i in text.indices) {
                if (!skipped(text[i])) {
                    origin[kept.length] = i
                    kept.append(text[i])
                }
            }
            val compact = kept.toString()
            for ((index, term) in terms.withIndex()) {
                var at = compact.indexOf(term, 0, ignoreCase)
                while (at >= 0 && all.size < MAX_PER_TEXT) {
                    all.add(Found(origin[at], origin[at + term.length - 1] + 1, index))
                    at = compact.indexOf(term, at + term.length, ignoreCase)
                }
            }
        } else {
            for ((index, term) in terms.withIndex()) {
                var at = text.indexOf(term, 0, ignoreCase)
                while (at >= 0 && all.size < MAX_PER_TEXT) {
                    all.add(Found(at, at + term.length, index))
                    at = text.indexOf(term, at + term.length, ignoreCase)
                }
            }
        }
        if (terms.size == 1) return all
        // Where two words overlap ("退款" and "款"), the one that starts first wins, the longer on a tie.
        all.sortWith(compareBy<Found>({ it.start }, { it.start - it.end }))
        val out = ArrayList<Found>(all.size)
        var end = 0
        for (f in all) {
            if (f.start >= end) {
                out.add(f)
                end = f.end
            }
        }
        return out
    }

    /**
     * [findIn] for each of [texts]. Regular expressions are run on a side thread and given
     * [budgetMs] in total; if they are not done by then this throws [TooSlow] and leaves
     * the side thread to finish on its own, which it soon will.
     */
    fun findInAll(texts: List<String>, budgetMs: Long): List<List<Found>> {
        if (pattern == null) return texts.map { findIn(it) }
        return Sidelined.run(budgetMs) { texts.map { findPattern(pattern, it) } }
    }

    private fun findPattern(pattern: Pattern, text: String): List<Found> {
        val out = ArrayList<Found>()
        val m = pattern.matcher(if (text.length > MAX_PATTERN_TEXT) text.substring(0, MAX_PATTERN_TEXT) else text)
        while (out.size < MAX_PER_TEXT && m.find()) {
            if (m.end() > m.start()) out.add(Found(m.start(), m.end(), 0)) // "a*" also matches nothing at all
        }
        return out
    }

    /** Runs work that cannot be interrupted, without waiting for it longer than allowed. */
    private object Sidelined {
        private var executor: ExecutorService? = null

        @Synchronized
        fun <T> run(budgetMs: Long, work: () -> T): T {
            val on = executor ?: Executors.newSingleThreadExecutor { r ->
                Thread(r, "find-pattern").apply {
                    isDaemon = true
                    priority = Thread.MIN_PRIORITY
                }
            }.also { executor = it }
            val pending = on.submit(Callable { work() })
            try {
                return pending.get(budgetMs, TimeUnit.MILLISECONDS)
            } catch (e: TimeoutException) {
                // Leave that thread to finish what it is on and start afresh next time.
                on.shutdownNow()
                executor = null
                throw TooSlow()
            } catch (e: ExecutionException) {
                // Deeply nested patterns can also run out of stack; same thing to the user.
                if (e.cause is StackOverflowError) throw TooSlow()
                throw e.cause ?: e
            }
        }
    }

    companion object {
        val NONE = parse("", Options())

        private const val MAX_TERMS = 8
        private const val MAX_PER_TEXT = 500
        private const val MAX_PATTERN_TEXT = 100_000
        private const val COMPILE_BUDGET_MS = 300L
        private val SPACES = Regex("\\s+")

        /** [text] written so that, read as a regular expression, it matches exactly itself. */
        fun literal(text: String): String {
            val out = StringBuilder(text.length + 8)
            for (c in text) {
                if (c in REGEX_SPECIAL) out.append('\\')
                out.append(c)
            }
            return out.toString()
        }

        private const val REGEX_SPECIAL = "\\.+*?()|[]{}^$"

        fun parse(text: String, options: Options): Query {
            if (options.regex) {
                if (text.isEmpty()) return Query(text, options, emptyList(), null, null)
                var flags = Pattern.MULTILINE
                if (!options.matchCase) flags = flags or Pattern.CASE_INSENSITIVE
                return try {
                    // Compiling is quick, except for patterns built to be enormous.
                    val pattern = Sidelined.run(COMPILE_BUDGET_MS) { Pattern.compile(text, flags) }
                    Query(text, options, emptyList(), pattern, null)
                } catch (e: PatternSyntaxException) {
                    Query(text, options, emptyList(), null, Problem(e.index))
                } catch (e: TooSlow) {
                    Query(text, options, emptyList(), null, Problem(-1))
                }
            }
            val terms = ArrayList<String>()
            val seen = HashSet<String>()
            for (raw in if (options.words) text.split(SPACES) else listOf(text)) {
                val term = if (options.loose) raw.filterNot { skipped(it) } else raw
                if (term.isBlank()) continue
                if (!seen.add(if (options.matchCase) term else term.lowercase())) continue
                terms.add(term)
                if (terms.size == MAX_TERMS) break
            }
            return Query(text, options, terms, null, null)
        }

        /** Whitespace of every kind, invisible joiners, and punctuation. Symbols such as + or $ count as text. */
        private fun skipped(c: Char): Boolean {
            if (c.isWhitespace() || c == '​' || c == '‌' || c == '‍' || c == '﻿') return true
            return when (c.category) {
                CharCategory.SPACE_SEPARATOR, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR,
                CharCategory.CONNECTOR_PUNCTUATION, CharCategory.DASH_PUNCTUATION,
                CharCategory.START_PUNCTUATION, CharCategory.END_PUNCTUATION,
                CharCategory.INITIAL_QUOTE_PUNCTUATION, CharCategory.FINAL_QUOTE_PUNCTUATION,
                CharCategory.OTHER_PUNCTUATION -> true
                else -> false
            }
        }
    }
}
