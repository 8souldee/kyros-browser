package com.kyros.browser

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity

/**
 * Legacy entry point kept so existing shortcuts smoothly open the unified
 * two-pane SettingsActivity on the Privacy & Shields section.
 */
class ShieldsSettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val host = intent.getStringExtra(SettingsActivity.EXTRA_HOST)
            ?: intent.getStringExtra("extra_host")
            ?: ""
        val url = intent.getStringExtra(SettingsActivity.EXTRA_URL)
            ?: intent.getStringExtra("extra_url")
            ?: ""
        startActivity(SettingsActivity.createIntent(this, SettingsActivity.SECTION_SHIELDS, host, url))
        finish()
    }
}
