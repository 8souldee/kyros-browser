package com.kyros.browser

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.http.SslError
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: PreferencesStore
    private lateinit var shieldEngine: ShieldEngine
    private lateinit var tabManager: TabManager
    private lateinit var vaultManager: CloudVaultManager

    private lateinit var webViewContainer: FrameLayout
    private lateinit var homeDashboard: ScrollView
    private lateinit var fullscreenVideoContainer: FrameLayout
    private lateinit var cursorOverlay: CursorOverlayView
    private lateinit var urlBar: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var btnShields: TextView
    private lateinit var btnCursor: TextView
    private lateinit var btnTabs: TextView
    private lateinit var speedDialGrid: GridLayout
    private lateinit var tvStatBlocked: TextView
    private lateinit var tvStatBandwidth: TextView
    private lateinit var tvStatTime: TextView
    private lateinit var tvStatVault: TextView
    private lateinit var tvEngineStatus: TextView

    private var webView: WebView? = null
    private var customVideoView: View? = null
    private var customVideoCallback: WebChromeClient.CustomViewCallback? = null
    private var phoneBridge: PhoneBridgeServer? = null

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentPageUrl: String = TabSnapshot.HOME_URL
    private var lastBadgeUpdateMs: Long = 0L
    private var lastBackPressMs: Long = 0L
    private var bookmarks: MutableList<Bookmark> = mutableListOf()
    private var cleanMobileUa: String = ""

    private val emptyResponseBytes = ByteArray(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = PreferencesStore(this)
        shieldEngine = ShieldEngine().apply {
            shieldsEnabled = prefs.shieldsEnabled
            shieldLevel = prefs.shieldLevel
            cookieMode = prefs.cookieMode
            httpsUpgradeEnabled = prefs.httpsUpgradeEnabled
            stripTrackingEnabled = prefs.stripTrackingEnabled
            cosmeticFilterEnabled = prefs.cosmeticFilterEnabled
            blockCookieBannersEnabled = prefs.blockCookieBannersEnabled
            blockAdRedirectsEnabled = prefs.blockAdRedirectsEnabled
            ytAdSkipperEnabled = prefs.ytAdSkipperEnabled
            antiFingerprintEnabled = prefs.antiFingerprintEnabled
            blockPopupsEnabled = prefs.blockPopupsEnabled
            setInitialTotalBlocked(prefs.totalBlocked)
            setAllowlistedHosts(prefs.allowlistedHosts)
        }
        tabManager = TabManager(this)
        vaultManager = CloudVaultManager(this, prefs)
        bookmarks = prefs.loadBookmarks()

        bindViews()
        setupToolbarListeners()
        setupCursor()
        renderSpeedDial()
        refreshDashboardStats()

        // Load built-in + cached blocklists off the UI thread, then auto-sync OISD Small (~69K rules)
        ioExecutor.execute {
            val builtIn = assets.open("shield_domains.txt").use { shieldEngine.loadDomainsFromStream(it) }
            val extraFile = File(filesDir, "custom_shield_domains.txt")
            val extra = if (extraFile.exists()) {
                extraFile.inputStream().use { shieldEngine.loadDomainsFromStream(it) }
            } else 0
            mainHandler.post {
                val mode = shieldEngine.shieldLevel.label
                tvEngineStatus.text =
                    "Kyros Shields ($mode • ${builtIn + extra} rules) • MENU: Cursor/Toolbar • BACK: Previous"
            }
            if (vaultManager.isBlocklistStale() && prefs.customBlocklistUrl.startsWith("https://", true)) {
                val sync = vaultManager.downloadBlocklistUpdate(prefs.customBlocklistUrl)
                if (sync.success && extraFile.exists()) {
                    extraFile.inputStream().use { shieldEngine.loadDomainsFromStream(it) }
                    val totalRules = shieldEngine.domainCount()
                    mainHandler.post {
                        tvEngineStatus.text =
                            "Kyros Shields (${shieldEngine.shieldLevel.label} • $totalRules live rules) • MENU: Cursor/Toolbar"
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
        webViewContainer = findViewById(R.id.webViewContainer)
        homeDashboard = findViewById(R.id.homeDashboard)
        fullscreenVideoContainer = findViewById(R.id.fullscreenVideoContainer)
        cursorOverlay = findViewById(R.id.cursorOverlay)
        urlBar = findViewById(R.id.urlBar)
        progressBar = findViewById(R.id.progressBar)
        btnShields = findViewById(R.id.btnShields)
        btnCursor = findViewById(R.id.btnCursor)
        btnTabs = findViewById(R.id.btnTabs)
        speedDialGrid = findViewById(R.id.speedDialGrid)
        tvStatBlocked = findViewById(R.id.tvStatBlocked)
        tvStatBandwidth = findViewById(R.id.tvStatBandwidth)
        tvStatTime = findViewById(R.id.tvStatTime)
        tvStatVault = findViewById(R.id.tvStatVault)
        tvEngineStatus = findViewById(R.id.tvEngineStatus)
    }

    private fun setupToolbarListeners() {
        findViewById<TextView>(R.id.btnBack).setOnClickListener { navigateBack() }
        findViewById<TextView>(R.id.btnForward).setOnClickListener {
            if (webView?.canGoForward() == true) webView?.goForward()
        }
        findViewById<TextView>(R.id.btnHome).setOnClickListener {
            tabManager.updateActive(url = TabSnapshot.HOME_URL, title = "New Tab", scrollY = 0)
            showDashboard()
        }

        urlBar.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                val input = v.text.toString().trim()
                if (input.isNotEmpty()) {
                    hideKeyboard(v)
                    openInput(input)
                }
                true
            } else false
        }

        btnShields.setOnClickListener { showShieldsDialog() }
        btnCursor.setOnClickListener { toggleCursorMode() }
        btnTabs.setOnClickListener { showTabsDialog() }
        findViewById<TextView>(R.id.btnQr).setOnClickListener { showQrBridgeDialog() }
        findViewById<TextView>(R.id.btnVault).setOnClickListener { showCloudVaultDialog() }
        findViewById<View>(R.id.cardVaultSummary).setOnClickListener { showCloudVaultDialog() }
        findViewById<TextView>(R.id.btnSettings).setOnClickListener { showSettingsDialog() }
        findViewById<TextView>(R.id.btnAddBookmark).setOnClickListener { showAddBookmarkDialog() }
    }

    private fun setupCursor() {
        cursorOverlay.listener = object : CursorOverlayView.Listener {
            override fun onEdgeScroll(dy: Int) {
                webView?.scrollBy(0, dy)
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

            override fun onCursorModeChanged(active: Boolean) {
                btnCursor.text = if (active) "✛ On" else "✛ Cursor"
                btnCursor.setTextColor(
                    if (active) Color.parseColor("#2ED573") else getColor(R.color.text_primary)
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
            setBackgroundColor(getColor(R.color.bg_obsidian))
            isFocusable = true
            isFocusableInTouchMode = true

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = false
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                // Hardened file & cross-origin access locks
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
                view?.loadUrl(clean, privacyHeaders())
                return true
            }
            return false
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: android.webkit.WebResourceError?
        ) {
            if (request?.isForMainFrame != true) return
            val failedUrl = request.url?.toString() ?: currentPageUrl
            val host = PhoneBridgeServer.escapeHtml(ShieldEngine.extractHost(failedUrl) ?: failedUrl)
            val reason = PhoneBridgeServer.escapeHtml(error?.description?.toString() ?: "Connection failed")
            val safeRetry = PhoneBridgeServer.escapeHtml(failedUrl)
            val html = """
                <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
                <style>
                  body{background:#0B0B12;color:#F5F6FA;font-family:sans-serif;padding:42px 24px;text-align:center}
                  .box{max-width:560px;margin:0 auto;background:#161624;border:1px solid #2E2E4A;border-radius:16px;padding:28px}
                  h2{color:#FB542B;margin:0 0 8px}p{color:#9CA3B8;line-height:1.5;font-size:15px}
                  .code{background:#0F0F1A;color:#F5F6FA;padding:10px 14px;border-radius:8px;font-family:monospace;font-size:13px;margin:14px 0}
                  a{display:inline-block;margin-top:12px;padding:12px 24px;border-radius:10px;background:#7C5CFF;color:#fff;text-decoration:none;font-weight:bold}
                </style></head><body><div class="box">
                  <h2>Can't load $host</h2>
                  <div class="code">$reason</div>
                  <p>Possible causes: ISP/DNS block, site is down or changed domains, no internet, or strict network firewall.<br>Try opening the same link on your phone over the same Wi-Fi to confirm.</p>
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
            injectPrivacyShims(view)
        }

        override fun onPageCommitVisible(view: WebView?, url: String?) {
            super.onPageCommitVisible(view, url)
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
        customVideoView = null
        customVideoCallback?.onCustomViewHidden()
        customVideoCallback = null
    }

    private fun injectPrivacyShims(view: WebView?) {
        if (view == null || !shieldEngine.isSiteShieldsUp(currentPageUrl)) return
        if (ShieldEngine.isCloudflareVerificationUrl(currentPageUrl)) return
        view.evaluateJavascript(shieldEngine.buildPrivacyShimScript(), null)
        if (shieldEngine.ytAdSkipperEnabled && ShieldEngine.isYouTubeUrl(currentPageUrl)) {
            view.evaluateJavascript(shieldEngine.buildYouTubeAdSkipScript(), null)
        }
    }

    private fun injectCosmeticFilter(view: WebView?) {
        if (view == null || !shieldEngine.cosmeticFilterEnabled || !shieldEngine.isSiteShieldsUp(currentPageUrl)) {
            return
        }
        if (ShieldEngine.isCloudflareVerificationUrl(currentPageUrl)) return
        view.evaluateJavascript(shieldEngine.buildCosmeticHideScript(), null)
    }

    private fun privacyHeaders(): Map<String, String> = mapOf(
        "DNT" to "1",
        "Sec-GPC" to "1"
    )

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
        currentPageUrl = cleanUrl
        tabManager.updateActive(url = cleanUrl, title = cleanUrl, scrollY = 0)
        homeDashboard.visibility = View.GONE
        webViewContainer.visibility = View.VISIBLE
        urlBar.setText(cleanUrl)
        val wv = ensureWebView()
        wv.loadUrl(cleanUrl, privacyHeaders())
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
        webView?.let {
            tabManager.updateActive(scrollY = it.scrollY)
            it.stopLoading()
            it.loadUrl("about:blank")
        }
        currentPageUrl = TabSnapshot.HOME_URL
        shieldEngine.resetPageCounter()
        urlBar.setText("")
        webViewContainer.visibility = View.GONE
        homeDashboard.visibility = View.VISIBLE
        cursorOverlay.setCursorMode(false)
        renderSpeedDial()
        refreshDashboardStats()
        updateShieldBadge()
        updateTabsBadge()
        urlBar.requestFocus()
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
        btnShields.text = if (pageUp) "$tag $count" else "🛡 OFF"
        btnShields.setTextColor(
            if (pageUp) getColor(R.color.nightly_orange) else getColor(R.color.text_secondary)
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
        tvStatTime.text = shieldEngine.estimatedTimeSavedLabel(total)
        val used = vaultManager.formatBytes(vaultManager.usedBytes())
        val quota = if (prefs.cloudQuotaMb >= 1024) "${prefs.cloudQuotaMb / 1024} GB" else "${prefs.cloudQuotaMb} MB"
        tvStatVault.text = "$used / $quota"
    }

    private fun persistStats() {
        prefs.totalBlocked = shieldEngine.totalBlocked.get()
    }

    private fun renderSpeedDial() {
        speedDialGrid.removeAllViews()
        val margin = dp(8)
        bookmarks.forEachIndexed { idx, bm ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = getDrawable(R.drawable.bg_tv_card)
                isFocusable = true
                isClickable = true
                setPadding(dp(18), dp(16), dp(18), dp(16))
                val params = GridLayout.LayoutParams().apply {
                    width = 0
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(margin, margin, margin, margin)
                }
                layoutParams = params
                setOnClickListener { openUrlInActiveTab(bm.url) }
                setOnLongClickListener {
                    confirmRemoveBookmark(idx)
                    true
                }
            }

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val dot = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(12), dp(12))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(parseColorSafe(bm.accentHex))
                }
            }
            val titleTv = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(10) }
                text = bm.title
                setTextColor(getColor(R.color.text_primary))
                textSize = 16f
                setTypeface(typeface, Typeface.BOLD)
            }
            val urlTv = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
                text = bm.url.removePrefix("https://").removePrefix("http://")
                setTextColor(getColor(R.color.text_secondary))
                textSize = 12f
                maxLines = 1
            }

            topRow.addView(dot)
            topRow.addView(titleTv)
            card.addView(topRow)
            card.addView(urlTv)
            speedDialGrid.addView(card)
        }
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
                "Rules loaded: ${shieldEngine.domainCount()} • Cookies: ${shieldEngine.cookieMode.label}"
            setTextColor(getColor(R.color.nightly_orange))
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
                    shieldEngine.toggleSiteShields(siteHost)
                    prefs.allowlistedHosts = shieldEngine.getAllowlistedHosts()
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
        addToggle("YouTube & YT Music Ad Skipper", shieldEngine.ytAdSkipperEnabled) {
            shieldEngine.ytAdSkipperEnabled = it
            prefs.ytAdSkipperEnabled = it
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
        addToggle("Cosmetic Ad-Slot Hiding CSS", shieldEngine.cosmeticFilterEnabled) {
            shieldEngine.cosmeticFilterEnabled = it
            prefs.cosmeticFilterEnabled = it
        }
        addToggle("Block Pop-up Windows", shieldEngine.blockPopupsEnabled) {
            shieldEngine.blockPopupsEnabled = it
            prefs.blockPopupsEnabled = it
        }

        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("🛡 Kyros Shields & Privacy")
            .setView(ScrollView(this).apply { addView(container) })
            .setPositiveButton("Reload Page") { _, _ ->
                if (currentPageUrl != TabSnapshot.HOME_URL) webView?.reload()
            }
            .setNeutralButton("Cookie Mode") { _, _ -> showCookieModePicker() }
            .setNegativeButton("Close", null)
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
                    1 -> backupAndUploadBookmarks()
                    2 -> restoreBookmarksFromCloud()
                    3 -> showWebDavConfigDialog()
                    4 -> {
                        vaultManager.listLocalFiles().forEach { it.file.delete() }
                        refreshDashboardStats()
                        Toast.makeText(this, "Local vault cleared.", Toast.LENGTH_SHORT).show()
                    }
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
            "Search Engine: ${currentEngine.label}",
            "Cookie Mode: ${shieldEngine.cookieMode.label}",
            "Bookmark Current Page",
            "User-Agent: ${if (prefs.desktopUserAgent) "Desktop" else "TV/Mobile"}",
            "Default Cursor on Load: ${if (prefs.cursorEnabledByDefault) "ON" else "OFF"}",
            "Clear History, Cookies & Cache on Exit: ${if (prefs.clearOnExit) "ON" else "OFF"}",
            "Update Remote Ad Blocklist (OISD Small, HTTPS)",
            "Clear Cookies, Cache & Storage Now"
        )

        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("⚙ Kyros Settings")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showSearchEnginePicker()
                    1 -> showCookieModePicker()
                    2 -> bookmarkCurrentPage()
                    3 -> {
                        prefs.desktopUserAgent = !prefs.desktopUserAgent
                        webView?.settings?.userAgentString =
                            if (prefs.desktopUserAgent) DESKTOP_UA else cleanMobileUa.ifEmpty { MOBILE_UA }
                        Toast.makeText(this, "User-Agent updated. Reload page.", Toast.LENGTH_SHORT).show()
                    }
                    4 -> {
                        prefs.cursorEnabledByDefault = !prefs.cursorEnabledByDefault
                        Toast.makeText(
                            this,
                            "Cursor default: ${if (prefs.cursorEnabledByDefault) "ON" else "OFF"}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    5 -> {
                        prefs.clearOnExit = !prefs.clearOnExit
                        Toast.makeText(
                            this,
                            "Clear on exit: ${if (prefs.clearOnExit) "ON" else "OFF"}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    6 -> updateRemoteBlocklist()
                    7 -> {
                        webView?.clearCache(true)
                        CookieManager.getInstance().removeAllCookies(null)
                        cacheDir.deleteRecursively()
                        refreshDashboardStats()
                        Toast.makeText(this, "Cookies & cache cleared!", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showSearchEnginePicker() {
        val labels = SearchEngines.ALL.map { it.label }.toTypedArray()
        AlertDialog.Builder(this, R.style.KyrosDialogTheme)
            .setTitle("Search Engine")
            .setItems(labels) { _, idx ->
                val chosen = SearchEngines.ALL[idx]
                prefs.searchEngineId = chosen.id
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
        bookmarks.add(Bookmark(title, currentPageUrl, "#7C5CFF"))
        prefs.saveBookmarks(bookmarks)
        renderSpeedDial()
        Toast.makeText(this, "Added to Speed Dial!", Toast.LENGTH_SHORT).show()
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
            .setTitle("Add Speed Dial Site")
            .setView(layout)
            .setPositiveButton("Add") { _, _ ->
                val name = titleIn.text.toString().trim().ifEmpty { "Site" }
                val raw = urlIn.text.toString().trim()
                if (raw.isNotEmpty()) {
                    val finalUrl = if (raw.startsWith("https://", true) || raw.startsWith("http://", true)) {
                        raw
                    } else "https://$raw"
                    bookmarks.add(Bookmark(name, finalUrl, "#FB542B"))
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
                tvEngineStatus.text = "Kyros Shields (${shieldEngine.shieldLevel.label} • ${shieldEngine.domainCount()} rules)"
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

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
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
        persistStats()
        if (prefs.clearOnExit) {
            webView?.clearCache(true)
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
        Color.parseColor("#7C5CFF")
    }

    companion object {
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 11; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }
}
