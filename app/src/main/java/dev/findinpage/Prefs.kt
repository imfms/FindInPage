package dev.findinpage

import android.content.Context
import dev.findinpage.core.Options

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
     * Whether to ask the system for its accessibility button as another way to open the bar.
     * Off by default: on recent Android versions asking for it puts a floating button on
     * screen at all times, which mostly duplicates the edge tab.
     */
    var systemButton: Boolean
        get() = store.getBoolean(KEY_SYSTEM_BUTTON, false)
        set(value) = store.edit().putBoolean(KEY_SYSTEM_BUTTON, value).apply()

    /** Vertical position of the edge tab, as a fraction of the screen height. */
    var handleY: Float
        get() = store.getFloat(KEY_HANDLE_Y, 0.6f)
        set(value) = store.edit().putFloat(KEY_HANDLE_Y, value.coerceIn(0f, 1f)).apply()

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
        const val KEY_SYSTEM_BUTTON = "system_button"
        const val KEY_HANDLE_Y = "handle_y"
        const val KEY_OPTION_CASE = "option_case"
        const val KEY_OPTION_LOOSE = "option_loose"
        const val KEY_OPTION_WORDS = "option_words"
        const val KEY_OPTION_REGEX = "option_regex"
        const val LEGACY_HISTORY = "recents"
    }
}
