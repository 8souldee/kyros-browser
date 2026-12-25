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
    AGGRESSIVE("Aggressive"),
    STANDARD("Standard"),
    DISABLED("Disabled")
}

enum class CookieMode(val label: String) {
    BLOCK_THIRD_PARTY("Block third-party cookies"),
    BLOCK_ALL("Block all cookies"),
    ALLOW_ALL("Allow all cookies")
}

/**
 * Kyros Browser Shields — high-speed ad, tracker, cookie-banner, popunder,
 * redirect-hijack, invisible-overlay, crypto-miner, and fingerprinting shield
 * tuned for 1 GB RAM Android 11 TVs.
 */
class ShieldEngine(
    private val blockedDomains: MutableSet<String> = ConcurrentHashMap.newKeySet(),
    private val allowlistedHosts: MutableSet<String> = ConcurrentHashMap.newKeySet()
) {
    @Volatile
    var shieldsEnabled: Boolean = true

    @Volatile
    var shieldLevel: ShieldLevel = ShieldLevel.AGGRESSIVE

    @Volatile
    var cookieMode: CookieMode = CookieMode.BLOCK_THIRD_PARTY

    @Volatile
    var adblockOnlyMode: Boolean = false

    @Volatile
    var httpsUpgradeEnabled: Boolean = true

    @Volatile
    var stripTrackingEnabled: Boolean = true

    @Volatile
    var cosmeticFilterEnabled: Boolean = true

    @Volatile
    var blockCookieBannersEnabled: Boolean = true

    @Volatile
    var blockSocialWidgetsEnabled: Boolean = true

    @Volatile
    var blockAdRedirectsEnabled: Boolean = true

    @Volatile
    var ytAdSkipperEnabled: Boolean = true

    @Volatile
    var forceH264Enabled: Boolean = true

    @Volatile
    var antiFingerprintEnabled: Boolean = true

    @Volatile
    var blockPopupsEnabled: Boolean = true

    private val customElementSelectors: MutableSet<String> = ConcurrentHashMap.newKeySet()

    val currentPageBlocked = AtomicInteger(0)
    val totalBlocked = AtomicLong(0)

    fun setCustomElementSelectors(selectors: Set<String>) {
        customElementSelectors.clear()
        selectors.forEach { s ->
            val clean = s.trim()
            if (isSafeCssSelector(clean)) customElementSelectors.add(clean)
        }
    }

    fun getCustomElementSelectors(): Set<String> = customElementSelectors.toSet()

    fun addCustomElementSelector(selector: String): Boolean {
        val clean = selector.trim()
        if (!isSafeCssSelector(clean)) return false
        return customElementSelectors.add(clean)
    }

    fun loadCustomRulesText(text: String): Int {
        var added = 0
        text.lineSequence().forEach { line ->
            val domain = parseRuleLine(line)
            if (domain != null && blockedDomains.add(domain)) {
                added++
            }
        }
        return added
    }

    fun buildCustomElementBlockScript(isPrivate: Boolean, allowInPrivate: Boolean): String? {
        if (customElementSelectors.isEmpty()) return null
        if (isPrivate && !allowInPrivate) return null
        val joined = customElementSelectors.joinToString(",")
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        return """
            (function(){
              var id='kyros-custom-elements';
              var old=document.getElementById(id);
              if(old)old.remove();
              var s=document.createElement('style');
              s.id=id;
              s.textContent="$joined{display:none!important;visibility:hidden!important;height:0!important;margin:0!important;padding:0!important;}";
              (document.head||document.documentElement).appendChild(s);
            })();
        """.trimIndent()
    }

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
        if (!shieldsEnabled || shieldLevel == ShieldLevel.DISABLED) return false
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
        if (!shieldsEnabled || shieldLevel == ShieldLevel.DISABLED) return false
        val pageHost = extractHost(pageUrl)
        if (pageHost != null && isHostAllowlisted(pageHost)) return false

        // Do not block legitimate Cloudflare verification / Turnstile resources
        if (isCloudflareVerificationUrl(requestUrl)) return false

        val reqHost = extractHost(requestUrl) ?: return false
        if (isLocalHost(reqHost)) return false

        // Fast path for pure video-chunk CDNs (avoids per-segment lowercase/path scanning)
        if (isVideoSegmentCdn(reqHost)) return false

        if (isDomainBlocked(reqHost)) {
            recordBlock()
            return true
        }

        val pathPart = requestUrl.substringBefore('?')
        if (pathPart.endsWith(".woff2", true) || pathPart.endsWith(".woff", true) ||
            pathPart.endsWith(".ttf", true) || pathPart.endsWith(".css", true) ||
            pathPart.endsWith(".webp", true) || pathPart.endsWith(".svg", true) ||
            pathPart.endsWith(".jpg", true) || pathPart.endsWith(".jpeg", true)
        ) {
            return false
        }

        val lowerUrl = requestUrl.lowercase(Locale.ROOT)
        val isThirdParty = pageHost != null && !isSameSite(reqHost, pageHost)

        if (blockSocialWidgetsEnabled && isThirdParty && SOCIAL_WIDGET_HOSTS.any { reqHost == it || reqHost.endsWith(".$it") }) {
            recordBlock()
            return true
        }

        if (UNAMBIGUOUS_AD_PATHS.any { lowerUrl.contains(it) }) {
            recordBlock()
            return true
        }

        if (isThirdParty && THIRD_PARTY_AD_PATHS.any { lowerUrl.contains(it) }) {
            recordBlock()
            return true
        }

        // Aggressive mode: block third-party tracking scripts and ad/tracker iframes, while allowing video embed players
        if (shieldLevel == ShieldLevel.AGGRESSIVE && isThirdParty) {
            val isScriptOrBeacon = AGGRESSIVE_3P_PATTERNS.any { lowerUrl.contains(it) }
            val isVideoEmbed = isSubFrame && VIDEO_EMBED_HINTS.any { lowerUrl.contains(it) || reqHost.contains(it) }
            val isUnknownThirdPartyFrame = isSubFrame && !isTrustedCdnHost(reqHost) && !isVideoEmbed
            if (isScriptOrBeacon || isUnknownThirdPartyFrame) {
                recordBlock()
                return true
            }
        }

        return false
    }

    /**
     * Blocks top-level popunder navigations, click-hijack redirects, and known ad domains
     * triggered when users tap Play buttons or invisible overlays on streaming sites.
     */
    fun shouldBlockNavigation(
        targetUrl: String,
        sourcePageUrl: String?,
        isRedirect: Boolean = false
    ): Boolean {
        if (!shieldsEnabled || shieldLevel == ShieldLevel.DISABLED || !blockAdRedirectsEnabled) return false
        val sourceHost = extractHost(sourcePageUrl)
        if (sourceHost != null && isHostAllowlisted(sourceHost)) return false

        val targetHost = extractHost(targetUrl) ?: return false
        if (isLocalHost(targetHost)) return false

        // Always block top-level navigation to any known ad/popunder/tracker/malvertising domain
        if (isDomainBlocked(targetHost)) {
            recordBlock()
            return true
        }

        val lowerUrl = targetUrl.lowercase(Locale.ROOT)
        val isCrossSite = sourceHost != null && !isSameSite(targetHost, sourceHost)

        // Block suspicious cross-site redirect/popunder URL fingerprints
        if (isCrossSite && (isRedirect || REDIRECT_AD_PATTERNS.any { lowerUrl.contains(it) })) {
            if (REDIRECT_AD_PATTERNS.any { lowerUrl.contains(it) } ||
                AD_QUERY_MARKERS.any { lowerUrl.contains(it) }
            ) {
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

    fun upgradeToHttps(url: String): String {
        if (!shieldsEnabled || shieldLevel == ShieldLevel.DISABLED || adblockOnlyMode || !httpsUpgradeEnabled) return url
        if (!url.startsWith("http://", ignoreCase = true)) return url
        val host = extractHost(url) ?: return url
        if (!isSiteShieldsUp(host) || isLocalHost(host)) return url
        return "https://" + url.substring(7)
    }

    fun stripTrackingParams(url: String): String {
        if (!shieldsEnabled || shieldLevel == ShieldLevel.DISABLED || adblockOnlyMode || !stripTrackingEnabled) return url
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

    fun isAllowedNavigationScheme(url: String): Boolean {
        val lower = url.trim().lowercase(Locale.ROOT)
        return lower.startsWith("https://") || lower.startsWith("http://")
    }

    fun estimatedDataSavedLabel(count: Long = totalBlocked.get()): String {
        val bytes = count * 42_000L
        return when {
            bytes >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", bytes / 1_073_741_824.0)
            bytes >= 1_048_576L -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
            else -> "${bytes / 1024L} KB"
        }
    }

    fun estimatedTimeSavedLabel(count: Long = totalBlocked.get()): String {
        val secs = (count * 60L) / 1000L
        return when {
            secs >= 3600L -> "${secs / 3600L}h ${(secs % 3600L) / 60L}m"
            secs >= 60L -> "${secs / 60L}m ${secs % 60L}s"
            else -> "${secs}s"
        }
    }

    /**
     * Lightweight cosmetic CSS collapsing empty ad slots, sticky ad bars, and cookie banners.
     * Avoids forcing position:static on html/body so fullscreen video players keep working cleanly.
     */
    fun buildCosmeticHideScript(): String {
        val selectors = mutableListOf(
            "ins.adsbygoogle",
            ".adsbygoogle",
            "[id^='google_ads_']",
            "[id^='div-gpt-ad']",
            "[id^='ad-container']",
            "[id^='container-'][id$='ad']",
            ".ad-banner",
            ".ad-container",
            ".ad-wrapper",
            ".ad-slot",
            ".ad-box",
            ".ad-sticky",
            ".sticky-ad",
            ".floating-ad",
            ".advertisement",
            ".sponsored-content",
            ".sponsored-post",
            ".taboola-widget",
            ".outbrain-widget",
            "#taboola-below-article-thumbnails",
            ".OUTBRAIN",
            ".mgid",
            ".popup-overlay-ad",
            ".popunder",
            ".ads-overlay",
            "[data-ad-slot]",
            "[data-ad-client]",
            "[data-ad-unit]",
            "[data-testid='ad-container']",
            "iframe[title*='advertisement' i]",
            "iframe[src*='doubleclick.net']",
            "iframe[src*='googlesyndication.com']",
            "iframe[src*='adservice.google']",
            "iframe[src*='taboola.com']",
            "iframe[src*='outbrain.com']",
            "iframe[src*='popads.net']",
            "iframe[src*='adsterra']",
            "iframe[src*='highperformanceformat']",
            "iframe[src*='profitableratecpm']",
            "iframe[src*='exoclick']",
            "iframe[src*='magsrv']",
            "iframe[src*='monetag']",
            "iframe[src*='hilltopads']",
            "iframe[src*='clickadu']",
            "iframe[id^='google_ads_']",
            "ytd-display-ad-renderer",
            "ytd-promoted-sparkles-web-renderer",
            "ytd-ad-slot-renderer",
            "ytd-in-feed-ad-layout-renderer",
            "ytd-promoted-video-renderer",
            "ytd-banner-promo-renderer",
            "ytm-promoted-sparkles-web-renderer",
            "ytm-promoted-video-renderer",
            "ytm-companion-slot-renderer",
            "ytmusic-mealbar-promo-renderer",
            "ytmusic-statement-banner-renderer",
            ".ytp-ad-module",
            ".ytp-ad-preview-container",
            ".ytp-ad-player-overlay",
            ".video-ads",
            ".ytp-ad-overlay-container"
        )
        if (blockCookieBannersEnabled) {
            selectors.addAll(COOKIE_BANNER_SELECTORS)
        }
        val css = selectors.joinToString(",") +
            "{display:none!important;visibility:hidden!important;opacity:0!important;pointer-events:none!important;height:0!important;min-height:0!important;margin:0!important;padding:0!important;}"
        val unlockScroll = if (blockCookieBannersEnabled) {
            "body{overflow-y:auto!important;}"
        } else ""

        return """
            (function(){
              if (location.pathname.indexOf('/cdn-cgi/') === 0 || document.querySelector('#challenge-form,#challenge-running,#cf-wrapper,#cf-please-wait,.cf-turnstile') || /just a moment|checking your browser/i.test(document.title||'')) return;
              if (!document.getElementById('kyros-cosmetic')) {
                var s = document.createElement('style');
                s.id = 'kyros-cosmetic';
                s.textContent = "$css$unlockScroll";
                (document.head || document.documentElement).appendChild(s);
              }
              if (!window.__kyrosAdSweep) {
                window.__kyrosAdSweep = 1;
                var h = (location.hostname || '').toLowerCase();
                var isMajorVideo = h.indexOf('youtube.com') !== -1 || h.indexOf('dailymotion.com') !== -1 || h.indexOf('vimeo.com') !== -1 || h.indexOf('twitch.tv') !== -1;
                if (!isMajorVideo) {
                  var q = 'ins.adsbygoogle,[id^="google_ads_"],[id^="div-gpt-ad"],.ad-sticky,.sticky-ad,.popup-overlay-ad,iframe[src*="doubleclick.net"],iframe[src*="adsterra"],iframe[src*="exoclick"],iframe[src*="popads"],iframe[src*="monetag"],iframe[src*="hilltopads"],iframe[src*="clickadu"],iframe[src*="magsrv"],iframe[src*="tsyndicate"],iframe[src*="realsrv"],iframe[src*="highperformanceformat"],iframe[src*="profitableratecpm"]';
                  function sweep(){
                    try {
                      var list = document.querySelectorAll(q);
                      for (var i = 0; i < list.length; i++) { list[i].remove(); }
                    } catch(e){}
                  }
                  sweep();
                  var runs = 0;
                  var iv = setInterval(function(){
                    sweep();
                    if (++runs >= 10) clearInterval(iv);
                  }, 1800);
                  try {
                    if (window.MutationObserver && document.body) {
                      var timer = null;
                      var mutCount = 0;
                      var mo = new MutationObserver(function(){
                        if (++mutCount > 12) { try { mo.disconnect(); } catch(e){} return; }
                        if (!timer) timer = setTimeout(function(){ timer = null; sweep(); }, 900);
                      });
                      mo.observe(document.body, {childList: true, subtree: true});
                    }
                  } catch(e){}
                }
              }
            })();
        """.trimIndent()
    }

    /**
     * Hardened privacy, anti-popunder, invisible-overlay killer & optional anti-fingerprinting shim.
     * Skips injecting on verification pages so legitimate human checks work cleanly.
     */
    fun buildPrivacyShimScript(
        blockPopups: Boolean = blockPopupsEnabled,
        blockAllCookies: Boolean = cookieMode == CookieMode.BLOCK_ALL,
        antiFingerprint: Boolean = antiFingerprintEnabled
    ): String {
        val sb = StringBuilder("(function(){")
        sb.append("if(location.pathname.indexOf('/cdn-cgi/')===0||document.querySelector('#challenge-form,#challenge-running,#cf-wrapper,#cf-please-wait,.cf-turnstile')||/just a moment|checking your browser/i.test(document.title||''))return;")
        sb.append("if(window.__kyrosShim)return;window.__kyrosShim=1;")
        sb.append("try{Object.defineProperty(navigator,'globalPrivacyControl',{get:function(){return true;},configurable:true});}catch(e){}")
        sb.append("try{Object.defineProperty(navigator,'doNotTrack',{get:function(){return '1';},configurable:true});}catch(e){}")

        if (blockPopups) {
            sb.append("try{var noop=function(){return null;};window.open=noop;if(window.top&&window.top!==window)try{window.top.open=noop;}catch(e){}}catch(e){}")
            sb.append("try{['atOptions','_pop','popns','BetterJsPop','aclib','popunder','popMagic','p_pop'].forEach(function(k){try{Object.defineProperty(window,k,{get:function(){return undefined;},set:function(){},configurable:false});}catch(e){}});}catch(e){}")
            sb.append("try{var oc=HTMLAnchorElement.prototype.click;HTMLAnchorElement.prototype.click=function(){try{if(this.target==='_blank'&&this.href&&location.hostname&&this.hostname!==location.hostname){return;}}catch(e){}return oc.apply(this,arguments);};}catch(e){}")
            sb.append("try{var od=HTMLAnchorElement.prototype.dispatchEvent;HTMLAnchorElement.prototype.dispatchEvent=function(ev){try{if(ev&&ev.type==='click'&&this.target==='_blank'&&this.href&&location.hostname&&this.hostname!==location.hostname){return false;}}catch(e){}return od.apply(this,arguments);};}catch(e){}")
            sb.append("try{var h=(location.hostname||'').toLowerCase();var skipOv=h.indexOf('youtube.com')!==-1||h.indexOf('dailymotion.com')!==-1||h.indexOf('vimeo.com')!==-1||h.indexOf('twitch.tv')!==-1;if(!skipOv){function cleanOverlays(){try{var els=document.querySelectorAll('body > div, body > a, body > section, body > aside');var vw=window.innerWidth||800,vh=window.innerHeight||600;for(var i=0;i<els.length&&i<45;i++){var el=els[i];if(el.querySelector('video,iframe,input,button'))continue;var cs=getComputedStyle(el);if((cs.position==='fixed'||cs.position==='absolute')&&parseInt(cs.zIndex||'0',10)>=50){var r=el.getBoundingClientRect();var huge=r.width>vw*0.65&&r.height>vh*0.65;var invis=parseFloat(cs.opacity||'1')<0.15||cs.backgroundColor==='rgba(0, 0, 0, 0)'||cs.backgroundColor==='transparent';if(huge&&invis&&cs.pointerEvents!=='none'){el.style.setProperty('display','none','important');el.style.setProperty('pointer-events','none','important');}}}}catch(e){}}var n=0;var t=setInterval(function(){cleanOverlays();if(++n>=6)clearInterval(t);},1800);cleanOverlays();}}catch(e){}")
        }
        if (blockAllCookies) {
            sb.append("try{Object.defineProperty(document,'cookie',{get:function(){return '';},set:function(){return '';},configurable:true});}catch(e){}")
        }
        if (antiFingerprint) {
            sb.append("try{Object.defineProperty(navigator,'deviceMemory',{get:function(){return 4;},configurable:true});}catch(e){}")
            sb.append("try{Object.defineProperty(navigator,'hardwareConcurrency',{get:function(){return 4;},configurable:true});}catch(e){}")
            sb.append("try{if(navigator.getBattery){navigator.getBattery=function(){return Promise.reject('blocked');};}}catch(e){}")
        }
        sb.append("})();")
        return sb.toString()
    }

    /**
     * Smooth Hardware Video Boost for budget 2021 Android 11 TVs:
     * Rejects software-only AV1 globally, and avoids VP8/VP9 on YouTube/Dailymotion where H.264 HW decode is guaranteed.
     * Preserves VP8/VP9 on general streaming embeds so video players never report unsupported formats.
     */
    fun buildSmoothVideoScript(): String = """
        (function(){
          if(window.__kyrosSmoothVideo)return;window.__kyrosSmoothVideo=1;
          var host=(location.hostname||'').toLowerCase();
          var isMajor=(host.indexOf('youtube.com')!==-1||host.indexOf('dailymotion.com')!==-1);
          var HEAVY_CODECS=isMajor?/(av01|vp0?9|vp8)/i:/(av01)/i;
          try{
            if(window.MediaSource&&MediaSource.isTypeSupported){
              var origIsType=MediaSource.isTypeSupported.bind(MediaSource);
              MediaSource.isTypeSupported=function(mime){
                if(mime&&HEAVY_CODECS.test(mime))return false;
                return origIsType(mime);
              };
            }
          }catch(e){}
          try{
            var origCanPlay=HTMLMediaElement.prototype.canPlayType;
            HTMLMediaElement.prototype.canPlayType=function(mime){
              if(mime&&HEAVY_CODECS.test(mime))return '';
              return origCanPlay.apply(this,arguments);
            };
          }catch(e){}
          try{
            var st=document.createElement('style');
            st.id='kyros-smooth-gpu';
            st.textContent='#cinematics,ytd-watch-flexy #cinematics-container,.ytp-cinematic-container{display:none!important;}*{backdrop-filter:none!important;-webkit-backdrop-filter:none!important;}';
            (document.head||document.documentElement).appendChild(st);
          }catch(e){}
        })();
    """.trimIndent()

    /**
     * Stability-first YouTube & YouTube Music ad cleaner (handles both fetch & XHR).
     */
    fun buildYouTubeAdSkipScript(): String = """
        (function(){
          if(window.__kyrosYtSkip)return;window.__kyrosYtSkip=1;
          var AD_KEYS=['adPlacements','playerAds','adSlots','adBreakHeartbeatParams'];
          function stripAds(obj){
            if(!obj||typeof obj!=='object')return obj;
            for(var i=0;i<AD_KEYS.length;i++){
              if(AD_KEYS[i] in obj){try{delete obj[AD_KEYS[i]];}catch(e){obj[AD_KEYS[i]]=undefined;}}
            }
            return obj;
          }
          try{if(window.ytInitialPlayerResponse)stripAds(window.ytInitialPlayerResponse);}catch(e){}
          try{
            var origFetch=window.fetch;
            if(origFetch){
              window.fetch=function(input,init){
                var u=(typeof input==='string')?input:(input&&input.url?input.url:'');
                if(u.indexOf('/youtubei/v1/player')!==-1){
                  return origFetch.apply(this,arguments).then(function(res){
                    if(!res.ok)return res;
                    return res.clone().json().then(function(data){
                      stripAds(data);
                      var cleanHeaders=new Headers(res.headers);
                      cleanHeaders.delete('content-length');
                      cleanHeaders.delete('content-encoding');
                      cleanHeaders.delete('transfer-encoding');
                      cleanHeaders.set('content-type','application/json; charset=utf-8');
                      return new Response(JSON.stringify(data),{status:res.status,statusText:res.statusText,headers:cleanHeaders});
                    }).catch(function(){return res;});
                  });
                }
                return origFetch.apply(this,arguments);
              };
            }
          }catch(e){}
          try{
            var origOpen=XMLHttpRequest.prototype.open;
            XMLHttpRequest.prototype.open=function(m,u){
              this.__kyrosPlayer=(typeof u==='string'&&u.indexOf('/youtubei/v1/player')!==-1);
              return origOpen.apply(this,arguments);
            };
            var origSend=XMLHttpRequest.prototype.send;
            XMLHttpRequest.prototype.send=function(){
              if(this.__kyrosPlayer){
                var xhr=this;
                xhr.addEventListener('readystatechange',function(){
                  if(xhr.readyState===4&&xhr.status===200&&(!xhr.responseType||xhr.responseType==='text')){
                    try{
                      var clean=JSON.stringify(stripAds(JSON.parse(xhr.responseText)));
                      Object.defineProperty(xhr,'responseText',{get:function(){return clean;},configurable:true});
                      Object.defineProperty(xhr,'response',{get:function(){return clean;},configurable:true});
                    }catch(e){}
                  }
                });
              }
              return origSend.apply(this,arguments);
            };
          }catch(e){}
          var wasMutedByUs=false;
          var savedRate=1;
          setInterval(function(){
            try{
              var btns=document.querySelectorAll('.ytp-skip-ad-button,.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-ad-overlay-close-button');
              for(var i=0;i<btns.length;i++){
                if(btns[i]&&btns[i].offsetParent!==null){btns[i].click();}
              }
              var player=document.querySelector('#movie_player,.html5-video-player');
              var video=document.querySelector('video');
              var adActive=!!(player&&(player.classList.contains('ad-showing')||player.classList.contains('ad-interrupting')));
              if(video&&adActive){
                if(!wasMutedByUs){
                  savedRate=(video.playbackRate&&video.playbackRate<4)?video.playbackRate:1;
                  if(!video.muted){video.muted=true;wasMutedByUs=true;}
                }
                if(video.playbackRate!==16){video.playbackRate=16;}
                if(isFinite(video.duration)&&video.duration>1&&video.duration<=240&&video.currentTime<video.duration-0.4){
                  video.currentTime=Math.max(video.currentTime,video.duration-0.3);
                }
              }else if(video&&wasMutedByUs){
                video.muted=false;
                video.playbackRate=savedRate||1;
                wasMutedByUs=false;
              }else if(video&&video.playbackRate>=15){
                video.playbackRate=1;
              }
            }catch(e){}
          },500);
        })();
    """.trimIndent()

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
            "/adsid/",
            "/api/stats/ads",
            "/ptracking",
            "/get_midroll_info",
            "/gampad/",
            "/ima3.js",
            "/doubleclick/",
            "/adservice/",
            "/popunder",
            "/popads",
            "/pop.js",
            "/pops.js",
            "/pu.js",
            "/afu.php",
            "/invoke.js",
            "/prebid.js",
            "/gpt.js",
            "/adsbygoogle.js",
            "/cookiebot",
            "/onetrust",
            "/consent.js",
            "/fingerprinting",
            "/fingerprint.js",
            "/adblock-detector"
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
            "/sponsored/",
            "/midroll",
            "/preroll",
            "/vast?",
            "/vast/",
            "/vpaid",
            "/zone/",
            "/inpagepush",
            "/sw.js?"
        )

        private val REDIRECT_AD_PATTERNS = listOf(
            "/afu.php",
            "/popunder",
            "/pop.php",
            "/click.php",
            "/go.php",
            "/out.php",
            "/jump.php",
            "/link.php",
            "/redirect?",
            "/adclick",
            "/track/click",
            "/clk?",
            "/pop/",
            "/cpa/",
            "/offers/"
        )

        private val AD_QUERY_MARKERS = listOf(
            "zoneid=",
            "click_id=",
            "clickid=",
            "subid=",
            "bannerid=",
            "adunit=",
            "campaignid=",
            "popunder=",
            "pu="
        )

        private val AGGRESSIVE_3P_PATTERNS = listOf(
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

        private val VIDEO_EMBED_HINTS = listOf(
            "/embed",
            "/player",
            "/e/",
            "/v/",
            "vid",
            "stream",
            "filemoon",
            "megacloud",
            "upcloud",
            "rabbitstream",
            "dokicloud",
            "mcloud",
            "jwplayer",
            "videojs",
            "hls"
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

        fun isCloudflareVerificationUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            val lower = url.lowercase(Locale.ROOT)
            return lower.contains("challenges.cloudflare.com") ||
                lower.contains("/cdn-cgi/challenge-platform") ||
                lower.contains("/cdn-cgi/turnstile") ||
                lower.contains("/cdn-cgi/bm/")
        }

        private val SOCIAL_WIDGET_HOSTS = setOf(
            "connect.facebook.net",
            "platform.twitter.com",
            "platform.x.com",
            "platform.linkedin.com",
            "apis.google.com",
            "assets.pinterest.com",
            "widgets.pinterest.com",
            "buttons.github.io"
        )

        fun isSafeCssSelector(selector: String): Boolean {
            if (selector.isBlank() || selector.length > 160) return false
            // Prevent breaking out of the CSS string literal or injecting scripts
            if (selector.contains('{') || selector.contains('}') ||
                selector.contains(';') || selector.contains('"') ||
                selector.contains('<') || selector.contains('>') ||
                selector.contains('\n') || selector.contains('\r')
            ) return false
            return true
        }

        private val VIDEO_SEGMENT_CDNS = setOf(
            "googlevideo.com",
            "dmcdn.net",
            "ytimg.com",
            "ggpht.com",
            "vimeocdn.com",
            "jtvnw.net"
        )

        fun isVideoSegmentCdn(host: String): Boolean {
            val clean = host.lowercase(Locale.ROOT)
            return VIDEO_SEGMENT_CDNS.any { clean == it || clean.endsWith(".$it") }
        }

        fun isMajorVideoSite(url: String?): Boolean {
            val host = extractHost(url) ?: return false
            return host == "youtube.com" || host.endsWith(".youtube.com") ||
                host == "dailymotion.com" || host.endsWith(".dailymotion.com") ||
                host == "vimeo.com" || host.endsWith(".vimeo.com") ||
                host == "twitch.tv" || host.endsWith(".twitch.tv")
        }

        fun isYouTubeUrl(url: String?): Boolean {
            val host = extractHost(url) ?: return false
            return host == "youtube.com" || host.endsWith(".youtube.com")
        }

        /**
         * Removes the embedded WebView "; wv" token while preserving the TV's real
         * Chromium version so TLS and Sec-CH-UA Client Hints stay consistent.
         */
        fun stripWebViewMarker(rawUa: String?): String {
            if (rawUa.isNullOrBlank()) return ""
            return rawUa
                .replace("; wv", "")
                .replace(Regex("\\s*Version/\\d+\\.\\d+"), "")
                .replace(Regex("\\s{2,}"), " ")
                .trim()
        }

        fun isTrustedCdnHost(host: String): Boolean {
            val clean = host.lowercase(Locale.ROOT)
            return TRUSTED_CDNS.any { clean == it || clean.endsWith(".$it") }
        }

        /**
         * Parses plain domain lines, wildcard "*.domain.com" lines, hosts-file lines
         * ("0.0.0.0 ads.example.com"), or Adblock-style domain lines ("||ads.example.com^").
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
            } else if (line.startsWith("*.")) {
                line = line.removePrefix("*.")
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
