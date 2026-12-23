package com.kyros.browser

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SoundEffectConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLEncoder
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: PreferencesStore
    private lateinit var shieldEngine: ShieldEngine
    private lateinit var tabManager: TabManager
    private lateinit var vaultManager: CloudVaultManager
    private lateinit var historyManager: HistoryManager
    private lateinit var audioBooster: AudioBoostController

    private lateinit var rootContainer: FrameLayout
    private lateinit var webViewContainer: FrameLayout
    private lateinit var homeDashboard: ScrollView
    private lateinit var fullscreenVideoContainer: FrameLayout
    private lateinit var nightDimmerOverlay: View
    private lateinit var cursorOverlay: CursorOverlayView
    private lateinit var urlBar: EditText
    private lateinit var homeSearchBar: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var btnAudio: TextView
    private lateinit var btnShields: TextView
    private lateinit var btnCursor: TextView
    private lateinit var btnTabs: TextView
    private lateinit var speedDialGrid: GridLayout
    private lateinit var recentSection: LinearLayout
    private lateinit var recentRow: LinearLayout
    private lateinit var tvGreeting: TextView
    private lateinit var tvStatBlocked: TextView
    private lateinit var tvStatBandwidth: TextView
    private lateinit var tvStatRam: TextView
    private lateinit var tvStatVault: TextView
    private lateinit var tvEngineStatus: TextView

    private var webView: WebView? = null
    private var customVideoView: View? = null
    private var customVideoCallback: WebChromeClient.CustomViewCallback? = null
    private var phoneBridge: PhoneBridgeServer? = null

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val focusInterpolator = android.view.animation.OvershootInterpolator(1.2f)
    private var currentPageUrl: String = TabSnapshot.HOME_URL
    private var lastBadgeUpdateMs: Long = 0L
    private var lastBackPressMs: Long = 0L
    private var bookmarks: MutableList<Bookmark> = mutableListOf()
    private var cleanMobileUa: String = ""
    private var lastAudioStatusText: String = ""

    private val emptyResponseBytes = ByteArray(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = PreferencesStore(this)
        shieldEngine = ShieldEngine()
        syncShieldSettingsFromPrefs()
        shieldEngine.setInitialTotalBlocked(prefs.totalBlocked)
        tabManager = TabManager(this)
        vaultManager = CloudVaultManager(this, prefs)
        historyManager = HistoryManager(this)
        audioBooster = AudioBoostController(this)
        bookmarks = prefs.loadBookmarks()

        bindViews()
        setupToolbarAndDockListeners()
        setupCursor()
        applyAudioPreset(prefs.audioPreset, showToast = false)
        applyNightDimmer(prefs.nightDimmerEnabled, showToast = false)
        updateGreeting()
        renderSpeedDial()
        renderRecentStrip()
        refreshDashboardStats()

        // Load curated + bundled 91K+ hosts immediately offline, then auto-sync OISD Small every 24h
        ioExecutor.execute {
            assets.open("shield_domains.txt").use { shieldEngine.loadDomainsFromStream(it) }
            try {
                assets.open("bundled_hosts.txt").use { shieldEngine.loadDomainsFromStream(it) }
            } catch (_: Exception) {
            }
            val extraFile = File(filesDir, "custom_shield_domains.txt")
            if (extraFile.exists()) {
                extraFile.inputStream().use { shieldEngine.loadDomainsFromStream(it) }
            }
            mainHandler.post {
                val total = shieldEngine.domainCount()
                tvEngineStatus.text =
                    "Kyros Shield: ${shieldEngine.shieldLevel.label} • $total rules active • MENU: Cursor/Toolbar"
            }
            if (vaultManager.isBlocklistStale() && prefs.customBlocklistUrl.startsWith("https://", true)) {
                val sync = vaultManager.downloadBlocklistUpdate(prefs.customBlocklistUrl)
                if (sync.success && extraFile.exists()) {
                    extraFile.inputStream().use { shieldEngine.loadDomainsFromStream(it) }
                    val updatedTotal = shieldEngine.domainCount()
                    mainHandler.post {
                        tvEngineStatus.text =
                            "Kyros Shield: ${shieldEngine.shieldLevel.label} • $updatedTotal live rules • MENU: Cursor/Toolbar"
                    }
                }
            }
        }

        val intentUrl = intent?.dataString
        if (!intentUrl.isNullOrBlank() && shieldEngine.isAllowedNavigationScheme(intentUrl)) {
            tabManager.newTab(intentUrl)
            openUrlInActiveTab(intentUrl)
        } else {
            showActiveTab()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val url = intent.dataString
        if (!url.isNullOrBlank() && shieldEngine.isAllowedNavigationScheme(url)) {
            tabManager.newTab(url)
            openUrlInActiveTab(url)
        }
    }

    private fun bindViews() {
        rootContainer = findViewById(R.id.rootContainer)
        webViewContainer = findViewById(R.id.webViewContainer)
        homeDashboard = findViewById(R.id.homeDashboard)
        fullscreenVideoContainer = findViewById(R.id.fullscreenVideoContainer)
        nightDimmerOverlay = findViewById(R.id.nightDimmerOverlay)
        cursorOverlay = findViewById(R.id.cursorOverlay)
        urlBar = findViewById(R.id.urlBar)
        homeSearchBar = findViewById(R.id.homeSearchBar)
        progressBar = findViewById(R.id.progressBar)
        btnAudio = findViewById(R.id.btnAudio)
        btnShields = findViewById(R.id.btnShields)
        btnCursor = findViewById(R.id.btnCursor)
        btnTabs = findViewById(R.id.btnTabs)
        speedDialGrid = findViewById(R.id.speedDialGrid)
        recentSection = findViewById(R.id.recentSection)
        recentRow = findViewById(R.id.recentRow)
        tvGreeting = findViewById(R.id.tvGreeting)
        tvStatBlocked = findViewById(R.id.tvStatBlocked)
        tvStatBandwidth = findViewById(R.id.tvStatBandwidth)
        tvStatRam = findViewById(R.id.tvStatRam)
        tvStatVault = findViewById(R.id.tvStatVault)
        tvEngineStatus = findViewById(R.id.tvEngineStatus)
    }

    private fun setupToolbarAndDockListeners() {
        val back = findViewById<View>(R.id.btnBack)
        val fwd = findViewById<View>(R.id.btnForward)
        val home = findViewById<View>(R.id.btnHome)
        val qr = findViewById<View>(R.id.btnQr)
        val vault = findViewById<View>(R.id.btnVault)
        val settings = findViewById<View>(R.id.btnSettings)
        val addBm = findViewById<View>(R.id.btnAddBookmark)
        val heroGo = findViewById<View>(R.id.btnHeroGo)

        val dockBoost = findViewById<View>(R.id.dockBoostRam)
        val dockHistory = findViewById<View>(R.id.dockHistory)
        val dockAudio = findViewById<View>(R.id.dockAudio)
        val dockDimmer = findViewById<View>(R.id.dockDimmer)
        val dockPrivate = findViewById<View>(R.id.dockPrivate)
        val dockQr = findViewById<View>(R.id.dockQr)
        val dockVault = findViewById<View>(R.id.dockVault)
        val cardRam = findViewById<View>(R.id.cardRamSummary)
        val cardVault = findViewById<View>(R.id.cardVaultSummary)

        listOf(
            back, fwd, home, btnAudio, btnShields, btnCursor, btnTabs, qr, vault, settings,
            addBm, heroGo, dockBoost, dockHistory, dockAudio, dockDimmer, dockPrivate,
            dockQr, dockVault, cardRam, cardVault
        ).forEach { attachGlassFocusMotion(it) }

        back.setOnClickListener { clickFx(it); navigateBack() }
        fwd.setOnClickListener {
            clickFx(it)
            if (webView?.canGoForward() == true) webView?.goForward()
        }
        home.setOnClickListener {
            clickFx(it)
            tabManager.updateActive(url = TabSnapshot.HOME_URL, title = "New Tab", scrollY = 0)
            showDashboard()
        }

        val submitSearch: (EditText) -> Unit = { input ->
            val text = input.text.toString().trim()
            if (text.isNotEmpty()) {
                hideKeyboard(input)
                openInput(text)
            }
        }
        urlBar.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                submitSearch(v as EditText)
                true
            } else false
        }
        homeSearchBar.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                submitSearch(v as EditText)
                true
            } else false
        }
        heroGo.setOnClickListener { clickFx(it); submitSearch(homeSearchBar) }

        btnAudio.setOnClickListener { clickFx(it); showAudioControlDialog() }
        dockAudio.setOnClickListener { clickFx(it); showAudioControlDialog() }
        btnShields.setOnClickListener { clickFx(it); showShieldsDialog() }
        btnCursor.setOnClickListener { clickFx(it); toggleCursorMode() }
        btnTabs.setOnClickListener { clickFx(it); showTabsDialog() }
        qr.setOnClickListener { clickFx(it); showQrBridgeDialog() }
        dockQr.setOnClickListener { clickFx(it); showQrBridgeDialog() }
        vault.setOnClickListener { clickFx(it); showCloudVaultDialog() }
        dockVault.setOnClickListener { clickFx(it); showCloudVaultDialog() }
        cardVault.setOnClickListener { clickFx(it); showCloudVaultDialog() }
        settings.setOnClickListener { clickFx(it); showSettingsDialog() }
        addBm.setOnClickListener { clickFx(it); showAddBookmarkDialog() }

        dockBoost.setOnClickListener { clickFx(it); boostRamNow() }
        cardRam.setOnClickListener { clickFx(it); boostRamNow() }
        dockHistory.setOnClickListener { clickFx(it); showHistoryDialog() }
        dockDimmer.setOnClickListener {
            clickFx(it)
            applyNightDimmer(!prefs.nightDimmerEnabled, showToast = true)
        }
        dockPrivate.setOnClickListener {
            clickFx(it)
            tabManager.newTab(TabSnapshot.HOME_URL, isPrivate = true)
            showDashboard()
            Toast.makeText(this, "◈ Private Tab — history will not be saved", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateGreeting() {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val hello = when (hour) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            in 17..21 -> "Good evening"
            else -> "Late night mode"
        }
        val engineName = SearchEngines.byId(prefs.searchEngineId).label
        tvGreeting.text = "$hello • Search powered by $engineName"
        homeSearchBar.hint = "Search $engineName or enter any address…"
    }

    private fun getMemorySnapshotMb(): Pair<Long, Long> {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0L to 0L
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val availMb = info.availMem / (1024L * 1024L)
        val totalMb = info.totalMem / (1024L * 1024L)
        return availMb to totalMb
    }

    private fun boostRamNow() {
        val (beforeMb, totalMb) = getMemorySnapshotMb()
        if (webViewContainer.visibility != View.VISIBLE) {
            webView?.clearCache(true)
            destroyWebView()
        } else {
            webView?.clearCache(false)
        }
        cacheDir.deleteRecursively()
        cacheDir.mkdirs()
        System.gc()
        mainHandler.postDelayed({
            val (afterMb, _) = getMemorySnapshotMb()
            refreshDashboardStats()
            val delta = afterMb - beforeMb
            val deltaText = if (delta > 0) " (+${delta} MB freed)" else ""
            Toast.makeText(
                this,
                "⚡ RAM Boosted: $afterMb / $totalMb MB free$deltaText",
                Toast.LENGTH_SHORT
            ).show()
        }, 250L)
    }

    private fun applyNightDimmer(enabled: Boolean, showToast: Boolean) {
        prefs.nightDimmerEnabled = enabled
        nightDimmerOverlay.visibility = if (enabled) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.dockDimmer).text = if (enabled) "☀ Dim ON" else "☾ Night Tint"
        if (showToast) {
            Toast.makeText(
                this,
                if (enabled) "Night Tint ON (easier on eyes)" else "Night Tint OFF",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun attachGlassFocusMotion(view: View, focusScale: Float = 1.055f) {
        view.setOnFocusChangeListener { v, hasFocus ->
            val target = if (hasFocus) focusScale else 1.0f
            val liftZ = if (hasFocus) dp(6).toFloat() else 0f
            v.animate()
                .scaleX(target)
                .scaleY(target)
                .translationZ(liftZ)
                .setDuration(165L)
                .setInterpolator(focusInterpolator)
                .start()
        }
    }

    private fun clickFx(view: View) {
        view.playSoundEffect(SoundEffectConstants.CLICK)
    }

    private fun applyAudioPreset(preset: AudioPreset, showToast: Boolean = true) {
        prefs.audioPreset = preset
        val status = audioBooster.applyPreset(preset)
        lastAudioStatusText = status.message
        btnAudio.text = preset.badge
        btnAudio.setTextColor(
            if (preset == AudioPreset.OFF) getColor(R.color.text_secondary) else getColor(R.color.kyros_cyan)
        )
        if (showToast) {
            Toast.makeText(this, status.message, Toast.LENGTH_LONG).show()
        }
    }

    private fun showAudioControlDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(16), dp(22), dp(10))
        }
        val statusTv = TextView(this).apply {
            text = lastAudioStatusText.ifEmpty {
                "TV Volume: ${audioBooster.getVolumePercent()}% • Preset: ${prefs.audioPreset.label}"
            }
            setTextColor(getColor(R.color.kyros_cyan))
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
        }
        val volRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12); bottomMargin = dp(12) }
        }
        val volLabel = TextView(this).apply {
            text = "TV Vol: ${audioBooster.getVolumePercent()}%"
            setTextColor(getColor(R.color.text_primary))
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val volDown = Button(this).apply {
            text = "Vol −"
            setOnClickListener {
                val p = audioBooster.adjustVolumePercent(-10)
                volLabel.text = "TV Vol: $p%"
            }
        }
        val volUp = Button(this).apply {
            text = "Vol +"
            setOnClickListener {
                val p = audioBooster.adjustVolumePercent(+10)
                volLabel.text = "TV Vol: $p%"
            }
        }
        volRow.addView(volLabel)
        volRow.addView(volDown)
        volRow.addView(volUp)
        layout.addView(statusTv)
        layout.addView(volRow)

        val presets = AudioPreset.values()
        val labels = presets.map { it.label }.toTypedArray()

        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("♪ Audio Boost & TV Volume")
            .setView(layout)
            .setSingleChoiceItems(labels, presets.indexOf(prefs.audioPreset)) { _, idx ->
                applyAudioPreset(presets[idx], showToast = true)
                statusTv.text = lastAudioStatusText
                volLabel.text = "TV Vol: ${audioBooster.getVolumePercent()}%"
            }
            .setNegativeButton("Done", null)
            .show()
    }

    private fun setupCursor() {
        cursorOverlay.listener = object : CursorOverlayView.Listener {
            override fun onEdgeScroll(dy: Int) {
                if (webViewContainer.visibility == View.VISIBLE) {
                    webView?.scrollBy(0, dy)
                } else {
                    homeDashboard.smoothScrollBy(0, dy)
                }
            }

            override fun onDispatchTouch(event: MotionEvent) {
                val toolbar = findViewById<View>(R.id.toolbar)
                val target: View? = if (toolbar.visibility == View.VISIBLE && event.y < toolbar.bottom) {
                    toolbar
                } else if (webViewContainer.visibility == View.VISIBLE) {
                    webView
                } else {
                    homeDashboard
                }
                if (target != null) {
                    val loc = IntArray(2)
                    target.getLocationOnScreen(loc)
                    val adjusted = MotionEvent.obtain(event)
                    adjusted.offsetLocation(-loc[0].toFloat(), -loc[1].toFloat())
                    target.dispatchTouchEvent(adjusted)
                    adjusted.recycle()
                }
            }

            override fun onDispatchHover(event: MotionEvent) {
                if (webViewContainer.visibility != View.VISIBLE) return
                val wv = webView ?: return
                val loc = IntArray(2)
                wv.getLocationOnScreen(loc)
                val adjusted = MotionEvent.obtain(event)
                adjusted.offsetLocation(-loc[0].toFloat(), -loc[1].toFloat())
                wv.dispatchGenericMotionEvent(adjusted)
                adjusted.recycle()
            }

            override fun onFocusToolbarRequested() {
                cursorOverlay.setCursorMode(false)
                urlBar.requestFocus()
            }

            override fun onCursorModeChanged(active: Boolean) {
                btnCursor.text = if (active) "✛ On" else "✛ Cursor"
                btnCursor.setTextColor(
                    if (active) getColor(R.color.kyros_mint) else getColor(R.color.text_primary)
                )
            }
        }
    }

    private fun toggleCursorMode() {
        val next = !cursorOverlay.cursorActive
        cursorOverlay.setCursorMode(next)
        Toast.makeText(
            this,
            if (next) "Cursor mode ON (MENU or tap ✛ On for toolbar)" else "Toolbar focus mode",
            Toast.LENGTH_SHORT
        ).show()
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    private fun ensureWebView(): WebView {
        webView?.let { return it }

        val wv = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(getColor(R.color.bg_black))
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            overScrollMode = View.OVER_SCROLL_NEVER
            scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
            isVerticalFadingEdgeEnabled = false
            isFocusable = true
            isFocusableInTouchMode = true

            settings.apply {
                javaScriptEnabled = !prefs.blockScriptsEnabled
                domStorageEnabled = true
                databaseEnabled = false
                offscreenPreRaster = false
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                allowFileAccess = false
                allowContentAccess = false
                allowFileAccessFromFileURLs = false
                allowUniversalAccessFromFileURLs = false
                saveFormData = false
                safeBrowsingEnabled = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                mediaPlaybackRequiresUserGesture = false
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = false
                displayZoomControls = false
                textZoom = prefs.pageZoomPercent
                cacheMode = WebSettings.LOAD_DEFAULT
                if (cleanMobileUa.isEmpty()) {
                    cleanMobileUa = ShieldEngine.stripWebViewMarker(userAgentString).ifEmpty { MOBILE_UA }
                }
                userAgentString = if (prefs.desktopUserAgent) DESKTOP_UA else cleanMobileUa
            }

            applyCookiePolicy(this)

            webViewClient = createWebViewClient()
            webChromeClient = createWebChromeClient()
        }

        webViewContainer.removeAllViews()
        webViewContainer.addView(wv)
        webView = wv
        return wv
    }

    private fun applyCookiePolicy(wv: WebView?) {
        val cm = CookieManager.getInstance()
        if (shieldEngine.adblockOnlyMode) {
            cm.setAcceptCookie(true)
            wv?.let { cm.setAcceptThirdPartyCookies(it, true) }
            return
        }
        when (shieldEngine.cookieMode) {
            CookieMode.BLOCK_ALL -> {
                cm.setAcceptCookie(false)
                wv?.let { cm.setAcceptThirdPartyCookies(it, false) }
                cm.removeAllCookies(null)
            }
            CookieMode.BLOCK_THIRD_PARTY -> {
                cm.setAcceptCookie(true)
                wv?.let { cm.setAcceptThirdPartyCookies(it, false) }
            }
            CookieMode.ALLOW_ALL -> {
                cm.setAcceptCookie(true)
                wv?.let { cm.setAcceptThirdPartyCookies(it, true) }
            }
        }
    }

    private fun createWebViewClient(): WebViewClient = object : WebViewClient() {

        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?
        ): WebResourceResponse? {
            val reqUrl = request?.url?.toString() ?: return null
            val isSubFrame = request.isForMainFrame.not()
            if (shieldEngine.shouldBlockRequest(reqUrl, currentPageUrl, isSubFrame)) {
                throttledBadgeRefresh()
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(emptyResponseBytes))
            }
            return null
        }

        override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?
        ): Boolean {
            val rawUrl = request?.url?.toString() ?: return false
            if (!shieldEngine.isAllowedNavigationScheme(rawUrl)) {
                return true
            }
            if (shieldEngine.shouldBlockNavigation(rawUrl, currentPageUrl, request.isRedirect)) {
                throttledBadgeRefresh()
                Toast.makeText(this@MainActivity, "🛡 Blocked ad redirect", Toast.LENGTH_SHORT).show()
                return true
            }
            val clean = shieldEngine.sanitizeNavigationUrl(rawUrl)
            if (clean != rawUrl) {
                view?.loadUrl(clean)
                return true
            }
            return false
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?
        ) {
            if (request?.isForMainFrame != true) return
            val failedUrl = request.url?.toString() ?: currentPageUrl
            val host = PhoneBridgeServer.escapeHtml(ShieldEngine.extractHost(failedUrl) ?: failedUrl)
            val reason = PhoneBridgeServer.escapeHtml(error?.description?.toString() ?: "Connection failed")
            val safeRetry = PhoneBridgeServer.escapeHtml(failedUrl)
            val html = """
                <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
                <style>
                  body{background:#040407;color:#F8FAFC;font-family:sans-serif;padding:42px 24px;text-align:center}
                  .box{max-width:560px;margin:0 auto;background:rgba(255,255,255,0.06);border:1px solid rgba(255,255,255,0.18);border-radius:20px;padding:28px}
                  h2{color:#FF2A6D;margin:0 0 8px}p{color:#9AA5BA;line-height:1.5;font-size:15px}
                  .code{background:rgba(0,0,0,0.45);color:#00F0FF;padding:10px 14px;border-radius:10px;font-family:monospace;font-size:13px;margin:14px 0}
                  a{display:inline-block;margin-top:12px;padding:12px 26px;border-radius:12px;background:linear-gradient(90deg,#00F0FF,#8B5CF6);color:#040407;text-decoration:none;font-weight:bold}
                </style></head><body><div class="box">
                  <h2>Can't load $host</h2>
                  <div class="code">$reason</div>
                  <p>Possible causes: ISP/DNS block, site down or changed domain, or strict firewall.<br>Check the same link on your phone over the same Wi-Fi.</p>
                  <a href="$safeRetry">Retry</a>
                </div></body></html>
            """.trimIndent()
            view?.loadDataWithBaseURL(null, html, "text/html", "UTF-8", failedUrl)
            progressBar.visibility = View.GONE
        }

        override fun onReceivedSslError(
            view: WebView?,
            handler: SslErrorHandler?,
            error: SslError?
        ) {
            handler?.cancel()
            val host = ShieldEngine.extractHost(error?.url) ?: "this site"
            Toast.makeText(
                this@MainActivity,
                "Blocked insecure SSL certificate on $host",
                Toast.LENGTH_LONG
            ).show()
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
            super.onPageStarted(view, url, favicon)
            currentPageUrl = url ?: TabSnapshot.HOME_URL
            shieldEngine.resetPageCounter()
            urlBar.setText(currentPageUrl)
            progressBar.visibility = View.VISIBLE
            progressBar.progress = 15
            updateShieldBadge()
            injectSmoothVideoBoost(view)
        }

        override fun onPageCommitVisible(view: WebView?, url: String?) {
            super.onPageCommitVisible(view, url)
            injectSmoothVideoBoost(view)
            injectPrivacyShims(view)
            injectCosmeticFilter(view)
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            progressBar.visibility = View.GONE
            val finalUrl = url ?: currentPageUrl
            currentPageUrl = finalUrl
            val pageTitle = view?.title?.takeIf { it.isNotBlank() } ?: finalUrl
            tabManager.updateActive(
                url = finalUrl,
                title = pageTitle,
                blockedCount = shieldEngine.currentPageBlocked.get()
            )
            historyManager.record(pageTitle, finalUrl, tabManager.activeTab.isPrivate)
            injectPrivacyShims(view)
            injectCosmeticFilter(view)
            CookieManager.getInstance().flush()
            updateShieldBadge()
            updateTabsBadge()
            persistStats()

            val targetScroll = tabManager.activeTab.scrollY
            if (targetScroll > 0) {
                view?.postDelayed({ view.scrollTo(0, targetScroll) }, 180L)
            }
        }

        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
            val recoverUrl = currentPageUrl
            destroyWebView()
            Toast.makeText(
                this@MainActivity,
                "Low memory recovery — reloading page",
                Toast.LENGTH_SHORT
            ).show()
            if (recoverUrl != TabSnapshot.HOME_URL) {
                openUrlInActiveTab(recoverUrl)
            } else {
                showDashboard()
            }
            return true
        }
    }

    private fun createWebChromeClient(): WebChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            progressBar.progress = newProgress
            if (newProgress >= 100) progressBar.visibility = View.GONE
        }

        override fun onReceivedTitle(view: WebView?, title: String?) {
            if (!title.isNullOrBlank() && currentPageUrl != TabSnapshot.HOME_URL) {
                tabManager.updateActive(title = title)
                historyManager.record(title, currentPageUrl, tabManager.activeTab.isPrivate)
            }
        }

        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
            if (customVideoView != null) {
                callback?.onCustomViewHidden()
                return
            }
            customVideoView = view
            customVideoCallback = callback
            fullscreenVideoContainer.addView(view)
            fullscreenVideoContainer.visibility = View.VISIBLE
            findViewById<View>(R.id.toolbar).visibility = View.GONE
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            cursorOverlay.setCursorMode(false)
        }

        override fun onHideCustomView() {
            exitFullscreenVideo()
        }
    }

    private fun exitFullscreenVideo() {
        val v = customVideoView ?: return
        fullscreenVideoContainer.removeView(v)
        fullscreenVideoContainer.visibility = View.GONE
        findViewById<View>(R.id.toolbar).visibility = View.VISIBLE
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        customVideoView = null
        customVideoCallback?.onCustomViewHidden()
        customVideoCallback = null
    }

    private fun injectSmoothVideoBoost(view: WebView?) {
        if (view == null || !shieldEngine.forceH264Enabled) return
        if (ShieldEngine.isCloudflareVerificationUrl(currentPageUrl)) return
        view.evaluateJavascript(shieldEngine.buildSmoothVideoScript(), null)
    }

    private fun injectPrivacyShims(view: WebView?) {
        if (view == null || prefs.blockScriptsEnabled || !shieldEngine.isSiteShieldsUp(currentPageUrl)) return
        if (ShieldEngine.isCloudflareVerificationUrl(currentPageUrl)) return
        if (!shieldEngine.adblockOnlyMode) {
            view.evaluateJavascript(shieldEngine.buildPrivacyShimScript(), null)
        }
        if (shieldEngine.ytAdSkipperEnabled && ShieldEngine.isYouTubeUrl(currentPageUrl)) {
            view.evaluateJavascript(shieldEngine.buildYouTubeAdSkipScript(), null)
        }
    }

    private fun injectCosmeticFilter(view: WebView?) {
        if (view == null || prefs.blockScriptsEnabled || !shieldEngine.isSiteShieldsUp(currentPageUrl)) {
            return
        }
        if (ShieldEngine.isCloudflareVerificationUrl(currentPageUrl)) return
        if (shieldEngine.cosmeticFilterEnabled) {
            view.evaluateJavascript(shieldEngine.buildCosmeticHideScript(), null)
        }
        val customJs = shieldEngine.buildCustomElementBlockScript(
            isPrivate = tabManager.activeTab.isPrivate,
            allowInPrivate = prefs.allowElementBlockInPrivate
        )
        if (customJs != null) {
            view.evaluateJavascript(customJs, null)
        }
    }

    private fun forgetClosedSiteIfNeeded(previousUrl: String, nextUrl: String? = null) {
        if (!prefs.forgetSiteOnClose) return
        val prevHost = ShieldEngine.extractHost(previousUrl) ?: return
        val nextHost = ShieldEngine.extractHost(nextUrl)
        if (nextHost != null && ShieldEngine.isSameSite(prevHost, nextHost)) return
        try {
            android.webkit.WebStorage.getInstance().deleteOrigin("https://$prevHost")
            android.webkit.WebStorage.getInstance().deleteOrigin("http://$prevHost")
            CookieManager.getInstance().removeSessionCookies(null)
            CookieManager.getInstance().flush()
        } catch (_: Exception) {
        }
    }

    private fun openInput(raw: String) {
        val trimmed = raw.trim()
        val url = when {
            trimmed.startsWith("https://", true) || trimmed.startsWith("http://", true) -> trimmed
            !trimmed.contains(' ') && trimmed.contains('.') && !trimmed.contains(':') -> "https://$trimmed"
            else -> {
                val engine = SearchEngines.byId(prefs.searchEngineId)
                engine.queryPrefix + URLEncoder.encode(trimmed, "UTF-8")
            }
        }
        openUrlInActiveTab(url)
    }

    private fun openUrlInActiveTab(rawUrl: String) {
        if (!shieldEngine.isAllowedNavigationScheme(rawUrl)) {
            Toast.makeText(this, "Blocked unsafe URL scheme.", Toast.LENGTH_SHORT).show()
            return
        }
        val cleanUrl = shieldEngine.sanitizeNavigationUrl(rawUrl)
        forgetClosedSiteIfNeeded(currentPageUrl, cleanUrl)
        currentPageUrl = cleanUrl
        tabManager.updateActive(url = cleanUrl, title = cleanUrl, scrollY = 0)
        rootContainer.setBackgroundColor(getColor(R.color.bg_black))
        homeDashboard.animate().alpha(0f).setDuration(140L).withEndAction {
            homeDashboard.visibility = View.GONE
            homeDashboard.alpha = 1f
        }.start()
        webViewContainer.alpha = 0f
        webViewContainer.visibility = View.VISIBLE
        webViewContainer.animate().alpha(1f).setDuration(180L).start()
        urlBar.setText(cleanUrl)
        val wv = ensureWebView()
        wv.settings.javaScriptEnabled = !prefs.blockScriptsEnabled
        wv.resumeTimers()
        wv.loadUrl(cleanUrl)
        if (ShieldEngine.isMajorVideoSite(cleanUrl)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else if (customVideoView == null) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        updateTabsBadge()
        updateShieldBadge()
        if (prefs.cursorEnabledByDefault) {
            cursorOverlay.setCursorMode(true)
        }
    }

    private fun showActiveTab() {
        val tab = tabManager.activeTab
        updateTabsBadge()
        if (tab.isHome) {
            showDashboard()
        } else {
            openUrlInActiveTab(tab.url)
        }
    }

    private fun showDashboard() {
        forgetClosedSiteIfNeeded(currentPageUrl, null)
        webView?.let {
            tabManager.updateActive(scrollY = it.scrollY)
            it.stopLoading()
            it.loadUrl("about:blank")
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        rootContainer.setBackgroundResource(R.drawable.bg_ambient_black)
        currentPageUrl = TabSnapshot.HOME_URL
        shieldEngine.resetPageCounter()
        urlBar.setText("")
        homeSearchBar.setText("")
        webViewContainer.visibility = View.GONE
        homeDashboard.alpha = 0f
        homeDashboard.visibility = View.VISIBLE
        homeDashboard.animate().alpha(1f).setDuration(180L).start()
        cursorOverlay.setCursorMode(false)
        updateGreeting()
        renderSpeedDial()
        renderRecentStrip()
        refreshDashboardStats()
        updateShieldBadge()
        updateTabsBadge()
        homeSearchBar.requestFocus()
    }

    private fun throttledBadgeRefresh() {
        val now = System.currentTimeMillis()
        if (now - lastBadgeUpdateMs < 250L) return
        lastBadgeUpdateMs = now
        mainHandler.post { updateShieldBadge() }
    }

    private fun updateShieldBadge() {
        val pageUp = shieldEngine.isSiteShieldsUp(currentPageUrl)
        val count = shieldEngine.currentPageBlocked.get()
        val tag = if (shieldEngine.shieldLevel == ShieldLevel.AGGRESSIVE) "⚡" else "🛡"
        btnShields.text = when {
            !pageUp -> "🛡 OFF"
            prefs.showBlockedCountBadge -> "$tag $count"
            else -> tag
        }
        btnShields.setTextColor(
            if (pageUp) getColor(R.color.kyros_coral) else getColor(R.color.text_secondary)
        )
    }

    private fun updateTabsBadge() {
        val tab = tabManager.activeTab
        val prefix = if (tab.isPrivate) "P" else ""
        btnTabs.text = "[$prefix${tabManager.tabs.size}]"
    }

    private fun refreshDashboardStats() {
        val total = shieldEngine.totalBlocked.get()
        tvStatBlocked.text = total.toString()
        tvStatBandwidth.text = shieldEngine.estimatedDataSavedLabel(total)
        val (availMb, totalMb) = getMemorySnapshotMb()
        tvStatRam.text = if (totalMb > 0) "${availMb} MB" else "-- MB"
        val used = vaultManager.formatBytes(vaultManager.usedBytes())
        val quota = if (prefs.cloudQuotaMb >= 1024) "${prefs.cloudQuotaMb / 1024} GB" else "${prefs.cloudQuotaMb} MB"
        tvStatVault.text = "$used / $quota"
    }

    private fun persistStats() {
        prefs.totalBlocked = shieldEngine.totalBlocked.get()
    }

    private fun renderSpeedDial() {
        speedDialGrid.removeAllViews()
        val margin = dp(7)
        bookmarks.forEachIndexed { idx, bm ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = getDrawable(R.drawable.bg_glass_card)
                isFocusable = true
                isClickable = true
                setPadding(dp(16), dp(14), dp(16), dp(14))
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(margin, margin, margin, margin)
                }
                setOnClickListener {
                    clickFx(it)
                    openUrlInActiveTab(bm.url)
                }
                setOnLongClickListener {
                    confirmRemoveBookmark(idx)
                    true
                }
            }
            attachGlassFocusMotion(card, 1.04f)

            val monogram = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                gravity = Gravity.CENTER
                text = bm.title.take(1).uppercase(Locale.ROOT)
                setTextColor(Color.WHITE)
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(parseColorSafe(bm.accentHex))
                }
            }

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(12)
                }
            }
            val titleTv = TextView(this).apply {
                text = bm.title
                setTextColor(getColor(R.color.text_primary))
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
            }
            val urlTv = TextView(this).apply {
                text = bm.url.removePrefix("https://").removePrefix("http://").removePrefix("www.")
                setTextColor(getColor(R.color.text_secondary))
                textSize = 11f
                maxLines = 1
            }

            textCol.addView(titleTv)
            textCol.addView(urlTv)
            card.addView(monogram)
            card.addView(textCol)
            speedDialGrid.addView(card)
        }
    }

    private fun renderRecentStrip() {
        val recent = historyManager.recent(8)
        recentRow.removeAllViews()
        if (recent.isEmpty()) {
            recentSection.visibility = View.GONE
            return
        }
        recentSection.visibility = View.VISIBLE
        recent.forEach { entry ->
            val pill = TextView(this).apply {
                background = getDrawable(R.drawable.bg_dock_pill)
                isFocusable = true
                isClickable = true
                setPadding(dp(14), dp(8), dp(14), dp(8))
                text = entry.title.take(26)
                setTextColor(getColor(R.color.text_primary))
                textSize = 12f
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener {
                    clickFx(it)
                    openUrlInActiveTab(entry.url)
                }
            }
            attachGlassFocusMotion(pill, 1.05f)
            recentRow.addView(pill)
        }
    }

    private fun showHistoryDialog() {
        val all = historyManager.all()
        if (all.isEmpty()) {
            Toast.makeText(this, "No browsing history yet.", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = all.map { "${it.title.take(36)}\n${it.url.removePrefix("https://").take(48)}" }.toTypedArray()
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("★ History (${all.size})")
            .setItems(labels) { _, which ->
                openUrlInActiveTab(all[which].url)
            }
            .setNeutralButton("Clear All") { _, _ ->
                historyManager.clear()
                renderRecentStrip()
                Toast.makeText(this, "History cleared.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showFindOnPageDialog() {
        val wv = webView
        if (wv == null || currentPageUrl == TabSnapshot.HOME_URL) {
            Toast.makeText(this, "Open a webpage first.", Toast.LENGTH_SHORT).show()
            return
        }
        val input = EditText(this).apply {
            hint = "Search text on this page…"
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
        }
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Find on Page")
            .setView(input)
            .setPositiveButton("Find") { _, _ ->
                val q = input.text.toString().trim()
                if (q.isNotEmpty()) {
                    wv.findAllAsync(q)
                    Toast.makeText(this, "Searching \"$q\" (use Settings → Next Match)", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("Clear") { _, _ -> wv.clearMatches() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showZoomPicker() {
        val levels = arrayOf(80, 100, 115, 130, 150)
        val labels = levels.map { "$it%" }.toTypedArray()
        val currentIdx = levels.indexOf(prefs.pageZoomPercent).coerceAtLeast(1)
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("TV Reading Text Size")
            .setSingleChoiceItems(labels, currentIdx) { d, idx ->
                val zoom = levels[idx]
                prefs.pageZoomPercent = zoom
                webView?.settings?.textZoom = zoom
                Toast.makeText(this, "Text zoom set to $zoom%", Toast.LENGTH_SHORT).show()
                d.dismiss()
            }
            .show()
    }

    private fun showShieldsDialog() {
        val siteHost = ShieldEngine.extractHost(currentPageUrl)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(16), dp(22), dp(8))
        }

        val stats = TextView(this).apply {
            text = "Page blocked: ${shieldEngine.currentPageBlocked.get()} • " +
                "Total: ${shieldEngine.totalBlocked.get()} (${shieldEngine.estimatedDataSavedLabel()} saved)\n" +
                "Active rules: ${shieldEngine.domainCount()} • Cookies: ${shieldEngine.cookieMode.label}"
            setTextColor(getColor(R.color.kyros_cyan))
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
        }
        container.addView(stats)

        if (siteHost != null) {
            container.addView(CheckBox(this).apply {
                text = "Shields UP for $siteHost"
                isChecked = shieldEngine.isSiteShieldsUp(siteHost)
                setTextColor(getColor(R.color.text_primary))
                setOnCheckedChangeListener { _, _ ->
                    val nowUp = shieldEngine.toggleSiteShields(siteHost)
                    prefs.allowlistedHosts = shieldEngine.getAllowlistedHosts()
                    webView?.let { wv ->
                        if (!nowUp) CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
                        else applyCookiePolicy(wv)
                    }
                    updateShieldBadge()
                }
            })
        }

        fun addToggle(label: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
            container.addView(CheckBox(this).apply {
                text = label
                isChecked = checked
                setTextColor(getColor(R.color.text_primary))
                setOnCheckedChangeListener { _, isChecked -> onToggle(isChecked) }
            })
        }

        addToggle("Aggressive Mode (Block 3P scripts & frames)", shieldEngine.shieldLevel == ShieldLevel.AGGRESSIVE) {
            val level = if (it) ShieldLevel.AGGRESSIVE else ShieldLevel.STANDARD
            shieldEngine.shieldLevel = level
            prefs.shieldLevel = level
            updateShieldBadge()
        }
        addToggle("Block Ads, Trackers & Popunders", shieldEngine.shieldsEnabled) {
            shieldEngine.shieldsEnabled = it
            prefs.shieldsEnabled = it
            updateShieldBadge()
        }
        addToggle("Block Ad Redirects & Popunders", shieldEngine.blockAdRedirectsEnabled) {
            shieldEngine.blockAdRedirectsEnabled = it
            prefs.blockAdRedirectsEnabled = it
        }
        addToggle("YouTube & YT Music Ad Skipper (Fetch + XHR)", shieldEngine.ytAdSkipperEnabled) {
            shieldEngine.ytAdSkipperEnabled = it
            prefs.ytAdSkipperEnabled = it
        }
        addToggle("Smooth Video (Force H.264 HW Decode)", shieldEngine.forceH264Enabled) {
            shieldEngine.forceH264Enabled = it
            prefs.forceH264Enabled = it
        }
        addToggle("Block Cookie Banners & GDPR Popups", shieldEngine.blockCookieBannersEnabled) {
            shieldEngine.blockCookieBannersEnabled = it
            prefs.blockCookieBannersEnabled = it
        }
        addToggle("Anti-Fingerprinting Shield (CPU/RAM/Battery)", shieldEngine.antiFingerprintEnabled) {
            shieldEngine.antiFingerprintEnabled = it
            prefs.antiFingerprintEnabled = it
        }
        addToggle("Upgrade HTTP → HTTPS", shieldEngine.httpsUpgradeEnabled) {
            shieldEngine.httpsUpgradeEnabled = it
            prefs.httpsUpgradeEnabled = it
        }
        addToggle("Strip Tracking Params (utm, fbclid, gclid, si)", shieldEngine.stripTrackingEnabled) {
            shieldEngine.stripTrackingEnabled = it
            prefs.stripTrackingEnabled = it
        }
        addToggle("Cosmetic Ad-Slot Hiding & Sweeper", shieldEngine.cosmeticFilterEnabled) {
            shieldEngine.cosmeticFilterEnabled = it
            prefs.cosmeticFilterEnabled = it
        }
        addToggle("Block Pop-up Windows", shieldEngine.blockPopupsEnabled) {
            shieldEngine.blockPopupsEnabled = it
            prefs.blockPopupsEnabled = it
        }

        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("🛡 Kyros Shield Controls")
            .setView(ScrollView(this).apply { addView(container) })
            .setPositiveButton("All Shields Settings") { _, _ ->
                startActivity(Intent(this, ShieldsSettingsActivity::class.java))
            }
            .setNeutralButton("Report Site") { _, _ -> showReportBrokenSiteDialog() }
            .setNegativeButton("Reload & Close") { _, _ ->
                if (currentPageUrl != TabSnapshot.HOME_URL) webView?.reload()
            }
            .show()
    }

    private fun showReportBrokenSiteDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(14), dp(22), dp(8))
        }
        val info = TextView(this).apply {
            text = "Reporting: ${ShieldEngine.extractHost(currentPageUrl) ?: currentPageUrl}\n" +
                if (prefs.storeBrokenReportContact) {
                    "Contact info is saved locally for future reports."
                } else {
                    "Saving contact info is OFF in Shields Settings."
                }
            setTextColor(getColor(R.color.text_secondary))
            textSize = 12f
        }
        val contactIn = EditText(this).apply {
            hint = "Optional contact (email or handle)"
            if (prefs.storeBrokenReportContact) setText(prefs.brokenReportContact)
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
        }
        layout.addView(info)
        if (prefs.storeBrokenReportContact) layout.addView(contactIn)

        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Report Broken Site")
            .setView(layout)
            .setPositiveButton("Save Locally") { _, _ ->
                if (prefs.storeBrokenReportContact) {
                    prefs.brokenReportContact = contactIn.text.toString()
                }
                Toast.makeText(this, "Saved broken site note locally (no telemetry sent).", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showCookieModePicker() {
        val modes = CookieMode.values()
        val labels = modes.map { it.label }.toTypedArray()
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Cookie Blocker Mode")
            .setSingleChoiceItems(labels, modes.indexOf(shieldEngine.cookieMode)) { dialog, idx ->
                val chosen = modes[idx]
                shieldEngine.cookieMode = chosen
                prefs.cookieMode = chosen
                applyCookiePolicy(webView)
                Toast.makeText(this, "Cookies: ${chosen.label}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .show()
    }

    private fun showTabsDialog() {
        val labels = tabManager.tabs.mapIndexed { idx, t ->
            val mark = if (idx == tabManager.activeIndex) "▶ " else ""
            val priv = if (t.isPrivate) "[Private] " else ""
            "$mark$priv${t.title.take(36)}"
        }.toTypedArray()

        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Tabs (1 Live in RAM)")
            .setItems(labels) { _, which ->
                webView?.let { tabManager.updateActive(scrollY = it.scrollY) }
                tabManager.switchTo(which)
                showActiveTab()
            }
            .setPositiveButton("+ New Tab") { _, _ ->
                tabManager.newTab(TabSnapshot.HOME_URL, isPrivate = false)
                showDashboard()
            }
            .setNeutralButton("+ Private") { _, _ ->
                tabManager.newTab(TabSnapshot.HOME_URL, isPrivate = true)
                showDashboard()
            }
            .setNegativeButton("Close Current") { _, _ ->
                tabManager.closeTab(tabManager.activeIndex)
                showActiveTab()
            }
            .show()
    }

    private fun showQrBridgeDialog() {
        phoneBridge?.stop()
        val server = PhoneBridgeServer { incoming ->
            mainHandler.post {
                Toast.makeText(this, "Opening from phone…", Toast.LENGTH_SHORT).show()
                openInput(incoming)
            }
        }
        val url = server.start()
        if (url == null) {
            Toast.makeText(this, "Connect TV to Wi-Fi first to use Phone QR.", Toast.LENGTH_LONG).show()
            return
        }
        phoneBridge = server

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(20), dp(24), dp(16))
        }
        val img = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(210), dp(210))
            setImageBitmap(PhoneBridgeServer.generateQrBitmap(url, 420))
        }
        val info = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
            text = "LAN-only • 128-bit token • Auto-expires in 5 min\n$url"
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.text_secondary))
            textSize = 12f
        }
        layout.addView(img)
        layout.addView(info)

        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Send URL from Phone")
            .setView(layout)
            .setNegativeButton("Close", null)
            .setOnDismissListener {
                phoneBridge?.stop()
                phoneBridge = null
            }
            .show()
    }

    private fun showCloudVaultDialog() {
        val used = vaultManager.usedBytes()
        val quota = vaultManager.quotaBytes()
        val pct = if (quota > 0) ((used * 100L) / quota).toInt().coerceIn(0, 100) else 0
        val files = vaultManager.listLocalFiles()

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(18), dp(22), dp(12))
        }

        val quotaTv = TextView(this).apply {
            text = "Vault: ${vaultManager.formatBytes(used)} / ${prefs.cloudQuotaMb} MB ($pct%)\n" +
                "Cache: ${vaultManager.formatBytes(vaultManager.cacheDirSizeBytes())} • " +
                "Saved files: ${files.size}\n" +
                "WebDAV (HTTPS + Keystore encrypted): ${if (prefs.webDavUrl.isBlank()) "Not configured" else "Ready"}"
            setTextColor(getColor(R.color.text_primary))
            textSize = 13f
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(8)
            ).apply { topMargin = dp(10); bottomMargin = dp(12) }
            max = 100
            progress = pct
        }
        layout.addView(quotaTv)
        layout.addView(bar)

        val actions = arrayOf(
            "Save Current Page Offline (.mht)",
            "Browse Saved Offline Files (${files.size})",
            "Backup & Upload Bookmarks (HTTPS WebDAV)",
            "Restore Bookmarks (HTTPS WebDAV)",
            "Configure Cloud Vault & Quota (500 MB / 1 GB)",
            "Delete All Local Vault Files"
        )

        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("☁ Kyros Cloud Vault (Free)")
            .setView(layout)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> saveCurrentPageOffline()
                    1 -> showSavedVaultFiles()
                    2 -> backupAndUploadBookmarks()
                    3 -> restoreBookmarksFromCloud()
                    4 -> showWebDavConfigDialog()
                    5 -> {
                        vaultManager.listLocalFiles().forEach { it.file.delete() }
                        refreshDashboardStats()
                        Toast.makeText(this, "Local vault cleared.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showSavedVaultFiles() {
        val files = vaultManager.listLocalFiles()
        if (files.isEmpty()) {
            Toast.makeText(this, "No saved offline files yet.", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = files.map { "${it.name} (${vaultManager.formatBytes(it.sizeBytes)})" }.toTypedArray()
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Saved Offline Files")
            .setItems(labels) { _, which ->
                val f = files[which].file
                val vaultRoot = vaultManager.vaultDir.canonicalPath + File.separator
                if (!f.canonicalPath.startsWith(vaultRoot)) {
                    Toast.makeText(this, "Blocked invalid file path.", Toast.LENGTH_SHORT).show()
                    return@setItems
                }
                if (f.name.endsWith(".json", true)) {
                    val preview = f.readText().take(2000)
                    AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                        .setTitle(f.name)
                        .setMessage(preview)
                        .setPositiveButton("Close", null)
                        .show()
                } else {
                    AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                        .setTitle(f.name)
                        .setMessage(
                            "Offline web archive (${vaultManager.formatBytes(f.length())}).\n" +
                                "Stored securely inside Kyros Cloud Vault.\n\n" +
                                "Tip: Configure HTTPS WebDAV in Cloud Vault to sync it across devices."
                        )
                        .setNegativeButton("Delete") { _, _ ->
                            f.delete()
                            refreshDashboardStats()
                            Toast.makeText(this, "Deleted ${f.name}", Toast.LENGTH_SHORT).show()
                        }
                        .setPositiveButton("Close", null)
                        .show()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun saveCurrentPageOffline() {
        val wv = webView
        if (wv == null || currentPageUrl == TabSnapshot.HOME_URL) {
            Toast.makeText(this, "Open a webpage first to save it offline.", Toast.LENGTH_SHORT).show()
            return
        }
        val targetFile = vaultManager.buildOfflineArchiveFile(tabManager.activeTab.title)
        wv.saveWebArchive(targetFile.absolutePath, false) { path ->
            refreshDashboardStats()
            val msg = if (path != null) "Saved offline: ${File(path).name}" else "Could not save page."
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun backupAndUploadBookmarks() {
        val backupFile = vaultManager.exportBookmarksBackup(bookmarks)
        refreshDashboardStats()
        if (prefs.webDavUrl.isBlank()) {
            Toast.makeText(
                this,
                "Saved locally (${backupFile.name}). Set HTTPS WebDAV URL to sync.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        ioExecutor.execute {
            val result = vaultManager.uploadFileToWebDav(backupFile)
            mainHandler.post { Toast.makeText(this, result.message, Toast.LENGTH_LONG).show() }
        }
    }

    private fun restoreBookmarksFromCloud() {
        ioExecutor.execute {
            val (result, restored) = vaultManager.pullBookmarksFromWebDav()
            mainHandler.post {
                if (result.success && !restored.isNullOrEmpty()) {
                    bookmarks = restored.toMutableList()
                    prefs.saveBookmarks(bookmarks)
                    renderSpeedDial()
                }
                Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showWebDavConfigDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(8))
        }
        val urlInput = EditText(this).apply {
            hint = "HTTPS WebDAV URL (https://cloud.example/dav/Kyros)"
            setText(prefs.webDavUrl)
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
        }
        val userInput = EditText(this).apply {
            hint = "Username (encrypted with Android Keystore)"
            setText(prefs.webDavUser)
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
        }
        val passInput = EditText(this).apply {
            hint = "App Password (AES-256-GCM encrypted)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.webDavPassword)
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
        }
        val quotaToggle = CheckBox(this).apply {
            text = "Use 1 GB target quota (unchecked = 500 MB)"
            isChecked = prefs.cloudQuotaMb >= 1024
            setTextColor(getColor(R.color.text_primary))
        }
        layout.addView(urlInput)
        layout.addView(userInput)
        layout.addView(passInput)
        layout.addView(quotaToggle)

        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Cloud Vault Config (Encrypted)")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                prefs.webDavUrl = urlInput.text.toString()
                prefs.webDavUser = userInput.text.toString()
                prefs.webDavPassword = passInput.text.toString()
                prefs.cloudQuotaMb = if (quotaToggle.isChecked) 1024 else 500
                refreshDashboardStats()
                Toast.makeText(this, "Encrypted settings saved.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSettingsDialog() {
        val currentEngine = SearchEngines.byId(prefs.searchEngineId)
        val options = arrayOf(
            "🛡 Shields Settings (Full Panel)",
            "Search Engine: ${currentEngine.label}",
            "Audio Boost & TV Volume: ${prefs.audioPreset.label}",
            "Smooth Video (H.264 HW): ${if (shieldEngine.forceH264Enabled) "ON" else "OFF"}",
            "Find on Page",
            "Next Match on Page",
            "TV Reading Text Size: ${prefs.pageZoomPercent}%",
            "Night Tint Eye-Care: ${if (prefs.nightDimmerEnabled) "ON" else "OFF"}",
            "History (${historyManager.all().size} entries)",
            "Open Current Link in External Player (VLC / MX)",
            "Cookie Mode: ${shieldEngine.cookieMode.label}",
            "Bookmark Current Page",
            "User-Agent: ${if (prefs.desktopUserAgent) "Desktop" else "TV/Mobile"}",
            "Default Cursor on Load: ${if (prefs.cursorEnabledByDefault) "ON" else "OFF"}",
            "Clear History, Cookies & Cache on Exit: ${if (prefs.clearOnExit) "ON" else "OFF"}",
            "Update Live Blocklist (OISD Small, HTTPS)",
            "Boost RAM & Clear Cache Now"
        )

        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("⚙ Kyros Settings")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> startActivity(Intent(this, ShieldsSettingsActivity::class.java))
                    1 -> showSearchEnginePicker()
                    2 -> showAudioControlDialog()
                    3 -> {
                        val next = !shieldEngine.forceH264Enabled
                        shieldEngine.forceH264Enabled = next
                        prefs.forceH264Enabled = next
                        Toast.makeText(
                            this,
                            "Smooth Video (H.264 HW): ${if (next) "ON" else "OFF"} — reload page",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    4 -> showFindOnPageDialog()
                    5 -> webView?.findNext(true)
                    6 -> showZoomPicker()
                    7 -> applyNightDimmer(!prefs.nightDimmerEnabled, showToast = true)
                    8 -> showHistoryDialog()
                    9 -> openInExternalPlayer()
                    10 -> showCookieModePicker()
                    11 -> bookmarkCurrentPage()
                    12 -> {
                        prefs.desktopUserAgent = !prefs.desktopUserAgent
                        webView?.settings?.userAgentString =
                            if (prefs.desktopUserAgent) DESKTOP_UA else cleanMobileUa.ifEmpty { MOBILE_UA }
                        Toast.makeText(this, "User-Agent updated. Reload page.", Toast.LENGTH_SHORT).show()
                    }
                    13 -> {
                        prefs.cursorEnabledByDefault = !prefs.cursorEnabledByDefault
                        Toast.makeText(
                            this,
                            "Cursor default: ${if (prefs.cursorEnabledByDefault) "ON" else "OFF"}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    14 -> {
                        prefs.clearOnExit = !prefs.clearOnExit
                        Toast.makeText(
                            this,
                            "Clear on exit: ${if (prefs.clearOnExit) "ON" else "OFF"}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    15 -> updateRemoteBlocklist()
                    16 -> boostRamNow()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun openInExternalPlayer() {
        if (currentPageUrl == TabSnapshot.HOME_URL || !shieldEngine.isAllowedNavigationScheme(currentPageUrl)) {
            Toast.makeText(this, "Open a video page or stream link first.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(currentPageUrl), "video/*")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(Intent.createChooser(intent, "Play stream with"))
        } catch (_: Exception) {
            Toast.makeText(this, "No external video player installed.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showSearchEnginePicker() {
        val labels = SearchEngines.ALL.map { it.label }.toTypedArray()
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Search Engine")
            .setItems(labels) { _, idx ->
                val chosen = SearchEngines.ALL[idx]
                prefs.searchEngineId = chosen.id
                updateGreeting()
                Toast.makeText(this, "Search set to ${chosen.label}", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun bookmarkCurrentPage() {
        if (currentPageUrl == TabSnapshot.HOME_URL) {
            Toast.makeText(this, "Open a page first.", Toast.LENGTH_SHORT).show()
            return
        }
        val title = tabManager.activeTab.title.take(24)
        bookmarks.add(Bookmark(title, currentPageUrl, "#00F0FF"))
        prefs.saveBookmarks(bookmarks)
        renderSpeedDial()
        Toast.makeText(this, "Added to Quick Launch!", Toast.LENGTH_SHORT).show()
    }

    private fun showAddBookmarkDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(8))
        }
        val titleIn = EditText(this).apply {
            hint = "Name (e.g. News)"
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
        }
        val urlIn = EditText(this).apply {
            hint = "https://..."
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
        }
        layout.addView(titleIn)
        layout.addView(urlIn)

        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Add Quick Launch Site")
            .setView(layout)
            .setPositiveButton("Add") { _, _ ->
                val name = titleIn.text.toString().trim().ifEmpty { "Site" }
                val raw = urlIn.text.toString().trim()
                if (raw.isNotEmpty()) {
                    val finalUrl = if (raw.startsWith("https://", true) || raw.startsWith("http://", true)) {
                        raw
                    } else "https://$raw"
                    bookmarks.add(Bookmark(name, finalUrl, "#FF2A6D"))
                    prefs.saveBookmarks(bookmarks)
                    renderSpeedDial()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmRemoveBookmark(index: Int) {
        val bm = bookmarks.getOrNull(index) ?: return
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Remove ${bm.title}?")
            .setPositiveButton("Remove") { _, _ ->
                bookmarks.removeAt(index)
                prefs.saveBookmarks(bookmarks)
                renderSpeedDial()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateRemoteBlocklist() {
        Toast.makeText(this, "Downloading validated HTTPS blocklist…", Toast.LENGTH_SHORT).show()
        ioExecutor.execute {
            val res = vaultManager.downloadBlocklistUpdate(prefs.customBlocklistUrl)
            if (res.success) {
                val f = File(filesDir, "custom_shield_domains.txt")
                if (f.exists()) f.inputStream().use { shieldEngine.loadDomainsFromStream(it) }
            }
            mainHandler.post {
                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
                tvEngineStatus.text = "Kyros Shield: ${shieldEngine.shieldLevel.label} • ${shieldEngine.domainCount()} rules"
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_UP) {
            toggleCursorMode()
            return true
        }
        if (cursorOverlay.cursorActive && cursorOverlay.handleKeyEvent(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (customVideoView != null) {
            exitFullscreenVideo()
            return
        }
        navigateBack()
    }

    private fun navigateBack() {
        if (webViewContainer.visibility == View.VISIBLE && webView?.canGoBack() == true) {
            webView?.goBack()
            return
        }
        if (webViewContainer.visibility == View.VISIBLE) {
            tabManager.updateActive(url = TabSnapshot.HOME_URL, title = "New Tab", scrollY = 0)
            showDashboard()
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastBackPressMs < 2000L) {
            super.onBackPressed()
        } else {
            lastBackPressMs = now
            Toast.makeText(this, "Press BACK again to exit", Toast.LENGTH_SHORT).show()
        }
    }

    private fun syncShieldSettingsFromPrefs() {
        shieldEngine.apply {
            shieldsEnabled = prefs.shieldsEnabled && prefs.shieldLevel != ShieldLevel.DISABLED
            shieldLevel = prefs.shieldLevel
            cookieMode = prefs.cookieMode
            adblockOnlyMode = prefs.adblockOnlyMode
            httpsUpgradeEnabled = prefs.httpsUpgradeEnabled
            stripTrackingEnabled = prefs.stripTrackingEnabled
            cosmeticFilterEnabled = prefs.cosmeticFilterEnabled
            blockCookieBannersEnabled = prefs.blockCookieBannersEnabled
            blockSocialWidgetsEnabled = prefs.blockSocialWidgetsEnabled
            blockAdRedirectsEnabled = prefs.blockAdRedirectsEnabled
            ytAdSkipperEnabled = prefs.ytAdSkipperEnabled
            forceH264Enabled = prefs.forceH264Enabled
            antiFingerprintEnabled = prefs.antiFingerprintEnabled
            blockPopupsEnabled = prefs.blockPopupsEnabled
            setAllowlistedHosts(prefs.allowlistedHosts)
            setCustomElementSelectors(prefs.customElementSelectors)
            if (prefs.customFilterRulesText.isNotBlank()) {
                loadCustomRulesText(prefs.customFilterRulesText)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        syncShieldSettingsFromPrefs()
        webView?.let { wv ->
            wv.settings.javaScriptEnabled = !prefs.blockScriptsEnabled
            applyCookiePolicy(wv)
        }
        updateShieldBadge()
        webView?.resumeTimers()
        webView?.onResume()
        if (homeDashboard.visibility == View.VISIBLE) {
            updateGreeting()
            refreshDashboardStats()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            webView?.clearCache(false)
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND &&
            webViewContainer.visibility != View.VISIBLE
        ) {
            destroyWebView()
        }
    }

    private fun destroyWebView() {
        webView?.let {
            it.stopLoading()
            webViewContainer.removeView(it)
            it.destroy()
        }
        webView = null
    }

    override fun onDestroy() {
        phoneBridge?.stop()
        audioBooster.release()
        persistStats()
        if (prefs.clearOnExit) {
            webView?.clearCache(true)
            historyManager.clear()
            CookieManager.getInstance().removeAllCookies(null)
            cacheDir.deleteRecursively()
        }
        destroyWebView()
        ioExecutor.shutdown()
        super.onDestroy()
    }

    private fun hideKeyboard(view: View) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun parseColorSafe(hex: String): Int = try {
        Color.parseColor(hex)
    } catch (_: Exception) {
        Color.parseColor("#8B5CF6")
    }

    companion object {
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 11; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }
}
