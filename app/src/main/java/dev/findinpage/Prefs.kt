package dev.findinpage

import android.content.Context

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

    private companion object {
        const val KEY_HANDLE = "handle"
        const val KEY_SYSTEM_BUTTON = "system_button"
        const val KEY_HANDLE_Y = "handle_y"
        const val LEGACY_HISTORY = "recents"
    }
}
