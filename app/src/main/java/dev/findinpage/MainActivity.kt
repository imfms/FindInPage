package dev.findinpage

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Switch
import android.widget.TextView

/** The app's only settings screen: is the service on, the handle toggle, and how to use it. */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_main)

        findViewById<TextView>(R.id.enable).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Switch>(R.id.handle_switch).apply {
            isChecked = prefs.handleEnabled
            setOnCheckedChangeListener { _, checked ->
                prefs.handleEnabled = checked
                FindService.instance?.syncHandle()
            }
        }
        findViewById<Switch>(R.id.system_button_switch).apply {
            isChecked = prefs.systemShortcut
            setOnCheckedChangeListener { _, checked ->
                prefs.systemShortcut = checked
                FindService.instance?.syncSystemShortcut()
            }
        }
        // Which build this is, for telling bug reports apart; selectable so it can be copied.
        findViewById<TextView>(R.id.version).text = getString(R.string.main_version, BuildConfig.VERSION_NAME)
        findViewById<TextView>(R.id.demo).setOnClickListener {
            startActivity(Intent(this, DemoActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        val on = isServiceEnabled()
        findViewById<TextView>(R.id.status).setText(if (on) R.string.main_status_on else R.string.main_status_off)
        findViewById<TextView>(R.id.status_detail).setText(if (on) R.string.main_status_on_detail else R.string.main_status_off_detail)
        findViewById<TextView>(R.id.enable).setText(if (on) R.string.main_manage else R.string.main_enable)
    }

    private fun isServiceEnabled(): Boolean {
        if (FindService.instance != null) return true
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(this, FindService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }
}
