package dev.findinpage.ui

/** Colours shared by the highlights on the page and the results list. */
internal object Palette {

    /** The current occurrence, whichever word it is. */
    const val CURRENT = 0xFF9F1C

    /**
     * One pale colour per search word, used in turn when several words are searched for at
     * once. All light enough for dark text to stay readable on them.
     */
    private val WORDS = intArrayOf(0xFFE58F, 0x9AD0FF, 0xA9E5A0, 0xFFB8D2)

    /** RGB (no alpha) for the [term]th search word. */
    fun word(term: Int): Int = WORDS[Math.floorMod(term, WORDS.size)]
}
