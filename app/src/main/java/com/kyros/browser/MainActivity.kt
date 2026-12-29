package com.kyros.browser

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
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
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.switchmaterial.SwitchMaterial
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: PreferencesStore
    private lateinit var shieldEngine: ShieldEngine
    private lateinit var tabManager: TabManager
    private lateinit var vaultManager: CloudVaultManager
    private lateinit var historyManager: HistoryManager
    private lateinit var downloadStore: DownloadHistoryStore
    private lateinit var audioBooster: AudioBoostController

    private lateinit var rootContainer: FrameLayout
    private lateinit var toolbar: View
    private lateinit var webViewContainer: FrameLayout
    private lateinit var homeDashboard: ScrollView
    private lateinit var fullscreenVideoContainer: FrameLayout
    private lateinit var nightDimmerOverlay: View
    private lateinit var downloadBar: View
    private lateinit var tvDownloadBarText: TextView
    private lateinit var cursorOverlay: CursorOverlayView
    private lateinit var ivOmniboxIcon: ImageView
    private lateinit var urlBar: EditText
    private lateinit var homeSearchBar: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var btnShields: View
    private lateinit var ivShieldIcon: ImageView
    private lateinit var tvShieldCount: TextView
    private lateinit var btnTabs: View
    private lateinit var tvTabCount: TextView
    private lateinit var btnCursor: ImageButton
    private lateinit var speedDialGrid: GridLayout
    private lateinit var recentSection: LinearLayout
    private lateinit var recentRow: LinearLayout
    private lateinit var tvHomeShieldStatus: TextView

    private var webView: WebView? = null
    private var customVideoView: View? = null
    private var customVideoCallback: WebChromeClient.CustomViewCallback? = null
    private var phoneBridge: PhoneBridgeServer? = null

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val focusInterpolator = DecelerateInterpolator(1.8f)
    private var currentPageUrl: String = TabSnapshot.HOME_URL
    private var lastBadgeUpdateMs: Long = 0L
    private var lastBackPressMs: Long = 0L
    private var bookmarks: MutableList<Bookmark> = mutableListOf()
    private var cleanMobileUa: String = ""
    private var lastAppliedDesktopUa: Boolean = false
    private var lastAppliedBlockScripts: Boolean = false
    @Volatile
    private var lastDetectedVideoUrl: String = ""
    @Volatile
    private var lastDetectedVideoReferer: String = ""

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
        downloadStore = DownloadHistoryStore(this)
        audioBooster = AudioBoostController(this)
        bookmarks = prefs.loadBookmarks()
        lastAppliedDesktopUa = prefs.desktopUserAgent
        lastAppliedBlockScripts = prefs.blockScriptsEnabled

        bindViews()
        applyResponsiveLayout()
        setupToolbarListeners()
        setupCursor()
        applyAudioPreset(prefs.audioPreset)
        applyNightDimmer(prefs.nightDimmerEnabled)
        applyScreenPrivacyLock()
        renderQuickLaunchGrid()
        renderRecentStrip()
        updateShieldBadge()
        updateTabsBadge()

        // Load bundled 91K+ hosts immediately offline, then auto-refresh OISD Small every 24h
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
            if (vaultManager.isBlocklistStale() && prefs.customBlocklistUrl.startsWith("https://", true)) {
                val sync = vaultManager.downloadBlocklistUpdate(prefs.customBlocklistUrl)
                if (sync.success && extraFile.exists()) {
                    extraFile.inputStream().use { shieldEngine.loadDomainsFromStream(it) }
                    prefs.lastBlocklistSyncMs = System.currentTimeMillis()
                }
            }
            if (prefs.gpuOffloadEnabled) {
                val hosts = linkedSetOf(
                    ShieldEngine.extractHost(SearchEngines.byId(prefs.searchEngineId).queryPrefix),
                    "v3-cinemeta.strem.io",
                    "m.youtube.com"
                )
                bookmarks.take(4).forEach { hosts.add(ShieldEngine.extractHost(it.url)) }
                hosts.filterNotNull().forEach { h ->
                    try {
                        java.net.InetAddress.getByName(h)
                    } catch (_: Exception) {
                    }
                }
            }
            checkForUpdatesInBackground()
        }

        val intentUrl = intent?.dataString
        if (!intentUrl.isNullOrBlank() && shieldEngine.isAllowedNavigationScheme(intentUrl)) {
            tabManager.newTab(intentUrl)
            openUrlInActiveTab(intentUrl)
        } else if (prefs.startupRestoreSession) {
            val last = historyManager.recent(1).firstOrNull()?.url
            if (!last.isNullOrBlank() && shieldEngine.isAllowedNavigationScheme(last)) {
                openUrlInActiveTab(last)
            } else {
                showActiveTab()
            }
        } else {
            showActiveTab()
        }

        onBackPressedDispatcher.addCallback(
            this,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    navigateBack()
                }
            }
        )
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
        toolbar = findViewById(R.id.toolbar)
        webViewContainer = findViewById(R.id.webViewContainer)
        homeDashboard = findViewById(R.id.homeDashboard)
        fullscreenVideoContainer = findViewById(R.id.fullscreenVideoContainer)
        nightDimmerOverlay = findViewById(R.id.nightDimmerOverlay)
        downloadBar = findViewById(R.id.downloadBar)
        tvDownloadBarText = findViewById(R.id.tvDownloadBarText)
        findViewById<View>(R.id.btnDownloadBarOpen).setOnClickListener {
            downloadBar.visibility = View.GONE
            showDownloadsDialog()
        }
        cursorOverlay = findViewById(R.id.cursorOverlay)
        ivOmniboxIcon = findViewById(R.id.ivOmniboxIcon)
        urlBar = findViewById(R.id.urlBar)
        homeSearchBar = findViewById(R.id.homeSearchBar)
        progressBar = findViewById(R.id.progressBar)
        btnShields = findViewById(R.id.btnShields)
        ivShieldIcon = findViewById(R.id.ivShieldIcon)
        tvShieldCount = findViewById(R.id.tvShieldCount)
        btnTabs = findViewById(R.id.btnTabs)
        tvTabCount = findViewById(R.id.tvTabCount)
        btnCursor = findViewById(R.id.btnCursor)
        speedDialGrid = findViewById(R.id.speedDialGrid)
        recentSection = findViewById(R.id.recentSection)
        recentRow = findViewById(R.id.recentRow)
        tvHomeShieldStatus = findViewById(R.id.tvHomeShieldStatus)
    }

    private fun isTvDevice(): Boolean {
        val uiMode = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK
        return uiMode == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
    }

    private fun applyResponsiveLayout() {
        val widthDp = resources.configuration.screenWidthDp
        val isTv = isTvDevice()
        val stage = findViewById<View>(R.id.homeStageContainer)
        val stageParams = stage.layoutParams
        stageParams.width = if (widthDp >= 860) dp(780) else ViewGroup.LayoutParams.MATCH_PARENT
        stage.layoutParams = stageParams

        val cols = when {
            widthDp < 400 -> 3
            widthDp < 860 -> 4
            else -> 5
        }
        if (speedDialGrid.columnCount != cols) {
            speedDialGrid.columnCount = cols
        }

        // Responsive horizontal padding so phones aren't squished and TVs stay spacious
        val homeRoot = findViewById<View>(R.id.homeRootContent)
        val horizPad = when {
            widthDp < 540 -> dp(16)
            widthDp < 860 -> dp(32)
            else -> dp(48)
        }
        homeRoot.setPadding(horizPad, dp(22), horizPad, dp(28))

        // On compact portrait phones, keep toolbar spacious for the Omnibox and touch input
        val compact = widthDp < 540
        findViewById<View>(R.id.btnForward).visibility = if (compact) View.GONE else View.VISIBLE
        findViewById<View>(R.id.btnReload).visibility = if (compact) View.GONE else View.VISIBLE
        findViewById<View>(R.id.btnHome).visibility = if (compact) View.GONE else View.VISIBLE
        findViewById<View>(R.id.btnSettings).visibility = if (compact) View.GONE else View.VISIBLE
        btnCursor.visibility = if (isTv) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.tvFooterHint).visibility = View.GONE
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        applyResponsiveLayout()
        renderQuickLaunchGrid()
    }

    private fun setupToolbarListeners() {
        val back = findViewById<View>(R.id.btnBack)
        val fwd = findViewById<View>(R.id.btnForward)
        val reload = findViewById<View>(R.id.btnReload)
        val home = findViewById<View>(R.id.btnHome)
        val more = findViewById<View>(R.id.btnMore)
        val settings = findViewById<View>(R.id.btnSettings)
        val heroQr = findViewById<View>(R.id.btnHeroQr)
        val heroGo = findViewById<View>(R.id.btnHeroGo)
        val homeShield = findViewById<View>(R.id.btnHomeShieldBadge)

        listOf(back, fwd, reload, home, btnCursor, btnShields, btnTabs, more, settings, heroQr, heroGo, homeShield)
            .forEach { attachFocusMotion(it, 1.045f) }
        homeShield.setOnClickListener { clickFx(it); openSettings(SettingsActivity.SECTION_SHIELDS) }

        back.setOnClickListener { clickFx(it); navigateBack() }
        fwd.setOnClickListener {
            clickFx(it)
            if (webView?.canGoForward() == true) webView?.goForward()
        }
        reload.setOnClickListener {
            clickFx(it)
            if (currentPageUrl != TabSnapshot.HOME_URL) {
                webView?.reload()
            } else {
                renderQuickLaunchGrid()
                renderRecentStrip()
            }
        }
        home.setOnClickListener {
            clickFx(it)
            forgetClosedSiteIfNeeded(currentPageUrl, null)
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
        heroQr.setOnClickListener { clickFx(it); showQrBridgeDialog() }

        btnCursor.setOnClickListener { clickFx(it); toggleCursorMode() }
        btnShields.setOnClickListener { clickFx(it); showQuickShieldsDialog() }
        btnTabs.setOnClickListener { clickFx(it); showTabsDialog() }
        more.setOnClickListener { clickFx(it); showQuickMoreMenu() }
        settings.setOnClickListener { clickFx(it); openSettings(SettingsActivity.SECTION_GENERAL) }
    }

    private fun openSettings(section: String) {
        val host = ShieldEngine.extractHost(currentPageUrl) ?: ""
        startActivity(SettingsActivity.createIntent(this, section, host, currentPageUrl))
    }

    private fun attachFocusMotion(view: View, focusScale: Float = 1.035f) {
        view.setOnFocusChangeListener { v, hasFocus ->
            v.animate()
                .scaleX(if (hasFocus) focusScale else 1f)
                .scaleY(if (hasFocus) focusScale else 1f)
                .setDuration(140L)
                .setInterpolator(focusInterpolator)
                .start()
        }
    }

    private fun clickFx(view: View) {
        view.playSoundEffect(SoundEffectConstants.CLICK)
    }

    private fun applyNightDimmer(enabled: Boolean) {
        nightDimmerOverlay.visibility = if (enabled) View.VISIBLE else View.GONE
    }

    private fun applyAudioPreset(preset: AudioPreset) {
        audioBooster.applyPreset(preset)
    }

    private fun getMemorySnapshotMb(): Pair<Long, Long> {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return (mi.availMem / (1024L * 1024L)) to (mi.totalMem / (1024L * 1024L))
    }

    private fun boostRamNow() {
        val before = getMemorySnapshotMb().first
        webView?.clearCache(false)
        WebStorage.getInstance().deleteAllData()
        com.kyros.browser.nuvio.NuvioImageLoader.trimMemory()
        KyrosCacheManager.trimDiskCacheIfNeeded(this, CachePolicy.MINIMAL)
        System.gc()
        mainHandler.postDelayed({
            val after = getMemorySnapshotMb().first
            val delta = (after - before).coerceAtLeast(0L)
            Toast.makeText(
                this,
                if (delta > 0) "Memory optimized (+${delta} MB free)" else "Memory already optimal ($after MB free)",
                Toast.LENGTH_SHORT
            ).show()
        }, 280L)
    }

    // ─── Remote Cursor Setup ──────────────────────────────────────────────────────

    private fun setupCursor() {
        cursorOverlay.setSpeedMultiplier(prefs.cursorSpeed.multiplier)
        toolbar.post {
            if (toolbar.height > 0) {
                cursorOverlay.topEscapeZonePx = (toolbar.height + dp(18)).toFloat()
            }
        }
        cursorOverlay.listener = object : CursorOverlayView.Listener {
            override fun onEdgeScroll(dy: Int) {
                webView?.scrollBy(0, dy)
            }

            override fun onDispatchTouch(event: MotionEvent) {
                if (toolbar.visibility == View.VISIBLE && event.y < toolbar.height) {
                    toolbar.dispatchTouchEvent(event)
                    return
                }
                val wv = webView ?: return
                if (webViewContainer.visibility != View.VISIBLE) return
                val offsetY = toolbar.height + (if (progressBar.visibility == View.VISIBLE) progressBar.height else 0)
                val adjusted = MotionEvent.obtain(event)
                adjusted.offsetLocation(0f, -offsetY.toFloat())
                wv.dispatchTouchEvent(adjusted)
                adjusted.recycle()
            }

            override fun onDispatchHover(event: MotionEvent) {
                val wv = webView ?: return
                if (webViewContainer.visibility != View.VISIBLE) return
                val offsetY = toolbar.height + (if (progressBar.visibility == View.VISIBLE) progressBar.height else 0)
                val adjusted = MotionEvent.obtain(event)
                adjusted.offsetLocation(0f, -offsetY.toFloat())
                wv.dispatchGenericMotionEvent(adjusted)
                adjusted.recycle()
            }

            override fun onFocusToolbarRequested() {
                cursorOverlay.setCursorMode(false)
                findViewById<View>(R.id.btnHome).requestFocus()
            }

            override fun onCursorModeChanged(active: Boolean) {
                val color = ContextCompat.getColor(
                    this@MainActivity,
                    if (active) R.color.accent_ice else R.color.text_secondary
                )
                btnCursor.setColorFilter(color)
            }
        }
    }

    private fun toggleCursorMode() {
        if (webViewContainer.visibility != View.VISIBLE) {
            Toast.makeText(this, "Cursor is active while browsing pages", Toast.LENGTH_SHORT).show()
            return
        }
        val next = !cursorOverlay.cursorActive
        cursorOverlay.setCursorMode(next)
        Toast.makeText(this, if (next) "Remote cursor ON" else "Toolbar focus ON", Toast.LENGTH_SHORT).show()
    }

    // ─── WebView Engine (1 Live Instance Max for 1 GB RAM TVs) ────────────────────

    @Suppress("DEPRECATION")
    private fun ensureWebView(): WebView {
        webView?.let { return it }

        val wv = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(getColor(R.color.bg_obsidian))
            setLayerType(View.LAYER_TYPE_NONE, null)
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
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = false
                allowFileAccess = false
                allowContentAccess = false
                allowFileAccessFromFileURLs = false
                allowUniversalAccessFromFileURLs = false
                saveFormData = false
                safeBrowsingEnabled = prefs.safeBrowsingEnabled
                mixedContentMode = if (prefs.strictMixedContent) {
                    WebSettings.MIXED_CONTENT_NEVER_ALLOW
                } else {
                    WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                }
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
            setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
                handleDownloadRequest(url, userAgent, contentDisposition, mimetype)
            }
        }

        wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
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
            if (reqUrl.startsWith("https://", true)) {
                val lower = reqUrl.substringBefore('?').lowercase()
                if (lower.endsWith(".m3u8") || lower.endsWith(".mpd") || lower.endsWith(".mp4")) {
                    lastDetectedVideoUrl = reqUrl
                    lastDetectedVideoReferer = currentPageUrl
                }
            }
            return null
        }

        override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?
        ): Boolean {
            val rawUrl = request?.url?.toString() ?: return false
            if (!shieldEngine.isAllowedNavigationScheme(rawUrl)) return true
            if (shieldEngine.shouldBlockNavigation(rawUrl, currentPageUrl, request.isRedirect)) {
                throttledBadgeRefresh()
                Toast.makeText(this@MainActivity, "Blocked ad redirect", Toast.LENGTH_SHORT).show()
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
                  body{background:#09090B;color:#F4F4F5;font-family:sans-serif;padding:56px 24px;text-align:center}
                  .box{max-width:520px;margin:0 auto;background:#141419;border:1px solid #24242C;border-radius:20px;padding:32px}
                  h2{margin:0 0 10px;font-weight:600}p{color:#A1A1AA;line-height:1.55;font-size:14px}
                  .code{background:#1B1B22;color:#5B9BFF;padding:10px 14px;border-radius:10px;font-family:monospace;font-size:12px;margin:16px 0;border:1px solid #2A2A34}
                  a{display:inline-block;margin-top:14px;padding:11px 28px;border-radius:12px;background:#5B9BFF;color:#09090B;text-decoration:none;font-weight:600;font-size:14px}
                </style></head><body><div class="box">
                  <h2>Can't reach $host</h2>
                  <div class="code">$reason</div>
                  <p>The site may be blocked by your network or DNS, temporarily offline, or behind strict anti-bot protection.</p>
                  <a href="$safeRetry">Try again</a>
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
            Toast.makeText(this@MainActivity, "Blocked insecure SSL certificate on $host", Toast.LENGTH_LONG).show()
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
            super.onPageStarted(view, url, favicon)
            if (url == "about:blank") return
            currentPageUrl = url ?: TabSnapshot.HOME_URL
            lastDetectedVideoUrl = ""
            lastDetectedVideoReferer = ""
            shieldEngine.resetPageCounter()
            urlBar.setText(currentPageUrl)
            updateOmniboxIcon(currentPageUrl)
            progressBar.visibility = View.VISIBLE
            progressBar.progress = 15
            updateShieldBadge()
            injectSmoothVideoBoost(view)
        }

        override fun onPageCommitVisible(view: WebView?, url: String?) {
            super.onPageCommitVisible(view, url)
            if (url == "about:blank") return
            injectSmoothVideoBoost(view)
            injectPrivacyShims(view)
            injectCosmeticFilter(view)
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            if (url == "about:blank") {
                progressBar.visibility = View.GONE
                return
            }
            progressBar.visibility = View.GONE
            val finalUrl = url ?: currentPageUrl
            currentPageUrl = finalUrl
            updateOmniboxIcon(finalUrl)
            val pageTitle = view?.title?.takeIf { it.isNotBlank() } ?: finalUrl
            tabManager.updateActive(
                url = finalUrl,
                title = pageTitle,
                blockedCount = shieldEngine.currentPageBlocked.get()
            )
            historyManager.record(pageTitle, finalUrl, tabManager.activeTab.isPrivate)
            CookieManager.getInstance().flush()
            updateShieldBadge()
            updateTabsBadge()
            persistStats()

            val targetScroll = tabManager.activeTab.scrollY
            if (targetScroll > 0) {
                view?.postDelayed({ view.scrollTo(0, targetScroll) }, 180L)
            }
        }

        private var lastCrashUrl: String = ""
        private var lastCrashMs: Long = 0L

        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
            val recoverUrl = currentPageUrl
            destroyWebView()
            val now = System.currentTimeMillis()
            val repeatedCrash = recoverUrl == lastCrashUrl && (now - lastCrashMs) < 15_000L
            lastCrashUrl = recoverUrl
            lastCrashMs = now
            if (!repeatedCrash && recoverUrl != TabSnapshot.HOME_URL) {
                Toast.makeText(this@MainActivity, "Low memory recovery — reloading", Toast.LENGTH_SHORT).show()
                openUrlInActiveTab(recoverUrl)
            } else {
                Toast.makeText(
                    this@MainActivity,
                    "Page closed to protect TV memory",
                    Toast.LENGTH_LONG
                ).show()
                tabManager.updateActive(url = TabSnapshot.HOME_URL, title = "New Tab", scrollY = 0)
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
            toolbar.visibility = View.GONE
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            cursorOverlay.setCursorMode(false)
        }

        override fun onHideCustomView() {
            exitFullscreenVideo()
        }

        override fun onCreateWindow(
            view: WebView?,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: android.os.Message?
        ): Boolean {
            if (!isUserGesture) {
                shieldEngine.currentPageBlocked.incrementAndGet()
                shieldEngine.totalBlocked.incrementAndGet()
                throttledBadgeRefresh()
                return false
            }
            val hit = view?.hitTestResult
            val targetUrl = hit?.extra
            val isAnchor = hit?.type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                hit?.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
            if (isAnchor && !targetUrl.isNullOrBlank()) {
                if (!shieldEngine.isAllowedNavigationScheme(targetUrl) ||
                    (shieldEngine.blockPopupsEnabled && shieldEngine.shouldBlockNavigation(targetUrl, currentPageUrl, isRedirect = true))
                ) {
                    throttledBadgeRefresh()
                    return false
                }
                view.loadUrl(shieldEngine.sanitizeNavigationUrl(targetUrl))
                return false
            }
            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
            val popupHelper = WebView(this@MainActivity)
            popupHelper.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(pv: WebView?, req: WebResourceRequest?): Boolean {
                    val u = req?.url?.toString() ?: return true
                    if (!shieldEngine.isAllowedNavigationScheme(u) ||
                        (shieldEngine.blockPopupsEnabled && shieldEngine.shouldBlockNavigation(u, currentPageUrl, isRedirect = true))
                    ) {
                        throttledBadgeRefresh()
                    } else {
                        view?.loadUrl(shieldEngine.sanitizeNavigationUrl(u))
                    }
                    pv?.destroy()
                    return true
                }
            }
            popupHelper.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
                handleDownloadRequest(url, userAgent, contentDisposition, mimetype)
                popupHelper.destroy()
            }
            transport.webView = popupHelper
            resultMsg.sendToTarget()
            return true
        }
    }

    private fun exitFullscreenVideo() {
        val v = customVideoView ?: return
        fullscreenVideoContainer.removeView(v)
        fullscreenVideoContainer.visibility = View.GONE
        toolbar.visibility = View.VISIBLE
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
        if (view == null || prefs.blockScriptsEnabled || !shieldEngine.isSiteShieldsUp(currentPageUrl)) return
        if (ShieldEngine.isCloudflareVerificationUrl(currentPageUrl)) return
        if (shieldEngine.cosmeticFilterEnabled && !ShieldEngine.isYouTubeUrl(currentPageUrl)) {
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
        if (!prefs.forgetSiteOnClose || previousUrl == TabSnapshot.HOME_URL) return
        val prevHost = ShieldEngine.extractHost(previousUrl) ?: return
        val nextHost = ShieldEngine.extractHost(nextUrl)
        if (nextHost != null && ShieldEngine.isSameSite(prevHost, nextHost)) return
        try {
            WebStorage.getInstance().deleteOrigin("https://$prevHost")
            WebStorage.getInstance().deleteOrigin("http://$prevHost")
            CookieManager.getInstance().removeSessionCookies(null)
            CookieManager.getInstance().flush()
        } catch (_: Exception) {
        }
    }

    // ─── Navigation & Home Canvas ─────────────────────────────────────────────────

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
        val clean = shieldEngine.sanitizeNavigationUrl(rawUrl)
        if (!shieldEngine.isAllowedNavigationScheme(clean)) {
            Toast.makeText(this, "Blocked unsupported link scheme", Toast.LENGTH_SHORT).show()
            return
        }
        forgetClosedSiteIfNeeded(currentPageUrl, clean)
        currentPageUrl = clean
        tabManager.updateActive(url = clean, scrollY = 0)
        homeDashboard.visibility = View.GONE
        webViewContainer.visibility = View.VISIBLE
        urlBar.setText(clean)
        updateOmniboxIcon(clean)
        val wv = ensureWebView()
        wv.setLayerType(View.LAYER_TYPE_NONE, null)
        wv.settings.javaScriptEnabled = !prefs.blockScriptsEnabled
        wv.settings.textZoom = prefs.pageZoomPercent
        wv.loadUrl(clean)
        if (isTvDevice() && prefs.cursorEnabledByDefault) {
            cursorOverlay.setCursorMode(true)
        }
        updateTabsBadge()
    }

    private fun resetWebViewForTabSwitch() {
        webView?.let { wv ->
            wv.stopLoading()
            wv.loadUrl("about:blank")
            wv.clearHistory()
        }
    }

    private fun showActiveTab() {
        val tab = tabManager.activeTab
        if (tab.url == TabSnapshot.HOME_URL) {
            showDashboard()
        } else {
            resetWebViewForTabSwitch()
            openUrlInActiveTab(tab.url)
        }
    }

    private fun showDashboard() {
        currentPageUrl = TabSnapshot.HOME_URL
        cursorOverlay.setCursorMode(false)
        progressBar.visibility = View.GONE
        webViewContainer.visibility = View.GONE
        resetWebViewForTabSwitch()
        homeDashboard.visibility = View.VISIBLE
        urlBar.setText("")
        homeSearchBar.setText("")
        val engine = SearchEngines.byId(prefs.searchEngineId)
        homeSearchBar.hint = "Search ${engine.label} or enter an address…"
        updateOmniboxIcon(TabSnapshot.HOME_URL)
        renderRecentStrip()
        updateShieldBadge()
        updateTabsBadge()
        homeSearchBar.post { homeSearchBar.requestFocus() }
    }

    private fun updateOmniboxIcon(url: String) {
        val isHome = url == TabSnapshot.HOME_URL
        ivOmniboxIcon.setImageResource(if (isHome) R.drawable.ic_search else R.drawable.ic_lock)
        ivOmniboxIcon.setColorFilter(
            ContextCompat.getColor(
                this,
                if (!isHome && url.startsWith("https://", true)) R.color.status_emerald else R.color.text_muted
            )
        )
    }

    private fun throttledBadgeRefresh() {
        val now = System.currentTimeMillis()
        if (now - lastBadgeUpdateMs > 250L) {
            lastBadgeUpdateMs = now
            mainHandler.post { updateShieldBadge() }
        }
    }

    private fun updateShieldBadge() {
        val active = shieldEngine.shieldsEnabled && shieldEngine.isSiteShieldsUp(currentPageUrl)
        ivShieldIcon.setColorFilter(
            ContextCompat.getColor(this, if (active) R.color.accent_ice else R.color.text_muted)
        )
        if (prefs.showBlockedCountBadge) {
            tvShieldCount.visibility = View.VISIBLE
            tvShieldCount.text = shieldEngine.currentPageBlocked.get().toString()
        } else {
            tvShieldCount.visibility = View.GONE
        }
        val total = shieldEngine.totalBlocked.get()
        tvHomeShieldStatus.text = if (shieldEngine.shieldsEnabled) {
            "${shieldEngine.shieldLevel.label}  ·  $total blocked"
        } else {
            "Shields paused"
        }
    }

    private fun updateTabsBadge() {
        tvTabCount.text = tabManager.tabs.size.toString()
    }

    private fun persistStats() {
        prefs.totalBlocked = shieldEngine.totalBlocked.get()
    }

    // ─── Spacious 4×2 Home Quick Launch Grid ──────────────────────────────────────

    private fun applyTileBadgeTint(tile: View, accentColor: Int) {
        val bg = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            setColor(android.graphics.Color.argb(44, android.graphics.Color.red(accentColor), android.graphics.Color.green(accentColor), android.graphics.Color.blue(accentColor)))
            setStroke(dp(1), android.graphics.Color.argb(110, android.graphics.Color.red(accentColor), android.graphics.Color.green(accentColor), android.graphics.Color.blue(accentColor)))
        }
        tile.findViewById<View>(R.id.flTileIconBg)?.background = bg
    }

    private fun renderQuickLaunchGrid() {
        speedDialGrid.removeAllViews()
        val inflater = LayoutInflater.from(this)
        val gap = dp(6)

        // Built-in clean Nuvio streaming hub tile
        val nuvioColor = ContextCompat.getColor(this, R.color.kyros_violet)
        val nuvioTile = inflater.inflate(R.layout.item_home_tile, speedDialGrid, false)
        applyTileBadgeTint(nuvioTile, nuvioColor)
        nuvioTile.findViewById<ImageView>(R.id.ivTileIcon).apply {
            setImageResource(R.drawable.ic_video)
            setColorFilter(nuvioColor)
        }
        nuvioTile.findViewById<TextView>(R.id.tvTileTitle).text = "Nuvio"
        nuvioTile.findViewById<TextView>(R.id.tvTileSubtitle).text = "Media hub"
        nuvioTile.layoutParams = GridLayout.LayoutParams().apply {
            width = 0
            columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
            setMargins(gap, gap, gap, gap)
        }
        attachFocusMotion(nuvioTile, 1.035f)
        nuvioTile.setOnClickListener {
            clickFx(it)
            startActivity(Intent(this, com.kyros.browser.nuvio.NuvioActivity::class.java))
        }
        speedDialGrid.addView(nuvioTile)

        bookmarks.forEachIndexed { idx, bm ->
            val host = ShieldEngine.extractHost(bm.url)?.removePrefix("www.") ?: bm.url
            val tile = inflater.inflate(R.layout.item_home_tile, speedDialGrid, false)
            val icon = tile.findViewById<ImageView>(R.id.ivTileIcon)
            val accent = parseColorSafe(bm.accentHex)
            applyTileBadgeTint(tile, accent)
            tile.findViewById<TextView>(R.id.tvTileTitle).text = bm.title
            tile.findViewById<TextView>(R.id.tvTileSubtitle).text = host
            icon.setImageResource(pickSiteIcon(host))
            icon.setColorFilter(accent)
            tile.layoutParams = GridLayout.LayoutParams().apply {
                width = 0
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(gap, gap, gap, gap)
            }
            attachFocusMotion(tile, 1.035f)
            tile.setOnClickListener { clickFx(it); openUrlInActiveTab(bm.url) }
            tile.setOnLongClickListener {
                confirmRemoveBookmark(idx)
                true
            }
            speedDialGrid.addView(tile)
        }

        // Utility tile: History
        val histColor = ContextCompat.getColor(this, R.color.status_emerald)
        val histTile = inflater.inflate(R.layout.item_home_tile, speedDialGrid, false)
        applyTileBadgeTint(histTile, histColor)
        histTile.findViewById<ImageView>(R.id.ivTileIcon).apply {
            setImageResource(R.drawable.ic_history)
            setColorFilter(histColor)
        }
        histTile.findViewById<TextView>(R.id.tvTileTitle).text = "History"
        histTile.findViewById<TextView>(R.id.tvTileSubtitle).text = "Recent visits"
        histTile.layoutParams = GridLayout.LayoutParams().apply {
            width = 0
            columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
            setMargins(gap, gap, gap, gap)
        }
        attachFocusMotion(histTile, 1.035f)
        histTile.setOnClickListener { clickFx(it); showHistoryDialog() }
        speedDialGrid.addView(histTile)

        // Utility tile: Add Site
        val addColor = ContextCompat.getColor(this, R.color.accent_ice)
        val addTile = inflater.inflate(R.layout.item_home_tile, speedDialGrid, false)
        applyTileBadgeTint(addTile, addColor)
        addTile.findViewById<ImageView>(R.id.ivTileIcon).apply {
            setImageResource(R.drawable.ic_plus)
            setColorFilter(addColor)
        }
        addTile.findViewById<TextView>(R.id.tvTileTitle).text = "Add Site"
        addTile.findViewById<TextView>(R.id.tvTileSubtitle).text = "Pin shortcut"
        addTile.layoutParams = GridLayout.LayoutParams().apply {
            width = 0
            columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
            setMargins(gap, gap, gap, gap)
        }
        attachFocusMotion(addTile, 1.035f)
        addTile.setOnClickListener { clickFx(it); showAddBookmarkDialog() }
        speedDialGrid.addView(addTile)
    }

    private fun pickSiteIcon(host: String): Int = when {
        host.contains("music.youtube") -> R.drawable.ic_music
        host.contains("youtube") || host.contains("dailymotion") || host.contains("vimeo") -> R.drawable.ic_play
        host.contains("wikipedia") -> R.drawable.ic_book
        host.contains("archive.org") -> R.drawable.ic_archive
        host.contains("google") || host.contains("duckduckgo") || host.contains("startpage") -> R.drawable.ic_search
        else -> R.drawable.ic_globe
    }

    private fun renderRecentStrip() {
        val recent = historyManager.recent(8)
        if (recent.isEmpty()) {
            recentSection.visibility = View.GONE
            return
        }
        recentSection.visibility = View.VISIBLE
        recentRow.removeAllViews()
        val inflater = LayoutInflater.from(this)
        recent.forEach { entry ->
            val chip = inflater.inflate(R.layout.item_recent_chip, recentRow, false)
            chip.findViewById<TextView>(R.id.tvRecentTitle).text =
                entry.title.ifBlank { ShieldEngine.extractHost(entry.url) ?: entry.url }
            attachFocusMotion(chip, 1.03f)
            chip.setOnClickListener { clickFx(it); openUrlInActiveTab(entry.url) }
            recentRow.addView(chip)
        }
    }

    // ─── Sleek Card Popovers (Shields, Quick Tools, Tabs) ─────────────────────────

    private fun showQuickShieldsDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_shields_quick, null)
        val dialog = AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setView(view)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val siteHost = ShieldEngine.extractHost(currentPageUrl)
        val tvHost = view.findViewById<TextView>(R.id.tvQuickHost)
        val tvSummary = view.findViewById<TextView>(R.id.tvQuickBlockedSummary)
        val swSite = view.findViewById<SwitchMaterial>(R.id.swQuickSiteShield)
        val ivIcon = view.findViewById<ImageView>(R.id.ivQuickShieldIcon)
        val tvLevel = view.findViewById<TextView>(R.id.tvQuickLevel)
        val tvCookies = view.findViewById<TextView>(R.id.tvQuickCookies)

        val refreshState = {
            val isUp = if (siteHost != null) shieldEngine.isSiteShieldsUp(siteHost) else shieldEngine.shieldsEnabled
            tvHost.text = siteHost ?: "Kyros Shields"
            tvSummary.text = "${shieldEngine.currentPageBlocked.get()} blocked here  ·  ${shieldEngine.totalBlocked.get()} total"
            swSite.isChecked = isUp
            ivIcon.setColorFilter(
                ContextCompat.getColor(this, if (isUp) R.color.accent_ice else R.color.text_muted)
            )
            tvLevel.text = shieldEngine.shieldLevel.label
            tvCookies.text = when (shieldEngine.cookieMode) {
                CookieMode.BLOCK_THIRD_PARTY -> "3rd-party"
                CookieMode.BLOCK_ALL -> "Block all"
                CookieMode.ALLOW_ALL -> "Allow all"
            }
            updateShieldBadge()
        }
        refreshState()

        swSite.setOnCheckedChangeListener { _, checked ->
            if (siteHost != null) {
                if (shieldEngine.isSiteShieldsUp(siteHost) != checked) {
                    shieldEngine.toggleSiteShields(siteHost)
                    prefs.allowlistedHosts = shieldEngine.getAllowlistedHosts()
                }
            } else {
                shieldEngine.shieldsEnabled = checked
                prefs.shieldsEnabled = checked
            }
            webView?.let { wv ->
                if (!checked) CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
                else applyCookiePolicy(wv)
            }
            refreshState()
        }

        view.findViewById<View>(R.id.rowQuickLevel).setOnClickListener {
            val next = when (shieldEngine.shieldLevel) {
                ShieldLevel.AGGRESSIVE -> ShieldLevel.STANDARD
                ShieldLevel.STANDARD -> ShieldLevel.DISABLED
                ShieldLevel.DISABLED -> ShieldLevel.AGGRESSIVE
            }
            shieldEngine.shieldLevel = next
            prefs.shieldLevel = next
            shieldEngine.shieldsEnabled = next != ShieldLevel.DISABLED
            prefs.shieldsEnabled = next != ShieldLevel.DISABLED
            refreshState()
        }

        view.findViewById<View>(R.id.rowQuickCookies).setOnClickListener {
            val next = when (shieldEngine.cookieMode) {
                CookieMode.BLOCK_THIRD_PARTY -> CookieMode.BLOCK_ALL
                CookieMode.BLOCK_ALL -> CookieMode.ALLOW_ALL
                CookieMode.ALLOW_ALL -> CookieMode.BLOCK_THIRD_PARTY
            }
            shieldEngine.cookieMode = next
            prefs.cookieMode = next
            applyCookiePolicy(webView)
            refreshState()
        }

        view.findViewById<View>(R.id.btnQuickReport).setOnClickListener {
            dialog.dismiss()
            openSettings(SettingsActivity.SECTION_SHIELDS)
        }
        view.findViewById<View>(R.id.btnQuickAllSettings).setOnClickListener {
            dialog.dismiss()
            openSettings(SettingsActivity.SECTION_SHIELDS)
        }

        dialog.setOnDismissListener {
            if (currentPageUrl != TabSnapshot.HOME_URL) webView?.reload()
        }
        dialog.show()
    }

    private fun showQuickMoreMenu() {
        val view = layoutInflater.inflate(R.layout.dialog_more_menu, null)
        val dialog = AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setView(view)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val (freeMb, totalMb) = getMemorySnapshotMb()
        view.findViewById<TextView>(R.id.tvMenuRamBadge).text = "$freeMb / $totalMb MB free"

        val grid = view.findViewById<GridLayout>(R.id.moreMenuGrid)
        data class QuickAction(val iconRes: Int, val label: String, val colorRes: Int, val handler: () -> Unit)
        val actions = listOf(
            QuickAction(R.drawable.ic_video, "Nuvio Hub", R.color.kyros_violet) {
                startActivity(Intent(this, com.kyros.browser.nuvio.NuvioActivity::class.java))
            },
            QuickAction(R.drawable.ic_play, "Pull Video", R.color.kyros_violet) {
                val streamUrl = lastDetectedVideoUrl
                if (streamUrl.isBlank()) {
                    Toast.makeText(this, "Start playing a video on the page first", Toast.LENGTH_SHORT).show()
                } else {
                    val title = webView?.title?.takeIf { it.isNotBlank() } ?: "Web Video"
                    val headers = if (lastDetectedVideoReferer.startsWith("https://", true)) {
                        mapOf("Referer" to lastDetectedVideoReferer)
                    } else emptyMap()
                    startActivity(
                        com.kyros.browser.nuvio.NuvioPlayerActivity.createIntent(
                            this,
                            id = streamUrl.hashCode().toString(),
                            type = "movie",
                            title = title,
                            posterUrl = "",
                            streamUrl = streamUrl,
                            requestHeaders = headers
                        )
                    )
                }
            },
            QuickAction(R.drawable.ic_incognito, "Private Tab", R.color.status_emerald) {
                tabManager.newTab(TabSnapshot.HOME_URL, isPrivate = true)
                showDashboard()
                Toast.makeText(this, "Private tab opened", Toast.LENGTH_SHORT).show()
            },
            QuickAction(R.drawable.ic_desktop, if (prefs.desktopUserAgent) "Mobile Site" else "Desktop Site", R.color.accent_ice) {
                prefs.desktopUserAgent = !prefs.desktopUserAgent
                webView?.let { wv ->
                    wv.settings.userAgentString = if (prefs.desktopUserAgent) DESKTOP_UA else cleanMobileUa
                    if (currentPageUrl != TabSnapshot.HOME_URL) wv.reload()
                }
                Toast.makeText(this, if (prefs.desktopUserAgent) "Desktop mode on" else "Mobile mode on", Toast.LENGTH_SHORT).show()
            },
            QuickAction(R.drawable.ic_bolt, "Boost RAM", R.color.status_amber) { boostRamNow() },
            QuickAction(R.drawable.ic_shield_check, "Security", R.color.status_emerald) { openSettings(SettingsActivity.SECTION_SHIELDS) },
            QuickAction(R.drawable.ic_find, "Find on Page", R.color.accent_ice) { showFindOnPageDialog() },
            QuickAction(R.drawable.ic_qr, "Phone QR", R.color.kyros_violet) { showQrBridgeDialog() },
            QuickAction(R.drawable.ic_cursor, if (cursorOverlay.cursorActive) "Cursor Off" else "Cursor On", R.color.accent_ice) { toggleCursorMode() },
            QuickAction(R.drawable.ic_volume, "Audio & Video", R.color.kyros_coral) { openSettings(SettingsActivity.SECTION_MEDIA) },
            QuickAction(R.drawable.ic_moon, if (prefs.nightDimmerEnabled) "Tint Off" else "Night Tint", R.color.status_amber) {
                prefs.nightDimmerEnabled = !prefs.nightDimmerEnabled
                applyNightDimmer(prefs.nightDimmerEnabled)
            },
            QuickAction(R.drawable.ic_save, "Save Offline", R.color.accent_ice) { saveCurrentPageOffline() },
            QuickAction(R.drawable.ic_archive, "Downloads", R.color.accent_ice) { showDownloadsDialog() },
            QuickAction(R.drawable.ic_cloud, "Cloud Vault", R.color.accent_ice) { openSettings(SettingsActivity.SECTION_VAULT) },
            QuickAction(R.drawable.ic_history, "History & RAM", R.color.kyros_coral) { openSettings(SettingsActivity.SECTION_DATA) },
            QuickAction(R.drawable.ic_external, "External Player", R.color.kyros_coral) { openInExternalPlayer() },
            QuickAction(R.drawable.ic_settings, "All Settings", R.color.accent_ice) { openSettings(SettingsActivity.SECTION_GENERAL) }
        )

        val inflater = LayoutInflater.from(this)
        val gap = dp(4)
        actions.forEach { action ->
            val card = inflater.inflate(R.layout.item_menu_action, grid, false)
            card.layoutParams = GridLayout.LayoutParams().apply {
                width = 0
                height = dp(76)
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(gap, gap, gap, gap)
            }
            val iv = card.findViewById<ImageView>(R.id.ivActionIcon)
            iv.setImageResource(action.iconRes)
            iv.setColorFilter(ContextCompat.getColor(this, action.colorRes))
            card.findViewById<TextView>(R.id.tvActionLabel).text = action.label
            attachFocusMotion(card, 1.04f)
            card.setOnClickListener {
                clickFx(it)
                dialog.dismiss()
                action.handler()
            }
            grid.addView(card)
        }
        dialog.show()
    }

    private fun showTabsDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_tabs, null)
        val dialog = AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setView(view)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val list = view.findViewById<LinearLayout>(R.id.tabsListContainer)
        val header = view.findViewById<TextView>(R.id.tvTabsHeader)
        header.text = "Tabs  (${tabManager.tabs.size})"

        val inflater = LayoutInflater.from(this)
        tabManager.tabs.forEachIndexed { idx, tab ->
            val card = inflater.inflate(R.layout.item_tab_card, list, false)
            val isActive = idx == tabManager.activeIndex
            val host = if (tab.url == TabSnapshot.HOME_URL) "Home" else (ShieldEngine.extractHost(tab.url) ?: tab.url)
            card.findViewById<ImageView>(R.id.ivTabIcon).apply {
                setImageResource(if (tab.isPrivate) R.drawable.ic_incognito else R.drawable.ic_globe)
                setColorFilter(ContextCompat.getColor(this@MainActivity, if (isActive) R.color.accent_ice else R.color.text_muted))
            }
            card.findViewById<TextView>(R.id.tvTabTitle).text = tab.title.ifBlank { host }
            card.findViewById<TextView>(R.id.tvTabHost).text = if (tab.isPrivate) "Private  ·  $host" else host
            card.findViewById<TextView>(R.id.tvTabBadge).visibility = if (isActive) View.VISIBLE else View.GONE
            attachFocusMotion(card, 1.02f)
            card.setOnClickListener {
                dialog.dismiss()
                webView?.let { tabManager.updateActive(scrollY = it.scrollY) }
                if (idx != tabManager.activeIndex) {
                    resetWebViewForTabSwitch()
                    tabManager.switchTo(idx)
                    showActiveTab()
                }
            }
            card.findViewById<View>(R.id.btnCloseTab).setOnClickListener {
                dialog.dismiss()
                resetWebViewForTabSwitch()
                tabManager.closeTab(idx)
                showActiveTab()
            }
            list.addView(card)
        }

        view.findViewById<View>(R.id.btnNewNormalTab).setOnClickListener {
            dialog.dismiss()
            tabManager.newTab(TabSnapshot.HOME_URL, isPrivate = false)
            showDashboard()
        }
        view.findViewById<View>(R.id.btnNewPrivateTab).setOnClickListener {
            dialog.dismiss()
            tabManager.newTab(TabSnapshot.HOME_URL, isPrivate = true)
            showDashboard()
            Toast.makeText(this, "Private tab opened", Toast.LENGTH_SHORT).show()
        }
        dialog.show()
    }

    // ─── Focused Utility Dialogs ──────────────────────────────────────────────────

    private fun showHistoryDialog() {
        val entries = historyManager.recent(30)
        if (entries.isEmpty()) {
            Toast.makeText(this, "No browsing history yet", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = entries.map { "${it.title.take(36)}\n${ShieldEngine.extractHost(it.url) ?: it.url}" }.toTypedArray()
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Browsing History")
            .setItems(labels) { _, which -> openUrlInActiveTab(entries[which].url) }
            .setNeutralButton("Clear All") { _, _ ->
                historyManager.clear()
                renderRecentStrip()
                Toast.makeText(this, "History cleared", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showFindOnPageDialog() {
        val wv = webView
        if (wv == null || webViewContainer.visibility != View.VISIBLE) {
            Toast.makeText(this, "Open a webpage first", Toast.LENGTH_SHORT).show()
            return
        }
        val input = EditText(this).apply {
            hint = "Search text on page…"
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(context, R.color.text_muted))
            setPadding(dp(18), dp(14), dp(18), dp(14))
        }
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Find on Page")
            .setView(input)
            .setPositiveButton("Find") { _, _ ->
                val q = input.text.toString().trim()
                if (q.isNotEmpty()) wv.findAllAsync(q)
            }
            .setNeutralButton("Next") { _, _ -> wv.findNext(true) }
            .setNegativeButton("Clear") { _, _ -> wv.clearMatches() }
            .show()
    }

    private fun showQrBridgeDialog() {
        phoneBridge?.stop()
        val server = PhoneBridgeServer { incoming ->
            mainHandler.post {
                Toast.makeText(this, "Opening link from phone…", Toast.LENGTH_SHORT).show()
                openInput(incoming)
            }
        }
        val url = server.start()
        if (url == null) {
            Toast.makeText(this, "Connect TV to Wi-Fi first to use Phone QR", Toast.LENGTH_LONG).show()
            return
        }
        phoneBridge = server

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(20), dp(24), dp(16))
            addView(ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(210), dp(210))
                setImageBitmap(PhoneBridgeServer.generateQrBitmap(url, 420))
            })
            addView(TextView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) }
                text = "LAN-only  ·  128-bit token  ·  Expires in 5 min\n$url"
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                textSize = 12f
            })
        }
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Send Link from Phone")
            .setView(box)
            .setNegativeButton("Close", null)
            .setOnDismissListener {
                phoneBridge?.stop()
                phoneBridge = null
            }
            .show()
    }

    private fun saveCurrentPageOffline() {
        val wv = webView
        if (wv == null || currentPageUrl == TabSnapshot.HOME_URL) {
            Toast.makeText(this, "Open a webpage first to save offline", Toast.LENGTH_SHORT).show()
            return
        }
        val out = vaultManager.buildOfflineArchiveFile(wv.title ?: "page")
        wv.saveWebArchive(out.absolutePath, false) { saved ->
            if (saved != null && vaultManager.isCloudConfigured() && prefs.autoCloudSync) {
                ioExecutor.execute {
                    val res = vaultManager.uploadFileToWebDav(out)
                    mainHandler.post {
                        Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
                    }
                }
            } else {
                mainHandler.post {
                    Toast.makeText(
                        this,
                        if (saved != null) "Saved offline to Device Vault" else "Failed to save archive",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun openInExternalPlayer() {
        if (currentPageUrl == TabSnapshot.HOME_URL) {
            Toast.makeText(this, "Open a video page first", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(currentPageUrl)))
        } catch (_: Exception) {
            Toast.makeText(this, "No external video app available", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showAddBookmarkDialog() {
        val titleIn = EditText(this).apply {
            hint = "Site name"
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(context, R.color.text_muted))
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val urlIn = EditText(this).apply {
            hint = "https://example.com"
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(context, R.color.text_muted))
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(4))
            addView(titleIn)
            addView(urlIn)
        }
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Pin Quick Launch Site")
            .setView(box)
            .setPositiveButton("Pin") { _, _ ->
                val rawUrl = urlIn.text.toString().trim()
                val name = titleIn.text.toString().trim().ifEmpty { rawUrl }
                val finalUrl = if (rawUrl.startsWith("http://", true) || rawUrl.startsWith("https://", true)) {
                    rawUrl
                } else {
                    "https://$rawUrl"
                }
                if (rawUrl.isNotEmpty() && shieldEngine.isAllowedNavigationScheme(finalUrl)) {
                    bookmarks.add(Bookmark(name, finalUrl, "#5B9BFF"))
                    prefs.saveBookmarks(bookmarks)
                    renderQuickLaunchGrid()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmRemoveBookmark(index: Int) {
        val target = bookmarks.getOrNull(index) ?: return
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Remove ${target.title}?")
            .setPositiveButton("Remove") { _, _ ->
                bookmarks.removeAt(index)
                prefs.saveBookmarks(bookmarks)
                renderQuickLaunchGrid()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ─── Keys & Lifecycle ─────────────────────────────────────────────────────────

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_UP) {
            toggleCursorMode()
            return true
        }
        if (webViewContainer.visibility == View.VISIBLE) {
            if (!cursorOverlay.cursorActive &&
                event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN &&
                event.action == KeyEvent.ACTION_DOWN &&
                event.repeatCount == 0 &&
                toolbar.hasFocus() &&
                prefs.cursorEnabledByDefault
            ) {
                cursorOverlay.setCursorMode(true)
                return true
            }
            if (cursorOverlay.cursorActive && cursorOverlay.handleKeyEvent(event)) {
                return true
            }
        } else if (cursorOverlay.cursorActive) {
            cursorOverlay.setCursorMode(false)
        }
        return super.dispatchKeyEvent(event)
    }

    private fun navigateBack() {
        if (customVideoView != null) {
            exitFullscreenVideo()
            return
        }
        if (webViewContainer.visibility == View.VISIBLE && webView?.canGoBack() == true) {
            webView?.goBack()
            return
        }
        if (webViewContainer.visibility == View.VISIBLE) {
            forgetClosedSiteIfNeeded(currentPageUrl, null)
            tabManager.updateActive(url = TabSnapshot.HOME_URL, title = "New Tab", scrollY = 0)
            showDashboard()
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastBackPressMs < 2000L) {
            finish()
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

    private fun applyScreenPrivacyLock() {
        if (prefs.screenPrivacyLock) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun handleDownloadRequest(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        if (url.startsWith("data:", ignoreCase = true)) {
            saveDataUriDownload(url, mimeType)
            return
        }
        if (url.startsWith("blob:", ignoreCase = true)) {
            Toast.makeText(
                this,
                "Blob downloads are not supported directly — use a direct HTTPS link",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (!url.startsWith("https://", ignoreCase = true)) {
            Toast.makeText(
                this,
                "Blocked insecure HTTP download for safety",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val guessed = android.webkit.URLUtil.guessFileName(url, contentDisposition, mimeType)
            .lowercase(java.util.Locale.US)
        val pathOnly = url.substringBefore('?').lowercase(java.util.Locale.US)
        val riskyExt = listOf(".apk", ".exe", ".msi", ".bat", ".sh", ".scr", ".cmd")
        if (prefs.blockDangerousDownloads && riskyExt.any { guessed.endsWith(it) || pathOnly.endsWith(it) }) {
            AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                .setTitle("Download Guard")
                .setMessage("This file looks like an installer or executable. Only download from sources you trust:\n\n$url")
                .setPositiveButton("Download Anyway") { _, _ ->
                    startSecureDownload(url, userAgent, contentDisposition, mimeType)
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        startSecureDownload(url, userAgent, contentDisposition, mimeType)
    }

    private fun saveDataUriDownload(dataUri: String, mimeType: String?) {
        try {
            val comma = dataUri.indexOf(',')
            if (comma <= 5) return
            val header = dataUri.substring(5, comma)
            val payload = dataUri.substring(comma + 1)
            val bytes = if (header.contains(";base64", ignoreCase = true)) {
                android.util.Base64.decode(payload, android.util.Base64.DEFAULT)
            } else {
                android.net.Uri.decode(payload).toByteArray(Charsets.UTF_8)
            }
            val ext = android.webkit.MimeTypeMap.getSingleton()
                .getExtensionFromMimeType(mimeType ?: header.substringBefore(';')) ?: "bin"
            val fileName = "kyros_${System.currentTimeMillis()}.$ext"
            val dir = getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) ?: filesDir
            dir.mkdirs()
            java.io.File(dir, fileName).writeBytes(bytes)
            Toast.makeText(this, "Saved $fileName", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Download failed: ${e.message ?: "Error"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun startSecureDownload(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        val fileName = android.webkit.URLUtil.guessFileName(url, contentDisposition, mimeType)
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .take(80)
            .ifBlank { "kyros_download_${System.currentTimeMillis()}" }
        try {
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
            val buildReq = { usePublicDir: Boolean ->
                android.app.DownloadManager.Request(Uri.parse(url)).apply {
                    setTitle(fileName)
                    setDescription("Kyros Browser Download")
                    if (!mimeType.isNullOrBlank()) setMimeType(mimeType)
                    if (!userAgent.isNullOrBlank()) addRequestHeader("User-Agent", userAgent)
                    val cookies = CookieManager.getInstance().getCookie(url)
                    if (!cookies.isNullOrBlank()) addRequestHeader("Cookie", cookies)
                    setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    if (usePublicDir) {
                        setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, fileName)
                    } else {
                        setDestinationInExternalFilesDir(this@MainActivity, android.os.Environment.DIRECTORY_DOWNLOADS, fileName)
                    }
                }
            }
            val id = try {
                dm.enqueue(buildReq(true))
            } catch (_: SecurityException) {
                dm.enqueue(buildReq(false))
            } catch (_: IllegalStateException) {
                dm.enqueue(buildReq(false))
            }
            downloadStore.add(DownloadEntry(id, fileName, url, mimeType ?: "*/*"))
            tvDownloadBarText.text = "Downloading $fileName"
            downloadBar.visibility = View.VISIBLE
            Toast.makeText(this, "Downloading $fileName…", Toast.LENGTH_SHORT).show()
            mainHandler.removeCallbacks(hideDownloadBarRunnable)
            mainHandler.postDelayed(hideDownloadBarRunnable, 6500L)
        } catch (e: Exception) {
            Toast.makeText(this, "Download failed: ${e.message ?: "Error"}", Toast.LENGTH_LONG).show()
        }
    }

    private fun checkForUpdatesInBackground() {
        val latest = AppUpdater.fetchLatestRelease() ?: return
        val current = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }
        if (!AppUpdater.isNewerVersion(latest.versionName, current)) return
        mainHandler.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                .setTitle("Kyros Update Ready: ${latest.tagName}")
                .setMessage("A newer version of Kyros Browser is available (current: v$current). Update in-place now?")
                .setPositiveButton("Update Now") { _, _ ->
                    if (!AppUpdater.checkCanInstallPackages(this)) return@setPositiveButton
                    tvDownloadBarText.text = "Downloading update ${latest.tagName}…"
                    downloadBar.visibility = View.VISIBLE
                    ioExecutor.execute {
                        val res = AppUpdater.downloadApk(this, latest) { pct ->
                            mainHandler.post {
                                tvDownloadBarText.text = "Downloading ${latest.tagName} ($pct%)"
                            }
                        }
                        mainHandler.post {
                            downloadBar.visibility = View.GONE
                            if (isFinishing || isDestroyed) return@post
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
        }, 2500L)
    }

    private val hideDownloadBarRunnable = Runnable {
        downloadBar.visibility = View.GONE
    }

    private fun showDownloadsDialog() {
        val entries = downloadStore.all()
        if (entries.isEmpty()) {
            AlertDialog.Builder(this, R.style.KyrosDialogTheme)
                .setTitle("Downloads")
                .setMessage("No downloads yet. Tap any HTTPS download link on a website to save it to your TV's Downloads folder.")
                .setPositiveButton("Open System Downloads") { _, _ ->
                    try {
                        startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS))
                    } catch (_: Exception) {
                    }
                }
                .setNegativeButton("Close", null)
                .show()
            return
        }
        val dm = getSystemService(Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
        val labels = entries.map { entry ->
            val q = android.app.DownloadManager.Query().setFilterById(entry.downloadId)
            val statusStr = try {
                dm.query(q)?.use { c ->
                    if (c.moveToFirst()) {
                        val st = c.getInt(c.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_STATUS))
                        when (st) {
                            android.app.DownloadManager.STATUS_SUCCESSFUL -> "Completed"
                            android.app.DownloadManager.STATUS_FAILED -> "Failed"
                            android.app.DownloadManager.STATUS_PAUSED -> "Paused"
                            else -> "Downloading…"
                        }
                    } else "Saved"
                } ?: "Saved"
            } catch (_: Exception) {
                "Saved"
            }
            "${entry.fileName}\n$statusStr  ·  ${ShieldEngine.extractHost(entry.url) ?: entry.url}"
        }.toTypedArray()

        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Downloads (${entries.size})")
            .setItems(labels) { _, which ->
                val target = entries[which]
                try {
                    val uri = dm.getUriForDownloadedFile(target.downloadId)
                    if (uri != null) {
                        val open = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, target.mimeType)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(open)
                    } else {
                        startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS))
                    }
                } catch (_: Exception) {
                    try {
                        startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS))
                    } catch (_: Exception) {
                        Toast.makeText(this, "No app available to open ${target.fileName}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setPositiveButton("System Folder") { _, _ ->
                try {
                    startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS))
                } catch (_: Exception) {
                }
            }
            .setNeutralButton("Clear List") { _, _ ->
                downloadStore.clear()
                Toast.makeText(this, "Download history cleared", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        syncShieldSettingsFromPrefs()
        applyScreenPrivacyLock()
        cursorOverlay.setSpeedMultiplier(prefs.cursorSpeed.multiplier)
        applyNightDimmer(prefs.nightDimmerEnabled)
        applyAudioPreset(prefs.audioPreset)
        if (!prefs.cursorEnabledByDefault && cursorOverlay.cursorActive) {
            cursorOverlay.setCursorMode(false)
        }
        val needReload = (prefs.desktopUserAgent != lastAppliedDesktopUa) ||
            (prefs.blockScriptsEnabled != lastAppliedBlockScripts)
        lastAppliedDesktopUa = prefs.desktopUserAgent
        lastAppliedBlockScripts = prefs.blockScriptsEnabled

        webView?.let { wv ->
            wv.settings.javaScriptEnabled = !prefs.blockScriptsEnabled
            wv.settings.safeBrowsingEnabled = prefs.safeBrowsingEnabled
            wv.settings.mixedContentMode = if (prefs.strictMixedContent) {
                WebSettings.MIXED_CONTENT_NEVER_ALLOW
            } else {
                WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            }
            wv.settings.textZoom = prefs.pageZoomPercent
            wv.settings.userAgentString = if (prefs.desktopUserAgent) DESKTOP_UA else cleanMobileUa.ifEmpty { MOBILE_UA }
            applyCookiePolicy(wv)
            if (needReload && webViewContainer.visibility == View.VISIBLE && currentPageUrl != TabSnapshot.HOME_URL) {
                wv.reload()
            }
        }
        updateShieldBadge()
        webView?.resumeTimers()
        webView?.onResume()
        if (homeDashboard.visibility == View.VISIBLE) {
            renderRecentStrip()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (prefs.ramSaverEnabled && level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE) {
            com.kyros.browser.nuvio.NuvioImageLoader.trimMemory()
            KyrosCacheManager.trimDiskCacheIfNeeded(this, CachePolicy.MINIMAL)
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            webView?.clearCache(false)
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && webViewContainer.visibility != View.VISIBLE) {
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
        Color.parseColor("#5B9BFF")
    }

    companion object {
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 11; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }
}
