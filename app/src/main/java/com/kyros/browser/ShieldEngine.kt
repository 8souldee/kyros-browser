package com.kyros.browser

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class ShieldLevel(val label: String) {
    STANDARD("Standard"),
    AGGRESSIVE("Aggressive")
}

enum class CookieMode(val label: String) {
    BLOCK_THIRD_PARTY("Block 3rd-party cookies"),
    BLOCK_ALL("Block ALL cookies"),
    ALLOW_ALL("Allow cookies")
}

/**
 * Kyros Browser Shields — high-speed, Brave-inspired ad, tracker, cookie-banner,
 * popunder, crypto-miner, and fingerprinting protection tuned for 1 GB RAM Android 11 TVs.
 *
 * Uses O(1) domain suffix lookup instead of heavy regex engines so interception adds
 * near-zero CPU/RAM overhead on Cortex-A53/A55 TV chips.
 */
class ShieldEngine(
    private val blockedDomains: MutableSet<String> = ConcurrentHashMap.newKeySet(),
    private val allowlistedHosts: MutableSet<String> = ConcurrentHashMap.newKeySet()
) {
    @Volatile
    var shieldsEnabled: Boolean = true

    @Volatile
    var shieldLevel: ShieldLevel = ShieldLevel.STANDARD

    @Volatile
    var cookieMode: CookieMode = CookieMode.BLOCK_THIRD_PARTY

    @Volatile
    var httpsUpgradeEnabled: Boolean = true

    @Volatile
    var stripTrackingEnabled: Boolean = true

    @Volatile
    var cosmeticFilterEnabled: Boolean = true

    @Volatile
    var blockCookieBannersEnabled: Boolean = true

    @Volatile
    var antiFingerprintEnabled: Boolean = true

    @Volatile
    var blockPopupsEnabled: Boolean = true

    val currentPageBlocked = AtomicInteger(0)
    val totalBlocked = AtomicLong(0)

    fun loadDomainsFromStream(input: InputStream): Int {
        var added = 0
        BufferedReader(InputStreamReader(input)).use { reader ->
            reader.lineSequence().forEach { rawLine ->
                val domain = parseRuleLine(rawLine)
                if (domain != null && blockedDomains.add(domain)) {
                    added++
                }
            }
        }
        return added
    }

    fun domainCount(): Int = blockedDomains.size

    fun resetPageCounter() {
        currentPageBlocked.set(0)
    }

    fun setInitialTotalBlocked(count: Long) {
        totalBlocked.set(count.coerceAtLeast(0L))
    }

    fun setAllowlistedHosts(hosts: Set<String>) {
        allowlistedHosts.clear()
        hosts.forEach { h ->
            val clean = h.trim().lowercase(Locale.ROOT).removePrefix("www.")
            if (clean.isNotEmpty()) allowlistedHosts.add(clean)
        }
    }

    fun getAllowlistedHosts(): Set<String> = allowlistedHosts.toSet()

    fun isSiteShieldsUp(urlOrHost: String?): Boolean {
        if (!shieldsEnabled) return false
        val host = extractHost(urlOrHost) ?: return true
        return !isHostAllowlisted(host)
    }

    fun toggleSiteShields(urlOrHost: String?): Boolean {
        val host = extractHost(urlOrHost)?.removePrefix("www.") ?: return shieldsEnabled
        return if (allowlistedHosts.contains(host)) {
            allowlistedHosts.remove(host)
            true
        } else {
            allowlistedHosts.add(host)
            false
        }
    }

    fun isHostAllowlisted(host: String): Boolean {
        val clean = host.lowercase(Locale.ROOT).removePrefix("www.")
        var candidate = clean
        while (candidate.isNotEmpty()) {
            if (allowlistedHosts.contains(candidate)) return true
            val dot = candidate.indexOf('.')
            if (dot == -1) break
            candidate = candidate.substring(dot + 1)
        }
        return false
    }

    fun shouldBlockRequest(
        requestUrl: String,
        pageUrl: String?,
        isSubFrame: Boolean = false
    ): Boolean {
        if (!shieldsEnabled) return false
        val pageHost = extractHost(pageUrl)
        if (pageHost != null && isHostAllowlisted(pageHost)) return false

        val reqHost = extractHost(requestUrl) ?: return false
        if (isLocalHost(reqHost)) return false

        if (isDomainBlocked(reqHost)) {
            recordBlock()
            return true
        }

        val lowerUrl = requestUrl.lowercase(Locale.ROOT)
        val isThirdParty = pageHost != null && !isSameSite(reqHost, pageHost)

        if (UNAMBIGUOUS_AD_PATHS.any { lowerUrl.contains(it) }) {
            recordBlock()
            return true
        }

        if (isThirdParty && THIRD_PARTY_AD_PATHS.any { lowerUrl.contains(it) }) {
            recordBlock()
            return true
        }

        // Aggressive mode (like Brave Shields Aggressive): also block third-party ad/tracker
        // iframes and third-party analytics/beacon/JS calls aggressively.
        if (shieldLevel == ShieldLevel.AGGRESSIVE && isThirdParty) {
            val isScriptOrBeacon = AGGRESSIVE_3P_PATTERNS.any { lowerUrl.contains(it) }
            val isUnknownThirdPartyFrame = isSubFrame && !isTrustedCdnHost(reqHost)
            if (isScriptOrBeacon || isUnknownThirdPartyFrame) {
                recordBlock()
                return true
            }
        }

        return false
    }

    fun isDomainBlocked(host: String): Boolean {
        var candidate = host.lowercase(Locale.ROOT).trim().trimEnd('.')
        if (candidate.isEmpty()) return false
        while (candidate.contains('.')) {
            if (blockedDomains.contains(candidate)) return true
            val dot = candidate.indexOf('.')
            if (dot == -1) break
            candidate = candidate.substring(dot + 1)
        }
        return false
    }

    private fun recordBlock() {
        currentPageBlocked.incrementAndGet()
        totalBlocked.incrementAndGet()
    }

    /**
     * Upgrades http:// URLs to https:// except for LAN / loopback hosts.
     */
    fun upgradeToHttps(url: String): String {
        if (!shieldsEnabled || !httpsUpgradeEnabled) return url
        if (!url.startsWith("http://", ignoreCase = true)) return url
        val host = extractHost(url) ?: return url
        if (!isSiteShieldsUp(host) || isLocalHost(host)) return url
        return "https://" + url.substring(7)
    }

    /**
     * Strips cross-site tracking query parameters like utm_*, fbclid, gclid, si, mc_eid.
     */
    fun stripTrackingParams(url: String): String {
        if (!shieldsEnabled || !stripTrackingEnabled) return url
        val qIndex = url.indexOf('?')
        if (qIndex == -1) return url

        val hashIndex = url.indexOf('#', startIndex = qIndex)
        val base = url.substring(0, qIndex)
        val query = if (hashIndex != -1) url.substring(qIndex + 1, hashIndex) else url.substring(qIndex + 1)
        val fragment = if (hashIndex != -1) url.substring(hashIndex) else ""

        if (query.isEmpty()) return url

        val kept = query.split('&').filter { pair ->
            if (pair.isEmpty()) return@filter false
            val eq = pair.indexOf('=')
            val key = (if (eq >= 0) pair.substring(0, eq) else pair).lowercase(Locale.ROOT)
            !(key.startsWith("utm_") || TRACKING_PARAMS.contains(key))
        }

        if (kept.isEmpty()) return base + fragment
        return "$base?${kept.joinToString("&")}$fragment"
    }

    fun sanitizeNavigationUrl(rawUrl: String): String {
        var url = rawUrl.trim()
        url = upgradeToHttps(url)
        url = stripTrackingParams(url)
        return url
    }

    /** Only http:// and https:// top-level navigations are permitted for safety. */
    fun isAllowedNavigationScheme(url: String): Boolean {
        val lower = url.trim().lowercase(Locale.ROOT)
        return lower.startsWith("https://") || lower.startsWith("http://")
    }

    /** Estimated bandwidth saved (~42 KB average per blocked ad/tracker/CMP bundle). */
    fun estimatedDataSavedLabel(count: Long = totalBlocked.get()): String {
        val bytes = count * 42_000L
        return when {
            bytes >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", bytes / 1_073_741_824.0)
            bytes >= 1_048_576L -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
            else -> "${bytes / 1024L} KB"
        }
    }

    /** Estimated load time saved (~60 ms per blocked request on budget TV hardware). */
    fun estimatedTimeSavedLabel(count: Long = totalBlocked.get()): String {
        val secs = (count * 60L) / 1000L
        return when {
            secs >= 3600L -> "${secs / 3600L}h ${(secs % 3600L) / 60L}m"
            secs >= 60L -> "${secs / 60L}m ${secs % 60L}s"
            else -> "${secs}s"
        }
    }

    /**
     * Lightweight cosmetic CSS collapsing empty ad slots AND cookie consent nag banners.
     */
    fun buildCosmeticHideScript(): String {
        val selectors = mutableListOf(
            "ins.adsbygoogle",
            ".adsbygoogle",
            "[id^='google_ads_']",
            "[id^='div-gpt-ad']",
            ".ad-banner",
            ".ad-container",
            ".ad-wrapper",
            ".ad-slot",
            ".ad-box",
            ".advertisement",
            ".sponsored-content",
            ".sponsored-post",
            ".taboola-widget",
            ".outbrain-widget",
            "#taboola-below-article-thumbnails",
            ".OUTBRAIN",
            ".mgid",
            ".popup-overlay-ad",
            "[data-ad-slot]",
            "[data-testid='ad-container']",
            "iframe[src*='doubleclick.net']",
            "iframe[src*='googlesyndication.com']",
            "iframe[src*='adservice.google']",
            "iframe[src*='taboola.com']",
            "iframe[src*='outbrain.com']",
            "iframe[src*='popads.net']",
            "iframe[id^='google_ads_']",
            "ytd-display-ad-renderer",
            "ytd-promoted-sparkles-web-renderer",
            "ytd-ad-slot-renderer",
            "ytd-banner-promo-renderer",
            "ytm-promoted-sparkles-web-renderer",
            "ytm-companion-slot-renderer",
            ".video-ads",
            ".ytp-ad-overlay-container"
        )
        if (blockCookieBannersEnabled) {
            selectors.addAll(COOKIE_BANNER_SELECTORS)
        }
        val css = selectors.joinToString(",") +
            "{display:none!important;visibility:hidden!important;opacity:0!important;pointer-events:none!important;height:0!important;min-height:0!important;margin:0!important;padding:0!important;}"
        val unlockScroll = if (blockCookieBannersEnabled) {
            "html,body{overflow:auto!important;position:static!important;}"
        } else ""

        return """
            (function(){
              if (document.getElementById('kyros-cosmetic')) return;
              var s = document.createElement('style');
              s.id = 'kyros-cosmetic';
              s.textContent = "$css$unlockScroll";
              (document.head || document.documentElement).appendChild(s);
            })();
        """.trimIndent()
    }

    /**
     * Hardened privacy & anti-fingerprinting JS shim:
     * - Sets Global Privacy Control & Do Not Track
     * - Blocks popup/popunder window.open() hijacks
     * - Blocks JS document.cookie writes in BLOCK_ALL mode
     * - Clamps high-entropy fingerprinting signals (deviceMemory, hardwareConcurrency, battery, canvas noise)
     */
    fun buildPrivacyShimScript(
        blockPopups: Boolean = blockPopupsEnabled,
        blockAllCookies: Boolean = cookieMode == CookieMode.BLOCK_ALL,
        antiFingerprint: Boolean = antiFingerprintEnabled
    ): String {
        val sb = StringBuilder("(function(){")
        sb.append("try{Object.defineProperty(navigator,'globalPrivacyControl',{get:function(){return true;},configurable:true});}catch(e){}")
        sb.append("try{Object.defineProperty(navigator,'doNotTrack',{get:function(){return '1';},configurable:true});}catch(e){}")
        sb.append("try{if(navigator.sendBeacon){navigator.sendBeacon=function(){return true;};}}catch(e){}")

        if (blockPopups) {
            sb.append("try{window.open=function(){return null;};}catch(e){}")
        }
        if (blockAllCookies) {
            sb.append("try{Object.defineProperty(document,'cookie',{get:function(){return '';},set:function(){return '';},configurable:true});}catch(e){}")
        }
        if (antiFingerprint) {
            sb.append("try{Object.defineProperty(navigator,'deviceMemory',{get:function(){return 4;},configurable:true});}catch(e){}")
            sb.append("try{Object.defineProperty(navigator,'hardwareConcurrency',{get:function(){return 4;},configurable:true});}catch(e){}")
            sb.append("try{if(navigator.getBattery){navigator.getBattery=function(){return Promise.reject('blocked');};}}catch(e){}")
            // Subtle deterministic-safe readback noise to frustrate canvas fingerprinting
            sb.append("try{var o=CanvasRenderingContext2D.prototype.getImageData;CanvasRenderingContext2D.prototype.getImageData=function(x,y,w,h){var d=o.apply(this,arguments);if(d&&d.data&&d.data.length>4){d.data[0]=(d.data[0]^1);}return d;};}catch(e){}")
        }
        sb.append("})();")
        return sb.toString()
    }

    companion object {
        private val TRACKING_PARAMS = setOf(
            "fbclid", "gclid", "dclid", "msclkid", "yclid", "twclid",
            "mc_eid", "mc_cid", "igshid", "_hsenc", "_hsmi", "vero_id",
            "ref_src", "spm", "_ga", "_gl", "oly_anon_id", "oly_enc_id",
            "rb_clickid", "wickedid", "s_kwcid", "si", "epik", "ttclid",
            "scid", "li_fat_id", "wbraid", "gbraid", "ck_subscriber_id"
        )

        private val UNAMBIGUOUS_AD_PATHS = listOf(
            "/pagead/",
            "/doubleclick/",
            "/adservice/",
            "/popunder",
            "/popads",
            "/prebid.js",
            "/gpt.js",
            "/adsbygoogle.js",
            "/cookiebot",
            "/onetrust",
            "/consent.js",
            "/fingerprinting",
            "/fingerprint.js"
        )

        private val THIRD_PARTY_AD_PATHS = listOf(
            "/ads.js",
            "/ad.js",
            "/adserver",
            "/track.js",
            "/tracker.js",
            "/tracking.js",
            "/analytics.js",
            "/telemetry",
            "/beacon",
            "/collect?",
            "/pixel.gif",
            "/pixel.png",
            "/banners/ad",
            "/show_ads",
            "/sponsored/"
        )

        private val AGGRESSIVE_3P_PATTERNS = listOf(
            ".js?",
            "/tag.js",
            "/gtm.js",
            "/fbevents.js",
            "/analytics",
            "/metrics",
            "/log?",
            "/event?",
            "/ads/",
            "/advert",
            "/prebid",
            "/bid?",
            "/rtb",
            "/sync?",
            "/match?"
        )

        private val TRUSTED_CDNS = setOf(
            "gstatic.com", "googleusercontent.com", "ytimg.com", "ggpht.com",
            "cloudflare.com", "cdnjs.cloudflare.com", "jsdelivr.net",
            "unpkg.com", "githubassets.com", "wikimedia.org", "fastly.net",
            "akamaized.net", "twimg.com", "redd.it", "redditmedia.com"
        )

        private val COOKIE_BANNER_SELECTORS = listOf(
            "#onetrust-consent-sdk",
            "#onetrust-banner-sdk",
            ".onetrust-pc-dark-filter",
            "#CybotCookiebotDialog",
            "#CybotCookiebotDialogBodyUnderlay",
            ".qc-cmp2-container",
            ".qc-cmp2-ui",
            "#didomi-host",
            ".didomi-popup-backdrop",
            "#sp_message_container_",
            "[id^='sp_message_container_']",
            ".cc-window",
            ".cc-banner",
            "#cookie-law-info-bar",
            ".cli-modal-backdrop",
            ".cky-consent-container",
            ".cky-overlay",
            "#usercentrics-root",
            ".fc-consent-root",
            ".fc-dialog-overlay",
            "#truste-consent-track",
            "#consent_blackbar",
            ".termly-styles-root",
            "#cookie-banner",
            "#cookieBanner",
            ".cookie-banner",
            ".cookie-consent",
            ".cookie-notice",
            ".cookie-popup",
            ".gdpr-banner",
            ".gdpr-modal"
        )

        fun isTrustedCdnHost(host: String): Boolean {
            val clean = host.lowercase(Locale.ROOT)
            return TRUSTED_CDNS.any { clean == it || clean.endsWith(".$it") }
        }

        /**
         * Parses plain domain lines, hosts-file lines ("0.0.0.0 ads.example.com"),
         * or Adblock-style domain lines ("||ads.example.com^").
         */
        fun parseRuleLine(rawLine: String): String? {
            var line = rawLine.trim().lowercase(Locale.ROOT)
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!") || line.startsWith("[")) {
                return null
            }

            if (line.startsWith("0.0.0.0 ") || line.startsWith("127.0.0.1 ")) {
                val parts = line.split(Regex("\\s+"))
                if (parts.size < 2) return null
                line = parts[1]
            } else if (line.startsWith("||")) {
                line = line.removePrefix("||")
                val stop = line.indexOfAny(charArrayOf('^', '/', '$', '*'))
                if (stop >= 0) {
                    val rest = line.substring(stop)
                    if (rest.startsWith("/") || rest.startsWith("*")) return null
                    line = line.substring(0, stop)
                }
            } else if (line.contains("/") || line.contains("*") || line.contains("$") || line.contains("##")) {
                return null
            }

            line = line.substringBefore('#').trim().trimEnd('.')
            if (line == "localhost" || line == "0.0.0.0" || line == "127.0.0.1") return null
            if (!line.contains('.') || line.contains(' ') || !line.matches(DOMAIN_REGEX)) return null
            return line
        }

        private val DOMAIN_REGEX = Regex("^[a-z0-9.-]+\\.[a-z]{2,}$")

        fun extractHost(urlOrHost: String?): String? {
            if (urlOrHost.isNullOrBlank()) return null
            val trimmed = urlOrHost.trim()
            if (trimmed.startsWith("about:", true) ||
                trimmed.startsWith("data:", true) ||
                trimmed.startsWith("javascript:", true) ||
                trimmed.startsWith("file:", true) ||
                trimmed.startsWith("content:", true) ||
                trimmed.startsWith("intent:", true)
            ) {
                return null
            }
            return try {
                val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
                URI(withScheme).host?.lowercase(Locale.ROOT)?.trimEnd('.')
            } catch (_: Exception) {
                null
            }
        }

        fun isLocalHost(host: String): Boolean {
            val h = host.lowercase(Locale.ROOT)
            if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h.endsWith(".local")) return true
            if (h.startsWith("192.168.") || h.startsWith("10.")) return true
            if (h.startsWith("172.")) {
                val second = h.removePrefix("172.").substringBefore('.').toIntOrNull()
                if (second != null && second in 16..31) return true
            }
            return false
        }

        fun isSameSite(hostA: String, hostB: String): Boolean {
            val a = hostA.lowercase(Locale.ROOT).removePrefix("www.")
            val b = hostB.lowercase(Locale.ROOT).removePrefix("www.")
            if (a == b) return true
            val partsA = a.split('.')
            val partsB = b.split('.')
            if (partsA.size >= 2 && partsB.size >= 2) {
                val rootA = "${partsA[partsA.size - 2]}.${partsA.last()}"
                val rootB = "${partsB[partsB.size - 2]}.${partsB.last()}"
                return rootA == rootB
            }
            return false
        }
    }
}
