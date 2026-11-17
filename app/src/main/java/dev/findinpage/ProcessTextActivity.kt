package dev.findinpage

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * The "页内查找" item in the menu other apps show for selected text.
 *
 * It has no screen of its own: it hands the selected text to the find bar and gets out of
 * the way at once. Nothing is sent back, so the selected text is never changed, even when
 * it was selected in a text field.
 */
class ProcessTextActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
        val service = FindService.instance
        if (service != null) {
            service.findSelected(text)
        } else {
            // The service is off: show the screen that explains how to turn it on.
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }
}
