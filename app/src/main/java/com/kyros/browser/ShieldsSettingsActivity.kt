package com.kyros.browser

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Full-screen Android TV Shields Settings screen providing complete control over:
 *  - Show the number of blocked items on the Shields icon
 *  - Trackers & ads blocking (Aggressive / Standard / Disabled)
 *  - Block scripts
 *  - Block fingerprinting
 *  - Block cookies (Block third-party cookies / Block all cookies / Allow all cookies)
 *  - Forget me when I close this site
 *  - Store contact information for future broken site reports
 *  - Allow element blocking in private windows (+ Block Elements selector manager)
 *  - Content filtering (regional/annoyance packs, social widgets, custom filter rules, list update)
 *  - Adblock-Only mode
 */
class ShieldsSettingsActivity : AppCompatActivity() {

    private lateinit var prefs: PreferencesStore
    private lateinit var vaultManager: CloudVaultManager
    private lateinit var rowsContainer: LinearLayout
    private lateinit var adblockOnlyCard: LinearLayout
    private lateinit var extrasCard: LinearLayout
    private lateinit var etSearch: EditText

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val searchableRows = mutableListOf<Pair<String, View>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_shields_settings)

        prefs = PreferencesStore(this)
        vaultManager = CloudVaultManager(this, prefs)

        rowsContainer = findViewById(R.id.rowsContainer)
        adblockOnlyCard = findViewById(R.id.adblockOnlyCard)
        extrasCard = findViewById(R.id.extrasCard)
        etSearch = findViewById(R.id.etSearchSettings)

        findViewById<View>(R.id.btnSettingsBack).setOnClickListener { finish() }

        buildAllRows()

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString()?.trim()?.lowercase(Locale.ROOT) ?: ""
                searchableRows.forEach { (keywords, view) ->
                    view.visibility = if (query.isEmpty() || keywords.contains(query)) View.VISIBLE else View.GONE
                }
            }
        })
    }

    private fun buildAllRows() {
        rowsContainer.removeAllViews()
        adblockOnlyCard.removeAllViews()
        extrasCard.removeAllViews()
        searchableRows.clear()

        // 1. Show the number of blocked items on the Shields icon
        addDivider(rowsContainer)
        addSwitchRow(
            rowsContainer,
            title = "Show the number of blocked items on the Shields icon",
            subtitle = null,
            checked = prefs.showBlockedCountBadge
        ) { prefs.showBlockedCountBadge = it }

        // 2. Trackers & ads blocking dropdown
        addDivider(rowsContainer)
        addDropdownRow(
            rowsContainer,
            title = "Trackers & ads blocking",
            subtitle = null,
            valueLabel = prefs.shieldLevel.label
        ) { valueView ->
            val levels = ShieldLevel.values()
            val labels = levels.map { it.label }.toTypedArray()
            AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                .setTitle("Trackers & ads blocking")
                .setSingleChoiceItems(labels, levels.indexOf(prefs.shieldLevel)) { dialog, idx ->
                    val chosen = levels[idx]
                    prefs.shieldLevel = chosen
                    prefs.shieldsEnabled = chosen != ShieldLevel.DISABLED
                    valueView.text = chosen.label
                    dialog.dismiss()
                }
                .show()
        }

        // 3. Block scripts
        addDivider(rowsContainer)
        addSwitchRow(
            rowsContainer,
            title = "Block scripts",
            subtitle = null,
            checked = prefs.blockScriptsEnabled
        ) {
            prefs.blockScriptsEnabled = it
            if (it) {
                Toast.makeText(this, "Scripts blocked (may break interactive video players)", Toast.LENGTH_SHORT).show()
            }
        }

        // 4. Block fingerprinting
        addDivider(rowsContainer)
        addSwitchRow(
            rowsContainer,
            title = "Block fingerprinting",
            subtitle = null,
            checked = prefs.antiFingerprintEnabled
        ) { prefs.antiFingerprintEnabled = it }

        // 5. Block cookies dropdown
        addDivider(rowsContainer)
        addDropdownRow(
            rowsContainer,
            title = "Block cookies",
            subtitle = null,
            valueLabel = prefs.cookieMode.label
        ) { valueView ->
            val modes = CookieMode.values()
            val labels = modes.map { it.label }.toTypedArray()
            AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                .setTitle("Block cookies")
                .setSingleChoiceItems(labels, modes.indexOf(prefs.cookieMode)) { dialog, idx ->
                    val chosen = modes[idx]
                    prefs.cookieMode = chosen
                    valueView.text = chosen.label
                    dialog.dismiss()
                }
                .show()
        }

        // 6. Forget me when I close this site
        addDivider(rowsContainer)
        addSwitchRow(
            rowsContainer,
            title = "Forget me when I close this site",
            subtitle = "Clears cookies and other site data when you close a site",
            checked = prefs.forgetSiteOnClose
        ) { prefs.forgetSiteOnClose = it }

        // 7. Store contact information for future broken site reports
        addDivider(rowsContainer)
        addSwitchRow(
            rowsContainer,
            title = "Store contact information for future broken site reports",
            subtitle = "If you provide contact info it will be stored for future reports",
            checked = prefs.storeBrokenReportContact
        ) { enabled ->
            prefs.storeBrokenReportContact = enabled
            if (!enabled) prefs.brokenReportContact = ""
        }

        // 8. Allow element blocking in private windows
        addDivider(rowsContainer)
        addSwitchRow(
            rowsContainer,
            title = "Allow element blocking in private windows",
            subtitle = "Enables the Shields Block Elements feature in private windows. Note that elements blocked in private windows will also be blocked in non-private windows.",
            checked = prefs.allowElementBlockInPrivate
        ) { prefs.allowElementBlockInPrivate = it }

        // 9. Content filtering >
        addDivider(rowsContainer)
        addNavigationRow(
            rowsContainer,
            title = "Content filtering",
            subtitle = "Enable custom filters that block regional and language-specific trackers and Annoyances"
        ) { showContentFilteringDialog() }

        // Adblock-Only mode section
        addSwitchRow(
            adblockOnlyCard,
            title = "Adblock-Only mode",
            subtitle = "Use only ad and tracker blocking rules of Kyros Shields. Warning: removes all privacy, cookie-blocking, HTTPS upgrade, and fingerprinting protections.",
            checked = prefs.adblockOnlyMode
        ) { enabled ->
            prefs.adblockOnlyMode = enabled
            Toast.makeText(
                this,
                if (enabled) "Adblock-Only mode ON (privacy protections paused)" else "Full Kyros Shields restored",
                Toast.LENGTH_SHORT
            ).show()
        }

        // Video & TV Extras
        addSwitchRow(
            extrasCard,
            title = "Block ad redirects & popunders",
            subtitle = "Stops click-hijack redirects and invisible streaming overlays",
            checked = prefs.blockAdRedirectsEnabled
        ) { prefs.blockAdRedirectsEnabled = it }

        addDivider(extrasCard)
        addSwitchRow(
            extrasCard,
            title = "YouTube & YT Music ad skipper",
            subtitle = "Strips player ad metadata and fast-forwards verified ad breaks",
            checked = prefs.ytAdSkipperEnabled
        ) { prefs.ytAdSkipperEnabled = it }

        addDivider(extrasCard)
        addSwitchRow(
            extrasCard,
            title = "Smooth video (Force H.264 HW decode)",
            subtitle = "Prevents AV1/VP9 CPU lag on budget 2021 Android 11 TVs",
            checked = prefs.forceH264Enabled
        ) { prefs.forceH264Enabled = it }

        addDivider(extrasCard)
        addNavigationRow(
            extrasCard,
            title = "Block elements (Custom CSS rules)",
            subtitle = "${prefs.customElementSelectors.size} custom element rules active"
        ) { showBlockElementsDialog() }
    }

    private fun showContentFilteringDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(14), dp(22), dp(8))
        }

        val info = TextView(this).apply {
            text = "Built-in rules: 92,000+ (offline)\nOISD Small live list synced over HTTPS every 24h."
            setTextColor(getColor(R.color.kyros_cyan))
            textSize = 13f
        }
        layout.addView(info)

        val annoyances = CheckBox(this).apply {
            text = "Annoyances & Cookie Notices"
            isChecked = prefs.blockCookieBannersEnabled
            setTextColor(getColor(R.color.text_primary))
            setOnCheckedChangeListener { _, isChecked -> prefs.blockCookieBannersEnabled = isChecked }
        }
        val social = CheckBox(this).apply {
            text = "Social Media Tracking Widgets"
            isChecked = prefs.blockSocialWidgetsEnabled
            setTextColor(getColor(R.color.text_primary))
            setOnCheckedChangeListener { _, isChecked -> prefs.blockSocialWidgetsEnabled = isChecked }
        }
        val cosmetic = CheckBox(this).apply {
            text = "Cosmetic Ad-Slot Hiding & Sweeper"
            isChecked = prefs.cosmeticFilterEnabled
            setTextColor(getColor(R.color.text_primary))
            setOnCheckedChangeListener { _, isChecked -> prefs.cosmeticFilterEnabled = isChecked }
        }
        val customRules = EditText(this).apply {
            hint = "Custom domain rules (one per line, e.g. ads.example.com)"
            setText(prefs.customFilterRulesText)
            minLines = 3
            maxLines = 6
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
        }

        layout.addView(annoyances)
        layout.addView(social)
        layout.addView(cosmetic)
        layout.addView(customRules)

        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Content filtering")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                prefs.customFilterRulesText = customRules.text.toString()
                Toast.makeText(this, "Content filtering saved.", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Update Lists Now") { _, _ ->
                Toast.makeText(this, "Updating OISD Small over HTTPS…", Toast.LENGTH_SHORT).show()
                ioExecutor.execute {
                    val res = vaultManager.downloadBlocklistUpdate(prefs.customBlocklistUrl)
                    mainHandlerToast(res.message)
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showBlockElementsDialog() {
        val current = prefs.customElementSelectors.toMutableSet()
        val input = EditText(this).apply {
            hint = "CSS selector to hide (e.g. .popup-banner or #promo)"
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(14), dp(22), dp(8))
        }
        val listTv = TextView(this).apply {
            text = if (current.isEmpty()) "No custom blocked elements yet." else current.joinToString("\n")
            setTextColor(getColor(R.color.text_secondary))
            textSize = 12f
        }
        layout.addView(listTv)
        layout.addView(input)

        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Block elements")
            .setView(layout)
            .setPositiveButton("Add Rule") { _, _ ->
                val sel = input.text.toString().trim()
                if (ShieldEngine.isSafeCssSelector(sel)) {
                    current.add(sel)
                    prefs.customElementSelectors = current
                    buildAllRows()
                    Toast.makeText(this, "Blocked selector: $sel", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Invalid CSS selector.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("Clear All") { _, _ ->
                prefs.customElementSelectors = emptySet()
                buildAllRows()
                Toast.makeText(this, "Cleared custom element rules.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun addDivider(parent: LinearLayout) {
        parent.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1)
            ).apply { topMargin = dp(2); bottomMargin = dp(2) }
            setBackgroundColor(Color.parseColor("#2A2C38"))
        })
    }

    private fun attachRowMotion(row: View) {
        row.setOnFocusChangeListener { v, hasFocus ->
            val s = if (hasFocus) 1.016f else 1.0f
            v.animate()
                .scaleX(s)
                .scaleY(s)
                .setDuration(140L)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.1f))
                .start()
        }
    }

    private fun addSwitchRow(
        parent: LinearLayout,
        title: String,
        subtitle: String?,
        checked: Boolean,
        onChanged: (Boolean) -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = getDrawable(R.drawable.bg_shields_row)
            isFocusable = true
            isClickable = true
            setPadding(dp(10), dp(12), dp(10), dp(12))
        }
        val textCol = buildTextColumn(title, subtitle)
        val toggle = Switch(this).apply {
            isChecked = checked
            isFocusable = false
            isClickable = false
        }
        row.addView(textCol)
        row.addView(toggle)
        row.setOnClickListener {
            val next = !toggle.isChecked
            toggle.isChecked = next
            onChanged(next)
        }
        attachRowMotion(row)
        parent.addView(row)
        searchableRows.add(("$title ${subtitle ?: ""}").lowercase(Locale.ROOT) to row)
    }

    private fun addDropdownRow(
        parent: LinearLayout,
        title: String,
        subtitle: String?,
        valueLabel: String,
        onClick: (TextView) -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = getDrawable(R.drawable.bg_shields_row)
            isFocusable = true
            isClickable = true
            setPadding(dp(10), dp(12), dp(10), dp(12))
        }
        val textCol = buildTextColumn(title, subtitle)
        val pill = TextView(this).apply {
            text = "$valueLabel  ⌄"
            setTextColor(getColor(R.color.text_primary))
            textSize = 13f
            background = getDrawable(R.drawable.bg_dropdown_pill)
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        row.addView(textCol)
        row.addView(pill)
        row.setOnClickListener { onClick(pill) }
        attachRowMotion(row)
        parent.addView(row)
        searchableRows.add(("$title ${subtitle ?: ""} $valueLabel").lowercase(Locale.ROOT) to row)
    }

    private fun addNavigationRow(
        parent: LinearLayout,
        title: String,
        subtitle: String?,
        onClick: () -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = getDrawable(R.drawable.bg_shields_row)
            isFocusable = true
            isClickable = true
            setPadding(dp(10), dp(12), dp(10), dp(12))
        }
        val textCol = buildTextColumn(title, subtitle)
        val arrow = TextView(this).apply {
            text = "›"
            setTextColor(getColor(R.color.text_secondary))
            textSize = 22f
            setPadding(dp(10), 0, dp(6), 0)
        }
        row.addView(textCol)
        row.addView(arrow)
        row.setOnClickListener { onClick() }
        attachRowMotion(row)
        parent.addView(row)
        searchableRows.add(("$title ${subtitle ?: ""}").lowercase(Locale.ROOT) to row)
    }

    private fun buildTextColumn(title: String, subtitle: String?): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(16)
            }
            addView(TextView(context).apply {
                text = title
                setTextColor(getColor(R.color.text_primary))
                textSize = 14f
                setTypeface(typeface, Typeface.NORMAL)
            })
            if (!subtitle.isNullOrBlank()) {
                addView(TextView(context).apply {
                    text = subtitle
                    setTextColor(getColor(R.color.text_secondary))
                    textSize = 12f
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(2) }
                })
            }
        }

    private fun mainHandlerToast(message: String) {
        runOnUiThread {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            // Ensure custom file exists note stays clean
            if (File(filesDir, "custom_shield_domains.txt").exists()) {
                buildAllRows()
            }
        }
    }

    override fun onDestroy() {
        ioExecutor.shutdown()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
