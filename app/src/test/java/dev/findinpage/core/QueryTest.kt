package dev.findinpage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class QueryTest {

    private fun spans(text: String, typed: String, options: Options = Options()): List<String> =
        Query.parse(typed, options).findIn(text).map { text.substring(it.start, it.end) }

    private fun terms(text: String, typed: String, options: Options): List<Int> =
        Query.parse(typed, options).findIn(text).map { it.term }

    @Test
    fun plainSearchIgnoresCase() {
        assertEquals(listOf("Apps", "apps", "APPS"), spans("Apps, recent apps, ALL APPS", "apps"))
    }

    @Test
    fun matchCaseIsExact() {
        assertEquals(listOf("apps"), spans("Apps, recent apps, ALL APPS", "apps", Options(matchCase = true)))
    }

    @Test
    fun occurrencesDoNotOverlap() {
        assertEquals(listOf("aa", "aa"), spans("aaaaa", "aa"))
    }

    @Test
    fun spacesInTheTypedTextAreLiteralByDefault() {
        assertEquals(listOf("default apps"), spans("Recent apps, default apps", "default apps"))
        assertEquals(emptyList<String>(), spans("default  apps", "default apps"))
    }

    @Test
    fun blankTextSearchesForNothing() {
        assertTrue(Query.parse("", Options()).isBlank)
        assertTrue(Query.parse("   ", Options()).isBlank)
        assertTrue(Query.parse(" ,. ", Options(loose = true)).isBlank)
        assertTrue(Query.parse("", Options(regex = true)).isBlank)
    }

    @Test
    fun looseSkipsWhitespaceAndPunctuationInThePage() {
        val loose = Options(loose = true)
        assertEquals(listOf("138-0000-0000"), spans("电话 138-0000-0000。", "13800000000", loose))
        assertEquals(listOf("退 款", "退\n款", "退，款"), spans("申请退 款，退\n款进度，不退，款项", "退款", loose))
        assertEquals(listOf("1,000"), spans("共 1,000 元", "1000", loose))
    }

    @Test
    fun looseAlsoIgnoresThemInTheTypedText() {
        assertEquals(listOf("13800000000"), spans("电话13800000000", "138-0000 0000", Options(loose = true)))
    }

    @Test
    fun looseKeepsSymbolsSignificant() {
        assertEquals(emptyList<String>(), spans("a+b", "ab", Options(loose = true)))
        assertEquals(listOf("$100"), spans("共 $100 元", "$100", Options(loose = true)))
    }

    @Test
    fun wordsMatchAnyOfSeveral() {
        val words = Options(words = true)
        val text = "退款申请与发票，退款进度"
        assertEquals(listOf("退款", "发票", "退款"), spans(text, "退款 发票", words))
        assertEquals(listOf(0, 1, 0), terms(text, "退款  发票", words))
    }

    @Test
    fun repeatedWordsCountOnce() {
        assertEquals(listOf(0, 0), terms("apps and Apps", "apps APPS", Options(words = true)))
        assertEquals(listOf(1, 0), terms("Apps and apps", "apps Apps", Options(words = true, matchCase = true)))
    }

    @Test
    fun overlappingWordsDoNotDoubleCount() {
        assertEquals(listOf("退款", "款"), spans("退款与款项", "款 退款", Options(words = true)))
    }

    @Test
    fun wordsCombineWithLoose() {
        assertEquals(listOf("退 款", "发-票"), spans("退 款和发-票", "退款 发票", Options(words = true, loose = true)))
    }

    @Test
    fun regularExpressions() {
        val regex = Options(regex = true)
        assertEquals(listOf("13800000000"), spans("电话 13800000000 转 8", "\\d{11}", regex))
        assertEquals(listOf("Apps", "apps"), spans("Apps and apps", "a\\w+s", regex))
        assertEquals(listOf("apps"), spans("Apps and apps", "a\\w+s", Options(regex = true, matchCase = true)))
        assertEquals(listOf("第一行", "第二行"), spans("第一行\n第二行", "^第.行$", regex))
    }

    @Test
    fun regularExpressionsNeverMatchNothing() {
        assertEquals(listOf("aa", "a"), spans("aa b a", "a*", Options(regex = true)))
    }

    @Test
    fun aBrokenRegularExpressionIsAProblemNotACrash() {
        val broken = Query.parse("(退款", Options(regex = true))
        assertNotNull(broken.problem)
        assertTrue(broken.isBlank)
        assertEquals(emptyList<Found>(), broken.findIn("(退款"))
        assertNull(Query.parse("(退款", Options()).problem)
    }

    @Test
    fun patternsThatChokeOtherEnginesAreNoTrouble() {
        // Each of these takes a backtracking engine practically forever on this text.
        val text = "a".repeat(40) + "b".repeat(40)
        for (pattern in listOf("(a+)+$", "(.*a){45}", "(a|aa)+c", ".*.*.*.*.*.*.*.*c")) {
            val found = Query.parse(pattern, Options(regex = true)).findInAll(listOf(text), 2000)
            assertEquals(pattern, 0, found[0].size)
        }
    }

    @Test
    fun whatCannotBeGuaranteedToFinishIsRejected() {
        // Backreferences and lookaround are what make matching unbounded; they are not offered.
        assertNotNull(Query.parse("(a)\\1", Options(regex = true)).problem)
        assertNotNull(Query.parse("a(?=b)", Options(regex = true)).problem)
    }

    @Test
    fun matchingIsGivenUpOnWhenItOverrunsItsBudget() {
        // Not slow in itself, just a great deal of text against no time at all.
        val texts = List(3000) { "订单 #${1000 + it} 退款成功，款项原路退回。".repeat(40) }
        try {
            Query.parse("[0-9]+ (退|款)+", Options(regex = true)).findInAll(texts, 1)
            fail("expected to give up")
        } catch (e: Query.TooSlow) {
            // expected
        }
        // And the next search still works.
        assertEquals(1, Query.parse("a+", Options(regex = true)).findInAll(listOf("xaay"), 2000)[0].size)
    }

    @Test
    fun literalTextReadAsAPatternMatchesOnlyItself() {
        val raw = "(1)+2.5 [a] *b* ^x$ a|b {3} \\d"
        val escaped = Query.literal(raw)
        assertNull(Query.parse(escaped, Options(regex = true)).problem)
        assertEquals(listOf(raw), spans("前 " + raw + " 后 (1)2x5", escaped, Options(regex = true)))
        // Text with nothing special in it is left as it is.
        assertEquals("退款 发票", Query.literal("退款 发票"))
    }

    @Test
    fun sameQueryIsRecognised() {
        val a = Query.parse("退款", Options())
        assertTrue(a.sameAs(Query.parse("退款", Options())))
        assertTrue(!a.sameAs(Query.parse("退款", Options(matchCase = true))))
        assertTrue(!a.sameAs(Query.parse("退 款", Options())))
    }
}
