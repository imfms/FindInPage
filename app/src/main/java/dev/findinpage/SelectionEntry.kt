package dev.findinpage

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * Whether "页内查找" appears in other apps' menus for selected text. That menu lists every
 * enabled activity that handles selected text, so this switches [ProcessTextActivity] on
 * and off. It is on unless switched off.
 */
object SelectionEntry {

    private fun component(ctx: Context) = ComponentName(ctx, ProcessTextActivity::class.java)

    fun isOn(ctx: Context): Boolean =
        ctx.packageManager.getComponentEnabledSetting(component(ctx)) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED

    fun set(ctx: Context, on: Boolean) {
        ctx.packageManager.setComponentEnabledSetting(
            component(ctx),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_DEFAULT else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            // Without this the system restarts the app, and with it the accessibility service.
            PackageManager.DONT_KILL_APP,
        )
    }
}
