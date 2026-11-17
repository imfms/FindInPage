package dev.findinpage

import android.content.Context
import dev.findinpage.core.Options
import dev.findinpage.core.ScrollSpeed

/** The few settings the app keeps. */
class Prefs(context: Context) {

    private val store = context.getSharedPreferences("find", Context.MODE_PRIVATE)

    init {
        // Earlier versions kept a search history. The feature is gone; so is anything it saved.
        if (store.contains(LEGACY_HISTORY)) store.edit().remove(LEGACY_HISTORY).apply()
    }

    /** Whether the tab on the screen edge is shown. */
    var handleEnabled: Boolean
        get() = store.getBoolean(KEY_HANDLE, true)
        set(value) = store.edit().putBoolean(KEY_HANDLE, value).apply()

    /**
     * Whether the system's accessibility shortcut opens the find bar. The shortcut is whatever
     * the user picked in the system settings: a floating button, or with gesture navigation
     * a two-finger swipe up from the bottom of the screen.
     *
     * On by default. With this off the system no longer hands the shortcut to us, and
     * using it switches the whole service off and on instead.
     */
    var systemShortcut: Boolean
        get() = store.getBoolean(KEY_SYSTEM_SHORTCUT, true)
        set(value) = store.edit().putBoolean(KEY_SYSTEM_SHORTCUT, value).apply()

    /** Vertical position of the edge tab, as a fraction of the screen height. */
    var handleY: Float
        get() = store.getFloat(KEY_HANDLE_Y, 0.6f)
        set(value) = store.edit().putFloat(KEY_HANDLE_Y, value.coerceIn(0f, 1f)).apply()

    /** How many screens auto-scrolling may go through in one go before it stops and says so. */
    var maxPages: Int
        get() = store.getInt(KEY_MAX_PAGES, DEFAULT_MAX_PAGES)
        set(value) = store.edit().putInt(KEY_MAX_PAGES, value).apply()

    /** Whether the strip beside the page showing where the occurrences are is shown. */
    var showMap: Boolean
        get() = store.getBoolean(KEY_SHOW_MAP, true)
        set(value) = store.edit().putBoolean(KEY_SHOW_MAP, value).apply()

    /** How fast auto-scrolling goes. */
    var scrollSpeed: ScrollSpeed
        get() = runCatching { ScrollSpeed.valueOf(store.getString(KEY_SPEED, null) ?: "") }.getOrDefault(ScrollSpeed.NORMAL)
        set(value) = store.edit().putString(KEY_SPEED, value.name).apply()

    /** The matching options as last left. All off until the user turns one on. */
    var options: Options
        get() = Options(
            matchCase = store.getBoolean(KEY_OPTION_CASE, false),
            loose = store.getBoolean(KEY_OPTION_LOOSE, false),
            words = store.getBoolean(KEY_OPTION_WORDS, false),
            regex = store.getBoolean(KEY_OPTION_REGEX, false),
        )
        set(value) = store.edit()
            .putBoolean(KEY_OPTION_CASE, value.matchCase)
            .putBoolean(KEY_OPTION_LOOSE, value.loose)
            .putBoolean(KEY_OPTION_WORDS, value.words)
            .putBoolean(KEY_OPTION_REGEX, value.regex)
            .apply()

    private companion object {
        const val KEY_HANDLE = "handle"
        const val KEY_SYSTEM_SHORTCUT = "system_shortcut"
        const val KEY_HANDLE_Y = "handle_y"
        const val KEY_SHOW_MAP = "show_map"
        const val KEY_SPEED = "scroll_speed"
        const val KEY_MAX_PAGES = "max_pages"
        const val DEFAULT_MAX_PAGES = 100
        const val KEY_OPTION_CASE = "option_case"
        const val KEY_OPTION_LOOSE = "option_loose"
        const val KEY_OPTION_WORDS = "option_words"
        const val KEY_OPTION_REGEX = "option_regex"
        const val LEGACY_HISTORY = "recents"
    }
}
