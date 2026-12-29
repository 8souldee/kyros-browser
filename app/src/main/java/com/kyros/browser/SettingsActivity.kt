package com.kyros.browser

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.google.android.material.switchmaterial.SwitchMaterial
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Unified two-pane flagship Android TV Settings Hub for Kyros Browser.
 * Keeps every setting cleanly separated into 8 distinct categories with generous spacing,
 * clear visual hierarchy, and smooth D-pad navigation.
 */
class SettingsActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SECTION = "extra_section"
        const val SECTION_GENERAL = "general"
        const val SECTION_SHIELDS = "shields"
        const val SECTION_APPEARANCE = "appearance"
        const val SECTION_MEDIA = "media"
        const val SECTION_REMOTE = "remote"
        const val SECTION_DATA = "data"
        const val SECTION_VAULT = "vault"
        const val SECTION_ABOUT = "about"

        const val EXTRA_HOST = "extra_host"
        const val EXTRA_URL = "extra_url"
        const val ACTION_CLEAR_DATA_NOW = "action_clear_data_now"
        const val ACTION_OPEN_HISTORY = "action_open_history"

        fun createIntent(
            context: Context,
            section: String = SECTION_GENERAL,
            host: String = "",
            url: String = ""
        ): Intent = Intent(context, SettingsActivity::class.java).apply {
            putExtra(EXTRA_SECTION, section)
            putExtra(EXTRA_HOST, host)
            putExtra(EXTRA_URL, url)
        }
    }

    private data class NavCategory(
        val id: String,
        val label: String,
        val subtitle: String,
        val iconRes: Int
    )

    private val categories = listOf(
        NavCategory(SECTION_GENERAL, "General", "Search engine, site identity, and startup behavior", R.drawable.ic_sliders),
        NavCategory(SECTION_SHIELDS, "Privacy & Shields", "Ad, tracker, script, fingerprinting, and cookie defenses", R.drawable.ic_shield_check),
        NavCategory(SECTION_APPEARANCE, "Appearance", "TV reading scale and eye-care night tint", R.drawable.ic_palette),
        NavCategory(SECTION_MEDIA, "Video & Audio", "Smooth playback codec control, ad skipper, and TV audio presets", R.drawable.ic_video),
        NavCategory(SECTION_REMOTE, "Remote & Cursor", "Virtual pointer behavior, glide speed, and shortcuts", R.drawable.ic_remote),
        NavCategory(SECTION_DATA, "History & Data", "Live memory monitor, browsing history, and exit cleanup", R.drawable.ic_history),
        NavCategory(SECTION_VAULT, "Cloud Vault", "500 MB / 1 GB offline archive and encrypted WebDAV sync", R.drawable.ic_cloud),
        NavCategory(SECTION_ABOUT, "About Kyros", "Version, active filter rules, security, and license", R.drawable.ic_info)
    )

    private lateinit var prefs: PreferencesStore
    private lateinit var cloudVault: CloudVaultManager
    private lateinit var historyManager: HistoryManager
    private lateinit var audioController: AudioBoostController
    private lateinit var navList: LinearLayout
    private lateinit var detailContainer: LinearLayout
    private lateinit var detailScroll: ScrollView
    private lateinit var tvSectionTitle: TextView
    private lateinit var tvSectionSubtitle: TextView
    private lateinit var btnSubBack: TextView

    private val navViews = mutableMapOf<String, View>()
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private var activeSectionId = SECTION_GENERAL
    private var inContentFilteringSubpage = false
    private var currentHost = ""
    private var currentUrl = ""
    private var fontRegular: Typeface? = null
    private var fontMedium: Typeface? = null
    private var fontSemiBold: Typeface? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        prefs = PreferencesStore(this)
        cloudVault = CloudVaultManager(this, prefs)
        historyManager = HistoryManager(this)
        audioController = AudioBoostController(this)

        fontRegular = ResourcesCompat.getFont(this, R.font.plus_jakarta_regular)
        fontMedium = ResourcesCompat.getFont(this, R.font.plus_jakarta_medium)
        fontSemiBold = ResourcesCompat.getFont(this, R.font.plus_jakarta_semibold)

        currentHost = intent.getStringExtra(EXTRA_HOST) ?: ""
        currentUrl = intent.getStringExtra(EXTRA_URL) ?: ""
        activeSectionId = intent.getStringExtra(EXTRA_SECTION) ?: SECTION_GENERAL

        navList = findViewById(R.id.settingsNavList)
        detailContainer = findViewById(R.id.settingsDetailContainer)
        detailScroll = findViewById(R.id.settingsDetailScroll)
        tvSectionTitle = findViewById(R.id.tvSectionTitle)
        tvSectionSubtitle = findViewById(R.id.tvSectionSubtitle)
        btnSubBack = findViewById(R.id.btnSubBack)

        findViewById<View>(R.id.settingsNavRail)?.let { rail ->
            val widthDp = resources.configuration.screenWidthDp
            val railWidthDp = if (widthDp < 600) 136 else 240
            rail.layoutParams = rail.layoutParams.apply {
                width = (railWidthDp * resources.displayMetrics.density).toInt()
            }
        }

        findViewById<View>(R.id.btnSettingsBack).setOnClickListener {
            if (inContentFilteringSubpage) {
                inContentFilteringSubpage = false
                renderActiveSection()
            } else {
                finish()
            }
        }
        btnSubBack.setOnClickListener {
            inContentFilteringSubpage = false
            renderActiveSection()
        }

        buildSidebar()
        selectSection(activeSectionId, focusDetail = false)

        onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (inContentFilteringSubpage) {
                        inContentFilteringSubpage = false
                        renderActiveSection()
                    } else {
                        finish()
                    }
                }
            }
        )
        applyScreenPrivacyLock()
    }

    private fun applyScreenPrivacyLock() {
        if (prefs.screenPrivacyLock) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val focused = currentFocus
            if (event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT && focused != null && isDescendantOf(focused, navList)) {
                val target = findFirstFocusable(detailContainer)
                if (target != null) {
                    target.requestFocus()
                    return true
                }
            } else if (event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT && focused != null && isDescendantOf(focused, detailContainer)) {
                // Only jump back to sidebar if not on a horizontal stepper '+' button
                val text = (focused as? TextView)?.text?.toString()
                if (text != "+") {
                    navViews[activeSectionId]?.requestFocus()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun isDescendantOf(child: View, parent: ViewGroup): Boolean {
        var cur: android.view.ViewParent? = child.parent
        while (cur != null) {
            if (cur === parent) return true
            cur = cur.parent
        }
        return false
    }

    private fun findFirstFocusable(group: ViewGroup): View? {
        for (i in 0 until group.childCount) {
            val c = group.getChildAt(i)
            if (c.isFocusable && c.visibility == View.VISIBLE) return c
            if (c is ViewGroup) {
                val found = findFirstFocusable(c)
                if (found != null) return found
            }
        }
        return null
    }

    override fun onDestroy() {
        super.onDestroy()
        audioController.release()
        ioExecutor.shutdownNow()
    }

    private fun buildSidebar() {
        navList.removeAllViews()
        navViews.clear()
        val inflater = LayoutInflater.from(this)
        categories.forEach { cat ->
            val row = inflater.inflate(R.layout.item_settings_nav, navList, false)
            val icon = row.findViewById<ImageView>(R.id.ivNavIcon)
            val label = row.findViewById<TextView>(R.id.tvNavLabel)
            icon.setImageResource(cat.iconRes)
            label.text = cat.label
            row.setOnClickListener {
                inContentFilteringSubpage = false
                selectSection(cat.id, focusDetail = false)
            }
            row.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus && activeSectionId != cat.id && !inContentFilteringSubpage) {
                    selectSection(cat.id, focusDetail = false)
                }
            }
            navList.addView(row)
            navViews[cat.id] = row
        }
    }

    private fun selectSection(id: String, focusDetail: Boolean) {
        activeSectionId = id
        navViews.forEach { (catId, view) ->
            val selected = catId == id
            view.isSelected = selected
            val icon = view.findViewById<ImageView>(R.id.ivNavIcon)
            icon.setColorFilter(
                ContextCompat.getColor(this, if (selected) R.color.accent_ice else R.color.text_muted)
            )
        }
        renderActiveSection()
        if (focusDetail) {
            detailContainer.post { detailContainer.requestFocus() }
        }
    }

    private fun renderActiveSection() {
        detailContainer.removeAllViews()
        detailScroll.scrollTo(0, 0)
        val cat = categories.find { it.id == activeSectionId } ?: categories.first()

        if (activeSectionId == SECTION_SHIELDS && inContentFilteringSubpage) {
            tvSectionTitle.text = "Content Filtering"
            tvSectionSubtitle.text = "Filter lists, cookie notices, cosmetic rules, and custom domains"
            btnSubBack.visibility = View.VISIBLE
            renderContentFiltering()
            return
        }

        btnSubBack.visibility = View.GONE
        tvSectionTitle.text = cat.label
        tvSectionSubtitle.text = cat.subtitle

        when (activeSectionId) {
            SECTION_GENERAL -> renderGeneral()
            SECTION_SHIELDS -> renderShields()
            SECTION_APPEARANCE -> renderAppearance()
            SECTION_MEDIA -> renderMedia()
            SECTION_REMOTE -> renderRemote()
            SECTION_DATA -> renderHistoryAndData()
            SECTION_VAULT -> renderCloudVault()
            SECTION_ABOUT -> renderAbout()
        }
    }

    // ─── 1. General ───────────────────────────────────────────────────────────────

    private fun renderGeneral() {
        addSectionLabel("SEARCH & IDENTITY")
        val card = createCard()

        val engine = SearchEngines.byId(prefs.searchEngineId)
        addDropdownRow(
            card,
            "Default search engine",
            "Used from both the Home search bar and top address bar",
            engine.label
        ) {
            val labels = SearchEngines.ALL.map { it.label }.toTypedArray()
            val cur = SearchEngines.ALL.indexOfFirst { it.id == prefs.searchEngineId }.coerceAtLeast(1)
            AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                .setTitle("Default search engine")
                .setSingleChoiceItems(labels, cur) { d, which ->
                    prefs.searchEngineId = SearchEngines.ALL[which].id
                    d.dismiss()
                    renderActiveSection()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        addDivider(card)
        addSwitchRow(
            card,
            "Desktop site mode",
            "Request full desktop layouts instead of compact mobile/TV pages",
            prefs.desktopUserAgent
        ) { prefs.desktopUserAgent = it }
        detailContainer.addView(card)

        addSectionLabel("STARTUP")
        val startupCard = createCard()
        addSwitchRow(
            startupCard,
            "Restore last visited page",
            "Reopen your previous page automatically when launching Kyros",
            prefs.startupRestoreSession
        ) { prefs.startupRestoreSession = it }
        detailContainer.addView(startupCard)
    }

    // ─── 2. Privacy & Shields (All 10 exact requested controls) ───────────────────

    private fun renderShields() {
        addSectionLabel("SECURITY & ENCRYPTION STATUS")
        val statusCard = createCard()
        val activeDefenses = listOfNotNull(
            if (prefs.safeBrowsingEnabled) "Safe Browsing" else null,
            if (prefs.strictMixedContent) "HTTPS-Only" else null,
            if (prefs.blockDangerousDownloads) "Download Guard" else null,
            if (prefs.screenPrivacyLock) "Screen Lock" else null
        ).joinToString(" · ").ifBlank { "Standard" }
        addInfoRow(
            statusCard,
            "Protection Active  ·  ${prefs.totalBlocked} blocked",
            "AES-256-GCM Local Vault  ·  $activeDefenses"
        )
        detailContainer.addView(statusCard)

        addSectionLabel("PROTECTION & BLOCKING")
        val card1 = createCard()

        addSwitchRow(
            card1,
            "Show the number of blocked items on the Shields icon",
            "Display live tracker and ad count inside the toolbar badge",
            prefs.showBlockedCountBadge
        ) { prefs.showBlockedCountBadge = it }

        addDivider(card1)
        val levelText = when (prefs.shieldLevel) {
            ShieldLevel.AGGRESSIVE -> "Aggressive"
            ShieldLevel.STANDARD -> "Standard"
            ShieldLevel.DISABLED -> "Disabled"
        }
        addDropdownRow(
            card1,
            "Trackers & ads blocking",
            "Choose how strongly Kyros blocks third-party ads and trackers",
            levelText
        ) {
            val items = arrayOf("Aggressive", "Standard", "Disabled")
            val vals = arrayOf(ShieldLevel.AGGRESSIVE, ShieldLevel.STANDARD, ShieldLevel.DISABLED)
            val idx = vals.indexOf(prefs.shieldLevel).coerceAtLeast(0)
            AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                .setTitle("Trackers & ads blocking")
                .setSingleChoiceItems(items, idx) { d, which ->
                    prefs.shieldLevel = vals[which]
                    if (vals[which] == ShieldLevel.DISABLED) {
                        prefs.shieldsEnabled = false
                    } else {
                        prefs.shieldsEnabled = true
                    }
                    d.dismiss()
                    renderActiveSection()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        addDivider(card1)
        addSwitchRow(
            card1,
            "Block scripts",
            "Disables JavaScript globally. May break video players and interactive apps.",
            prefs.blockScriptsEnabled
        ) { prefs.blockScriptsEnabled = it }

        addDivider(card1)
        addSwitchRow(
            card1,
            "Block fingerprinting",
            "Limits browser traits used to track you across sites (skipped on verification pages)",
            prefs.antiFingerprintEnabled
        ) { prefs.antiFingerprintEnabled = it }

        addDivider(card1)
        val cookieText = when (prefs.cookieMode) {
            CookieMode.BLOCK_THIRD_PARTY -> "Block third-party cookies"
            CookieMode.BLOCK_ALL -> "Block all cookies"
            CookieMode.ALLOW_ALL -> "Allow all cookies"
        }
        addDropdownRow(
            card1,
            "Block cookies",
            "Control how cross-site and first-party cookies are stored",
            cookieText
        ) {
            val items = arrayOf("Block third-party cookies", "Block all cookies", "Allow all cookies")
            val vals = arrayOf(CookieMode.BLOCK_THIRD_PARTY, CookieMode.BLOCK_ALL, CookieMode.ALLOW_ALL)
            val idx = vals.indexOf(prefs.cookieMode).coerceAtLeast(0)
            AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                .setTitle("Block cookies")
                .setSingleChoiceItems(items, idx) { d, which ->
                    prefs.cookieMode = vals[which]
                    d.dismiss()
                    renderActiveSection()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        addDivider(card1)
        addSwitchRow(
            card1,
            "Forget me when I close this site",
            "Clears cookies and other site data when you close a site",
            prefs.forgetSiteOnClose
        ) { prefs.forgetSiteOnClose = it }

        detailContainer.addView(card1)

        addSectionLabel("ELEMENTS, REPORTS & FILTERING")
        val card2 = createCard()

        addSwitchRow(
            card2,
            "Store contact information for future broken site reports",
            "If you provide contact info it will be stored for future reports",
            prefs.storeBrokenReportContact
        ) { enabled ->
            prefs.storeBrokenReportContact = enabled
            if (!enabled) prefs.brokenReportContact = ""
        }

        addDivider(card2)
        addSwitchRow(
            card2,
            "Allow element blocking in private windows",
            "Apply custom hidden page-element selectors inside Private tabs too",
            prefs.allowElementBlockInPrivate
        ) { prefs.allowElementBlockInPrivate = it }

        addDivider(card2)
        addNavigationRow(
            card2,
            "Content filtering",
            "Cookie banners, social widgets, cosmetic hiding, custom rules & list updates"
        ) {
            inContentFilteringSubpage = true
            renderActiveSection()
        }

        addDivider(card2)
        addNavigationRow(
            card2,
            "Manage blocked elements",
            "${prefs.customElementSelectors.size} custom CSS element rule(s) active"
        ) { showElementBlockerDialog() }

        addDivider(card2)
        addNavigationRow(
            card2,
            "Report a broken site",
            if (currentHost.isNotBlank()) "Generate a local report for $currentHost" else "Create a local diagnostic note"
        ) { showReportBrokenSiteDialog() }

        detailContainer.addView(card2)

        addSectionLabel("DEVICE & SCREEN PRIVACY")
        val card3 = createCard()
        addSwitchRow(
            card3,
            "Screen privacy lock",
            "Blocks screenshots, screen recording, and Android recents thumbnails",
            prefs.screenPrivacyLock
        ) {
            prefs.screenPrivacyLock = it
            applyScreenPrivacyLock()
        }
        addDivider(card3)
        addSwitchRow(
            card3,
            "Adblock-Only mode",
            "Turns off cookie blocking, fingerprinting shields, HTTPS upgrades, and tracking-link cleanup — keeps only ad blocking active",
            prefs.adblockOnlyMode
        ) { prefs.adblockOnlyMode = it }
        detailContainer.addView(card3)

        addSectionLabel("BROWSER HARDENING & SAFE BROWSING")
        val hardenCard = createCard()
        addSwitchRow(
            hardenCard,
            "Google Safe Browsing protection",
            "Blocks known phishing, malware, and deceptive sites before they load",
            prefs.safeBrowsingEnabled
        ) {
            prefs.safeBrowsingEnabled = it
            renderActiveSection()
        }
        addDivider(hardenCard)
        addSwitchRow(
            hardenCard,
            "Strict HTTPS-only (block mixed content)",
            "Prevents insecure HTTP scripts or frames from loading inside HTTPS pages",
            prefs.strictMixedContent
        ) {
            prefs.strictMixedContent = it
            renderActiveSection()
        }
        addDivider(hardenCard)
        addSwitchRow(
            hardenCard,
            "Download guard (.apk / .exe / .sh)",
            "Warns before saving executable or potentially risky installer files",
            prefs.blockDangerousDownloads
        ) {
            prefs.blockDangerousDownloads = it
            renderActiveSection()
        }
        addDivider(hardenCard)
        addNavigationRow(
            hardenCard,
            "Instant Panic Wipe",
            "Immediately erases cookies, cache, web storage, and encrypted history"
        ) {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
            KyrosCacheManager.clearAllSafeCaches(this)
            com.kyros.browser.nuvio.NuvioImageLoader.trimMemory()
            historyManager.clear()
            Toast.makeText(this, "All browsing traces wiped securely", Toast.LENGTH_LONG).show()
            renderActiveSection()
        }
        detailContainer.addView(hardenCard)
    }

    private fun renderContentFiltering() {
        addSectionLabel("LISTS & ANNOYANCES")
        val card = createCard()

        addSwitchRow(
            card,
            "Block cookie & consent banners",
            "Automatically hides intrusive GDPR popups and overlays",
            prefs.blockCookieBannersEnabled
        ) { prefs.blockCookieBannersEnabled = it }

        addDivider(card)
        addSwitchRow(
            card,
            "Block social widgets & embeds",
            "Prevents social trackers and floating share buttons from loading",
            prefs.blockSocialWidgetsEnabled
        ) { prefs.blockSocialWidgetsEnabled = it }

        addDivider(card)
        addSwitchRow(
            card,
            "Cosmetic element hiding",
            "Collapses empty ad frames and sponsored layout slots",
            prefs.cosmeticFilterEnabled
        ) { prefs.cosmeticFilterEnabled = it }

        addDivider(card)
        addSwitchRow(
            card,
            "Block ad redirects & popunders",
            "Stops hijacked navigation to known ad networks",
            prefs.blockAdRedirectsEnabled
        ) { prefs.blockAdRedirectsEnabled = it }

        addDivider(card)
        addSwitchRow(
            card,
            "Block popup windows",
            "Prevents background popup tabs and spam prompts",
            prefs.blockPopupsEnabled
        ) { prefs.blockPopupsEnabled = it }

        addDivider(card)
        addSwitchRow(
            card,
            "Force HTTPS upgrades",
            "Automatically upgrades insecure http:// links when supported",
            prefs.httpsUpgradeEnabled
        ) { prefs.httpsUpgradeEnabled = it }

        addDivider(card)
        addSwitchRow(
            card,
            "Strip tracking parameters",
            "Removes utm_*, fbclid, gclid, and similar link trackers",
            prefs.stripTrackingEnabled
        ) { prefs.stripTrackingEnabled = it }
        detailContainer.addView(card)

        addSectionLabel("CUSTOM RULES & UPDATES")
        val ruleCard = createCard()
        addNavigationRow(
            ruleCard,
            "Custom domain rules",
            "Add your own ||domain^ or hostname blocking rules"
        ) { showCustomRulesDialog() }
        addDivider(ruleCard)
        val lastSync = if (prefs.lastBlocklistSyncMs > 0L) {
            SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date(prefs.lastBlocklistSyncMs))
        } else {
            "Bundled list active"
        }
        addNavigationRow(
            ruleCard,
            "Update filter lists now",
            "Last sync: $lastSync  ·  Source: OISD Small"
        ) { updateFilterListsNow() }
        detailContainer.addView(ruleCard)
    }

    // ─── 3. Appearance ────────────────────────────────────────────────────────────

    private fun renderAppearance() {
        addSectionLabel("TV DISPLAY & COMFORT")
        val card = createCard()
        addStepperRow(
            card,
            "Reading text size",
            "Adjust webpage text scale for comfortable couch viewing",
            "${prefs.pageZoomPercent}%",
            onMinus = {
                prefs.pageZoomPercent = (prefs.pageZoomPercent - 10).coerceAtLeast(80)
                renderActiveSection()
            },
            onPlus = {
                prefs.pageZoomPercent = (prefs.pageZoomPercent + 10).coerceAtMost(150)
                renderActiveSection()
            }
        )
        addDivider(card)
        addSwitchRow(
            card,
            "Night Tint eye-care dimmer",
            "Adds a soft warm dimming veil over bright websites at night",
            prefs.nightDimmerEnabled
        ) { prefs.nightDimmerEnabled = it }
        detailContainer.addView(card)
    }

    // ─── 4. Video & Audio ─────────────────────────────────────────────────────────

    private fun renderMedia() {
        addSectionLabel("VIDEO PLAYBACK")
        val vCard = createCard()
        addSwitchRow(
            vCard,
            "Hardware GPU acceleration",
            "Offloads webpage & video compositing to the TV GPU instead of CPU/RAM",
            prefs.gpuOffloadEnabled
        ) { prefs.gpuOffloadEnabled = it }
        addDivider(vCard)
        addSwitchRow(
            vCard,
            "Smooth Video (Force H.264 / skip AV1)",
            "Steers streams toward hardware-decoded codecs on budget TV chips",
            prefs.forceH264Enabled
        ) { prefs.forceH264Enabled = it }
        addDivider(vCard)
        addSwitchRow(
            vCard,
            "YouTube & YT Music ad skipper",
            "Strips ad payloads and fast-forwards verified ad breaks without stopping songs",
            prefs.ytAdSkipperEnabled
        ) { prefs.ytAdSkipperEnabled = it }
        detailContainer.addView(vCard)

        addSectionLabel("AUDIO ENGINE")
        val aCard = createCard()
        val presetLabel = when (prefs.audioPreset) {
            AudioPreset.CINEMA -> "Cinema"
            AudioPreset.MUSIC -> "Music+"
            AudioPreset.VOICE -> "Voice"
            AudioPreset.OFF -> "Off"
        }
        addDropdownRow(
            aCard,
            "Sound preset",
            "Applies loudness, bass, and EQ profile when supported by TV firmware",
            presetLabel
        ) {
            val labels = arrayOf("Cinema (Punchy)", "Music+ (Warm Bass)", "Voice (Clear Dialog)", "Off (Bypass)")
            val vals = arrayOf(AudioPreset.CINEMA, AudioPreset.MUSIC, AudioPreset.VOICE, AudioPreset.OFF)
            val idx = vals.indexOf(prefs.audioPreset).coerceAtLeast(0)
            AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                .setTitle("Audio preset")
                .setSingleChoiceItems(labels, idx) { d, which ->
                    prefs.audioPreset = vals[which]
                    audioController.applyPreset(vals[which])
                    d.dismiss()
                    renderActiveSection()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        addDivider(aCard)
        val volPct = audioController.getVolumePercent()
        addStepperRow(
            aCard,
            "TV media volume",
            "Adjust system media stream level directly",
            "$volPct%",
            onMinus = {
                audioController.adjustVolumePercent(-10)
                renderActiveSection()
            },
            onPlus = {
                audioController.adjustVolumePercent(10)
                renderActiveSection()
            }
        )
        addDivider(aCard)
        val halStatus = audioController.applyPreset(prefs.audioPreset)
        addInfoRow(
            aCard,
            "Hardware DSP status",
            halStatus.message
        )
        detailContainer.addView(aCard)
    }

    // ─── 5. Remote & Cursor ───────────────────────────────────────────────────────

    private fun renderRemote() {
        addSectionLabel("POINTER BEHAVIOR")
        val card = createCard()
        addSwitchRow(
            card,
            "Enable remote cursor by default",
            "Start pages ready for silky D-pad gliding and edge scrolling",
            prefs.cursorEnabledByDefault
        ) { prefs.cursorEnabledByDefault = it }
        addDivider(card)
        addDropdownRow(
            card,
            "Cursor glide speed",
            "Tune pointer velocity for precision or fast cross-screen travel",
            prefs.cursorSpeed.label
        ) {
            val vals = CursorSpeed.values()
            val labels = vals.map { it.label }.toTypedArray()
            val idx = vals.indexOf(prefs.cursorSpeed).coerceAtLeast(1)
            AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                .setTitle("Cursor glide speed")
                .setSingleChoiceItems(labels, idx) { d, which ->
                    prefs.cursorSpeed = vals[which]
                    d.dismiss()
                    renderActiveSection()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        detailContainer.addView(card)

        addSectionLabel("SHORTCUTS")
        val legend = createCard()
        addInfoRow(legend, "MENU key", "Toggle between remote cursor gliding and top toolbar focus")
        addDivider(legend)
        addInfoRow(legend, "D-pad hold at screen edges", "Proportional smooth scrolling with inertia tail")
        addDivider(legend)
        addInfoRow(legend, "CH+ / CH−  or  PAGE UP / DOWN", "Smooth full-screen page jump while reading")
        addDivider(legend)
        addInfoRow(legend, "BACK key", "Navigate back, exit fullscreen video, or return Home")
        detailContainer.addView(legend)
    }

    // ─── 6. History & Data ────────────────────────────────────────────────────────

    private fun renderHistoryAndData() {
        addSectionLabel("RAM & MEMORY HEALTH")
        val ramCard = createCard()
        val (freeMb, totalMb) = getRamStats()
        val usedPct = if (totalMb > 0) (((totalMb - freeMb) * 100L) / totalMb).toInt().coerceIn(0, 100) else 0
        addMeterRow(
            ramCard,
            "System RAM",
            "$freeMb MB free of $totalMb MB total" + if (totalMb in 1..1536) "  ·  1 GB TV Profile" else "",
            usedPct,
            actionLabel = "Boost RAM"
        ) {
            val beforeFree = getRamStats().first
            com.kyros.browser.nuvio.NuvioImageLoader.trimMemory()
            KyrosCacheManager.trimDiskCacheIfNeeded(this, CachePolicy.MINIMAL)
            WebStorage.getInstance().deleteAllData()
            System.gc()
            val afterFree = getRamStats().first
            val delta = (afterFree - beforeFree).coerceAtLeast(0L)
            Toast.makeText(
                this,
                if (delta > 0) "Memory boosted (+${delta} MB free)" else "Memory trimmed cleanly ($afterFree MB free)",
                Toast.LENGTH_SHORT
            ).show()
            renderActiveSection()
        }
        addDivider(ramCard)
        val rt = Runtime.getRuntime()
        val usedHeapMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
        val maxHeapMb = (rt.maxMemory() / (1024L * 1024L)).coerceAtLeast(1L)
        val heapPct = ((usedHeapMb * 100L) / maxHeapMb).toInt().coerceIn(0, 100)
        addMeterRow(
            ramCard,
            "Kyros App Heap",
            "$usedHeapMb MB active of $maxHeapMb MB VM limit",
            heapPct,
            actionLabel = "Trim Heap"
        ) {
            com.kyros.browser.nuvio.NuvioImageLoader.trimMemory()
            System.gc()
            Toast.makeText(this, "App heap trimmed", Toast.LENGTH_SHORT).show()
            renderActiveSection()
        }
        addDivider(ramCard)
        addSwitchRow(
            ramCard,
            "Smart RAM Saver (1 GB TV Mode)",
            "Auto-evicts poster & background WebView caches on Home or memory pressure",
            prefs.ramSaverEnabled
        ) { prefs.ramSaverEnabled = it }
        detailContainer.addView(ramCard)

        addSectionLabel("BROWSING DATA & DOWNLOADS")
        val dataCard = createCard()
        addNavigationRow(
            dataCard,
            "Open TV Downloads folder",
            "View files downloaded from websites"
        ) {
            try {
                startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS))
            } catch (_: Exception) {
                Toast.makeText(this, "System Downloads viewer unavailable", Toast.LENGTH_SHORT).show()
            }
        }
        addDivider(dataCard)
        addNavigationRow(
            dataCard,
            "Clear encrypted search & browsing history",
            "${historyManager.recent(100).size} AES-256-GCM encrypted visit(s) stored locally"
        ) {
            historyManager.clear()
            Toast.makeText(this, "Browsing history cleared", Toast.LENGTH_SHORT).show()
            renderActiveSection()
        }
        addDivider(dataCard)
        addSwitchRow(
            dataCard,
            "Clear browsing data on exit",
            "Wipes cookies, cache, and web storage whenever Kyros closes",
            prefs.clearOnExit
        ) { prefs.clearOnExit = it }
        addDivider(dataCard)
        val cacheSizeLabel = KyrosCacheManager.formatBytes(KyrosCacheManager.totalCacheBytes(this))
        addDropdownRow(
            dataCard,
            "App cache policy",
            "Current cache: $cacheSizeLabel  ·  Auto-trimmed to protect 8 GB devices",
            prefs.cachePolicy.label
        ) {
            val policies = CachePolicy.values()
            val labels = policies.map { "${it.label} (${it.posterDiskCapMb} MB)" }.toTypedArray()
            val idx = policies.indexOf(prefs.cachePolicy).coerceAtLeast(1)
            AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                .setTitle("App Cache Policy")
                .setSingleChoiceItems(labels, idx) { d, which ->
                    prefs.cachePolicy = policies[which]
                    KyrosCacheManager.trimDiskCacheIfNeeded(this, policies[which])
                    d.dismiss()
                    renderActiveSection()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        addDivider(dataCard)
        addNavigationRow(
            dataCard,
            "Clear app cache safely",
            "Frees $cacheSizeLabel of poster & web cache without deleting history or bookmarks"
        ) {
            KyrosCacheManager.clearAllSafeCaches(this)
            com.kyros.browser.nuvio.NuvioImageLoader.trimMemory()
            Toast.makeText(this, "App cache cleared", Toast.LENGTH_SHORT).show()
            renderActiveSection()
        }
        addDivider(dataCard)
        addNavigationRow(
            dataCard,
            "Clear cookies & storage now",
            "Signs out of websites and removes site storage"
        ) {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
            Toast.makeText(this, "Cookies & storage cleared", Toast.LENGTH_SHORT).show()
        }
        detailContainer.addView(dataCard)
    }

    // ─── 7. Cloud Vault ───────────────────────────────────────────────────────────

    private fun renderCloudVault() {
        addSectionLabel("CLOUD STORAGE SYNC (FREE 5–10 GB)")
        val cCard = createCard()
        val configured = cloudVault.isCloudConfigured()
        val lastSyncText = if (prefs.lastCloudSyncMs > 0L) {
            "Last sync: " + SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date(prefs.lastCloudSyncMs))
        } else {
            "Not synced yet"
        }
        addNavigationRow(
            cCard,
            if (configured) "Cloud provider connected" else "Connect free Cloud storage",
            if (configured) "${prefs.webDavUrl}  ·  $lastSyncText" else "Tap to pick Koofr (10 GB free), Yandex (5 GB), Nextcloud, or Custom WebDAV"
        ) { showCloudProviderPicker() }

        addDivider(cCard)
        addSwitchRow(
            cCard,
            "Auto-sync offline pages to Cloud",
            "Automatically uploads saved snapshots and bookmarks when Cloud is connected",
            prefs.autoCloudSync
        ) { prefs.autoCloudSync = it }

        addDivider(cCard)
        addNavigationRow(
            cCard,
            "Sync Vault to Cloud now",
            "Uploads bookmarks and all saved offline pages over HTTPS"
        ) {
            if (!cloudVault.isCloudConfigured()) {
                Toast.makeText(this, "Connect a Cloud provider first", Toast.LENGTH_SHORT).show()
                showCloudProviderPicker()
                return@addNavigationRow
            }
            Toast.makeText(this, "Syncing Vault to Cloud…", Toast.LENGTH_SHORT).show()
            ioExecutor.execute {
                val res = cloudVault.syncAllToWebDav(prefs.loadBookmarks())
                runOnUiThread {
                    Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
                    renderActiveSection()
                }
            }
        }

        addDivider(cCard)
        addNavigationRow(
            cCard,
            "Restore bookmarks from Cloud",
            "Downloads bookmarks-backup.json from your Cloud Vault"
        ) {
            if (!cloudVault.isCloudConfigured()) {
                Toast.makeText(this, "Connect a Cloud provider first", Toast.LENGTH_SHORT).show()
                return@addNavigationRow
            }
            Toast.makeText(this, "Restoring from Cloud…", Toast.LENGTH_SHORT).show()
            ioExecutor.execute {
                val (res, restored) = cloudVault.pullBookmarksFromWebDav()
                runOnUiThread {
                    if (res.success && !restored.isNullOrEmpty()) {
                        prefs.saveBookmarks(restored)
                    }
                    Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
                    renderActiveSection()
                }
            }
        }

        if (configured) {
            addDivider(cCard)
            addNavigationRow(
                cCard,
                "Test Cloud connection",
                "Verifies HTTPS login and folder permissions"
            ) {
                Toast.makeText(this, "Testing Cloud connection…", Toast.LENGTH_SHORT).show()
                ioExecutor.execute {
                    val res = cloudVault.testWebDavConnection()
                    runOnUiThread {
                        Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        detailContainer.addView(cCard)

        addSectionLabel("DEVICE VAULT (LOCAL OFFLINE STORAGE)")
        val qCard = createCard()
        val usedBytes = cloudVault.usedBytes()
        val quotaMb = prefs.cloudQuotaMb
        val usedMb = usedBytes / (1024.0 * 1024.0)
        val pct = ((usedMb / quotaMb) * 100.0).toInt().coerceIn(0, 100)
        addMeterRow(
            qCard,
            "Local offline cache cap",
            String.format(Locale.US, "%.1f MB used of %d MB", usedMb, quotaMb),
            pct,
            actionLabel = if (quotaMb >= 1024) "Set 500 MB" else "Set 1 GB"
        ) {
            prefs.cloudQuotaMb = if (quotaMb >= 1024) 512 else 1024
            renderActiveSection()
        }
        addDivider(qCard)
        val files = cloudVault.listLocalFiles()
        addNavigationRow(
            qCard,
            "Browse saved offline pages",
            "${files.size} local file(s) stored in app vault"
        ) { showVaultFilesDialog(files) }
        detailContainer.addView(qCard)
    }

    private fun showCloudProviderPicker() {
        val providers = arrayOf(
            "Koofr  (10 GB Free · Recommended)",
            "Yandex Disk  (5 GB Free)",
            "Nextcloud / OwnCloud  (Self-hosted or Free tier)",
            "Custom HTTPS WebDAV"
        )
        val presetUrls = arrayOf(
            "https://app.koofr.net/dav/Koofr/Kyros",
            "https://webdav.yandex.com/Kyros",
            "https://your-nextcloud-host/remote.php/dav/files/USERNAME/Kyros",
            prefs.webDavUrl.ifBlank { "https://" }
        )
        val hints = arrayOf(
            "In Koofr: Account Settings → Password → App Passwords → Generate.",
            "In Yandex ID: Security → App passwords → WebDAV.",
            "Use your Nextcloud app password and full WebDAV folder URL.",
            "Enter any HTTPS WebDAV endpoint URL and credentials."
        )
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Choose Cloud Provider")
            .setItems(providers) { _, which ->
                showWebDavDialog(presetUrl = presetUrls[which], guideNote = hints[which])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ─── 8. About Kyros ───────────────────────────────────────────────────────────

    private fun renderAbout() {
        val banner = ImageView(this).apply {
            setImageResource(R.drawable.kyros_wordmark_banner)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = ContextCompat.getDrawable(this@SettingsActivity, R.drawable.bg_shields_card)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(168)
            ).apply { bottomMargin = dp(18) }
        }
        detailContainer.addView(banner)

        val card = createCard()
        addInfoRow(card, "Version", "Kyros Browser v1.6.0  ·  Permanent in-place update signing")
        addDivider(card)
        addNavigationRow(
            card,
            "Check for updates",
            "Downloads & installs the latest signed Kyros release in-place"
        ) { checkForAppUpdateManual() }
        addDivider(card)
        addInfoRow(card, "Lifetime blocked", "${prefs.totalBlocked} ads & trackers stopped on this TV")
        addDivider(card)
        addInfoRow(
            card,
            "Open-source privacy & security",
            "GitHub contains only app source code — zero user data ever leaves your TV. Search history, WebDAV credentials, and Debrid tokens are AES-256-GCM encrypted locally via Android Keystore with HTTPS-only networking and allowBackup=false."
        )
        addDivider(card)
        addInfoRow(card, "License", "MIT License — free forever, zero ads, zero telemetry")
        detailContainer.addView(card)
    }

    private fun checkForAppUpdateManual() {
        Toast.makeText(this, "Checking for Kyros updates…", Toast.LENGTH_SHORT).show()
        ioExecutor.execute {
            val latest = AppUpdater.fetchLatestRelease()
            val current = packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.0"
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (latest == null) {
                    Toast.makeText(this, "Could not reach GitHub Releases", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                if (!AppUpdater.isNewerVersion(latest.versionName, current)) {
                    Toast.makeText(this, "You are on the latest version (v$current)", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                    .setTitle("Update Available: ${latest.tagName}")
                    .setMessage("A newer signed version of Kyros Browser is ready (current: v$current). Install now in-place without losing your data?")
                    .setPositiveButton("Update Now") { _, _ ->
                        if (!AppUpdater.checkCanInstallPackages(this)) return@setPositiveButton
                        Toast.makeText(this, "Downloading ${latest.tagName}…", Toast.LENGTH_SHORT).show()
                        ioExecutor.execute {
                            val res = AppUpdater.downloadApk(this, latest) {}
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                res.onSuccess { file ->
                                    AppUpdater.launchInstaller(this, file)
                                }.onFailure { err ->
                                    Toast.makeText(this, "Update failed: ${err.message}", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                    .setNegativeButton("Later", null)
                    .show()
            }
        }
    }

    // ─── Dialog Helpers ───────────────────────────────────────────────────────────

    private fun showElementBlockerDialog() {
        val current = prefs.customElementSelectors.sorted().toMutableList()
        val input = EditText(this).apply {
            hint = "CSS selector (e.g. .sticky-promo)"
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(context, R.color.text_muted))
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
            addView(input)
            if (current.isNotEmpty()) {
                val tv = TextView(context).apply {
                    text = "Active:\n" + current.joinToString("\n") { "• $it" }
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    textSize = 12f
                    setPadding(0, dp(10), 0, 0)
                }
                addView(tv)
            }
        }
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Manage blocked elements")
            .setView(box)
            .setPositiveButton("Add Rule") { _, _ ->
                val sel = input.text.toString().trim()
                if (sel.isNotEmpty()) {
                    if (ShieldEngine.isSafeCssSelector(sel)) {
                        prefs.customElementSelectors = prefs.customElementSelectors + sel
                        Toast.makeText(this, "Added selector rule", Toast.LENGTH_SHORT).show()
                        renderActiveSection()
                    } else {
                        Toast.makeText(this, "Unsafe or invalid CSS selector", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNeutralButton("Clear All") { _, _ ->
                prefs.customElementSelectors = emptySet()
                Toast.makeText(this, "Element rules cleared", Toast.LENGTH_SHORT).show()
                renderActiveSection()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showCustomRulesDialog() {
        val input = EditText(this).apply {
            setText(prefs.customFilterRulesText)
            hint = "||ads.example.com^\nbad-tracker.net"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 5
            maxLines = 10
            gravity = Gravity.TOP or Gravity.START
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(context, R.color.text_muted))
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Custom domain rules")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                prefs.customFilterRulesText = input.text.toString()
                Toast.makeText(this, "Saved custom rules (reloaded on return)", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showReportBrokenSiteDialog() {
        val contact = EditText(this).apply {
            hint = "Optional contact email (only saved if enabled)"
            setText(if (prefs.storeBrokenReportContact) prefs.brokenReportContact else "")
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(context, R.color.text_muted))
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        val note = EditText(this).apply {
            hint = "What broke? (e.g. player blank, button stuck)"
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(context, R.color.text_muted))
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(4))
            addView(contact)
            addView(note)
        }
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Report broken site")
            .setMessage("Saved locally only — Kyros sends zero automatic telemetry.")
            .setView(box)
            .setPositiveButton("Save Note") { _, _ ->
                val c = contact.text.toString().trim()
                if (prefs.storeBrokenReportContact && c.isNotEmpty()) {
                    prefs.brokenReportContact = c
                }
                Toast.makeText(
                    this,
                    "Report saved locally for ${currentHost.ifBlank { "current site" }}",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showVaultFilesDialog(files: List<VaultFile>) {
        if (files.isEmpty()) {
            Toast.makeText(this, "No offline files saved yet", Toast.LENGTH_SHORT).show()
            return
        }
        val names = files.map { f ->
            val kb = (f.sizeBytes / 1024L).coerceAtLeast(1L)
            "${f.name}  ($kb KB)"
        }.toTypedArray()
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Saved Vault Files")
            .setItems(names) { _, which ->
                val target = files[which]
                AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                    .setTitle(target.name)
                    .setMessage("Size: ${(target.sizeBytes / 1024L).coerceAtLeast(1L)} KB\nStored privately inside Kyros Vault.")
                    .setPositiveButton("Delete") { _, _ ->
                        // Canonical path check so nothing outside vault root is ever touched
                        val vaultDir = File(filesDir, "cloud_vault").canonicalFile
                        val cand = target.file.canonicalFile
                        if (cand.path.startsWith(vaultDir.path + File.separator) && cand.delete()) {
                            Toast.makeText(this, "Removed from vault", Toast.LENGTH_SHORT).show()
                            renderActiveSection()
                        }
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showWebDavDialog(
        presetUrl: String = prefs.webDavUrl,
        guideNote: String = "Only HTTPS URLs are permitted. Credentials are encrypted via Android Keystore AES-256-GCM."
    ) {
        val urlInput = EditText(this).apply {
            hint = "https://app.koofr.net/dav/Koofr/Kyros"
            setText(presetUrl.ifBlank { prefs.webDavUrl })
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(context, R.color.text_muted))
        }
        val userInput = EditText(this).apply {
            hint = "Email / Username"
            setText(prefs.webDavUser)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(context, R.color.text_muted))
        }
        val passInput = EditText(this).apply {
            hint = "App password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.webDavPassword)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(context, R.color.text_muted))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(4))
            addView(urlInput)
            addView(userInput)
            addView(passInput)
        }
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Cloud Sync Credentials")
            .setMessage(guideNote)
            .setView(box)
            .setPositiveButton("Save & Test") { _, _ ->
                val raw = urlInput.text.toString().trim()
                if (raw.isNotEmpty() && !raw.startsWith("https://", ignoreCase = true)) {
                    Toast.makeText(this, "Only https:// URLs are allowed", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                prefs.webDavUrl = raw
                prefs.webDavUser = userInput.text.toString()
                prefs.webDavPassword = passInput.text.toString()
                renderActiveSection()
                if (cloudVault.isCloudConfigured()) {
                    ioExecutor.execute {
                        val res = cloudVault.testWebDavConnection()
                        runOnUiThread {
                            Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            .setNeutralButton("Disconnect") { _, _ ->
                prefs.webDavUrl = ""
                prefs.webDavUser = ""
                prefs.webDavPassword = ""
                renderActiveSection()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateFilterListsNow() {
        Toast.makeText(this, "Downloading latest OISD Small list…", Toast.LENGTH_SHORT).show()
        ioExecutor.execute {
            val result = cloudVault.downloadBlocklistUpdate(prefs.customBlocklistUrl)
            runOnUiThread {
                if (result.success) {
                    prefs.lastBlocklistSyncMs = System.currentTimeMillis()
                    Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, "Update failed: ${result.message}", Toast.LENGTH_LONG).show()
                }
                renderActiveSection()
            }
        }
    }

    // ─── Clean Obsidian & Ice UI Builders ─────────────────────────────────────────

    private fun addSectionLabel(text: String) {
        val tv = TextView(this).apply {
            this.text = text
            setTextColor(ContextCompat.getColor(context, R.color.text_muted))
            textSize = 10.5f
            letterSpacing = 0.14f
            typeface = fontSemiBold
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = if (detailContainer.childCount == 0) 0 else dp(22)
                bottomMargin = dp(10)
                leftMargin = dp(4)
            }
        }
        detailContainer.addView(tv)
    }

    private fun createCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = ContextCompat.getDrawable(this@SettingsActivity, R.drawable.bg_shields_card)
        setPadding(dp(8), dp(6), dp(8), dp(6))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun addDivider(card: LinearLayout) {
        val div = View(this).apply {
            background = ContextCompat.getDrawable(this@SettingsActivity, R.drawable.bg_divider_hairline)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1)
            ).apply {
                leftMargin = dp(14)
                rightMargin = dp(14)
            }
        }
        card.addView(div)
    }

    private fun createRowBase(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = ContextCompat.getDrawable(this@SettingsActivity, R.drawable.bg_shields_row)
        isFocusable = true
        isClickable = true
        minimumHeight = dp(64)
        setPadding(dp(16), dp(12), dp(16), dp(12))
    }

    private fun createTitleStack(title: String, subtitle: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(16)
        }
        addView(TextView(context).apply {
            text = title
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            textSize = 14f
            typeface = fontMedium
        })
        if (subtitle.isNotBlank()) {
            addView(TextView(context).apply {
                text = subtitle
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                textSize = 12f
                typeface = fontRegular
                setPadding(0, dp(2), 0, 0)
            })
        }
    }

    private fun addSwitchRow(
        card: LinearLayout,
        title: String,
        subtitle: String,
        initial: Boolean,
        onToggle: (Boolean) -> Unit
    ) {
        val row = createRowBase()
        val sw = SwitchMaterial(this).apply {
            isChecked = initial
            isFocusable = false
            isClickable = false
            thumbTintList = ContextCompat.getColorStateList(context, R.color.switch_thumb_selector)
            trackTintList = ContextCompat.getColorStateList(context, R.color.switch_track_selector)
        }
        row.addView(createTitleStack(title, subtitle))
        row.addView(sw)
        row.setOnClickListener {
            val next = !sw.isChecked
            sw.isChecked = next
            onToggle(next)
        }
        card.addView(row)
    }

    private fun addDropdownRow(
        card: LinearLayout,
        title: String,
        subtitle: String,
        valueText: String,
        onClick: () -> Unit
    ) {
        val row = createRowBase()
        row.addView(createTitleStack(title, subtitle))
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.bg_dropdown_pill)
            setPadding(dp(14), dp(8), dp(10), dp(8))
            addView(TextView(context).apply {
                text = valueText
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                textSize = 12.5f
                typeface = fontMedium
            })
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_chevron_down)
                setColorFilter(ContextCompat.getColor(context, R.color.text_secondary))
                layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { leftMargin = dp(6) }
            })
        }
        row.addView(pill)
        row.setOnClickListener { onClick() }
        card.addView(row)
    }

    private fun addNavigationRow(
        card: LinearLayout,
        title: String,
        subtitle: String,
        onClick: () -> Unit
    ) {
        val row = createRowBase()
        row.addView(createTitleStack(title, subtitle))
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_right)
            setColorFilter(ContextCompat.getColor(context, R.color.text_muted))
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        })
        row.setOnClickListener { onClick() }
        card.addView(row)
    }

    private fun addInfoRow(card: LinearLayout, title: String, subtitle: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(TextView(context).apply {
                text = title
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                textSize = 13.5f
                typeface = fontMedium
            })
            addView(TextView(context).apply {
                text = subtitle
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                textSize = 12f
                typeface = fontRegular
                setPadding(0, dp(3), 0, 0)
            })
        }
        card.addView(row)
    }

    private fun addStepperRow(
        card: LinearLayout,
        title: String,
        subtitle: String,
        valueText: String,
        onMinus: () -> Unit,
        onPlus: () -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(66)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        row.addView(createTitleStack(title, subtitle))

        val minusBtn = TextView(this).apply {
            text = "−"
            gravity = Gravity.CENTER
            textSize = 18f
            typeface = fontSemiBold
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            background = ContextCompat.getDrawable(context, R.drawable.bg_glass_button)
            isFocusable = true
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(36))
            setOnClickListener { onMinus() }
        }
        val valTv = TextView(this).apply {
            text = valueText
            gravity = Gravity.CENTER
            textSize = 13f
            typeface = fontSemiBold
            setTextColor(ContextCompat.getColor(context, R.color.accent_ice))
            layoutParams = LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val plusBtn = TextView(this).apply {
            text = "+"
            gravity = Gravity.CENTER
            textSize = 18f
            typeface = fontSemiBold
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            background = ContextCompat.getDrawable(context, R.drawable.bg_glass_button)
            isFocusable = true
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(36))
            setOnClickListener { onPlus() }
        }
        row.addView(minusBtn)
        row.addView(valTv)
        row.addView(plusBtn)
        card.addView(row)
    }

    private fun addMeterRow(
        card: LinearLayout,
        title: String,
        subtitle: String,
        percent: Int,
        actionLabel: String,
        onAction: () -> Unit
    ) {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(createTitleStack(title, subtitle))
            addView(TextView(context).apply {
                text = actionLabel
                textSize = 12f
                typeface = fontSemiBold
                setTextColor(ContextCompat.getColor(context, R.color.text_on_accent))
                background = ContextCompat.getDrawable(context, R.drawable.bg_accent_button)
                isFocusable = true
                isClickable = true
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(9), dp(16), dp(9))
                setOnClickListener { onAction() }
            })
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = percent
            progressDrawable = ContextCompat.getDrawable(context, R.drawable.progress_ice)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(6)
            ).apply { topMargin = dp(14) }
        }
        wrap.addView(top)
        wrap.addView(bar)
        card.addView(wrap)
    }

    private fun getRamStats(): Pair<Long, Long> {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return (mi.availMem / (1024L * 1024L)) to (mi.totalMem / (1024L * 1024L))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
