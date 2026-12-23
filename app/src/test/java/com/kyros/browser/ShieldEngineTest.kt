package com.kyros.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

class ShieldEngineTest {

    private fun createEngine(): ShieldEngine {
        val sampleRules = """
            # comment line
            doubleclick.net
            0.0.0.0 googlesyndication.com
            ||popads.net^
            127.0.0.1 localhost
            ! adblock header
            [Adblock Plus 2.0]
            google-analytics.com
            cdn.cookielaw.org
            fpjs.io
            example-tracker.io/ignore-path-rule
        """.trimIndent()
        return ShieldEngine().apply {
            loadDomainsFromStream(ByteArrayInputStream(sampleRules.toByteArray()))
        }
    }

    @Test
    fun bundledBlocklistLoadsHundredsOfValidDomains() {
        val assetFile = File("src/main/assets/shield_domains.txt")
        assertTrue("Expected shield_domains.txt asset", assetFile.exists())
        val engine = ShieldEngine()
        val count = assetFile.inputStream().use { engine.loadDomainsFromStream(it) }
        assertTrue("Expected >= 350 built-in domains, got $count", count >= 350)
        assertTrue(engine.isDomainBlocked("stats.g.doubleclick.net"))
        assertTrue(engine.isDomainBlocked("cdn.cookielaw.org"))
        assertTrue(engine.isDomainBlocked("api.fpjs.io"))
        assertTrue(engine.isDomainBlocked("acr.samsung.com"))
        assertTrue(engine.isDomainBlocked("coinhive.com"))
    }

    @Test
    fun parsesPlainHostsAndAdblockRules() {
        assertEquals("doubleclick.net", ShieldEngine.parseRuleLine("doubleclick.net"))
        assertEquals("ads.example.com", ShieldEngine.parseRuleLine("0.0.0.0 ads.example.com"))
        assertEquals("popads.net", ShieldEngine.parseRuleLine("||popads.net^"))
        assertNull(ShieldEngine.parseRuleLine("# comment"))
        assertNull(ShieldEngine.parseRuleLine("127.0.0.1 localhost"))
        assertNull(ShieldEngine.parseRuleLine("example.com/path/*"))
        assertNull(ShieldEngine.parseRuleLine("example.com##.ad"))
    }

    @Test
    fun blocksAdsTrackersCookieCmpAndFingerprinters() {
        val engine = createEngine()
        assertTrue(engine.shouldBlockRequest("https://stats.g.doubleclick.net/collect", "https://news.example.com"))
        assertTrue(engine.shouldBlockRequest("https://cdn.cookielaw.org/scripttemplates/otSDKStub.js", "https://news.example.com"))
        assertTrue(engine.shouldBlockRequest("https://fpjs.io/v3/agent.js", "https://news.example.com"))
        assertTrue(engine.shouldBlockRequest("https://serve.popads.net/pop.js", "https://watch.example.com"))
        assertEquals(4, engine.currentPageBlocked.get())
    }

    @Test
    fun aggressiveModeBlocksUnknownThirdPartyScriptsAndFrames() {
        val engine = createEngine()
        engine.shieldLevel = ShieldLevel.STANDARD
        assertFalse(engine.shouldBlockRequest("https://unknown-tracker.biz/metrics", "https://news.example.com", isSubFrame = false))
        assertFalse(engine.shouldBlockRequest("https://unknown-embed.biz/frame", "https://news.example.com", isSubFrame = true))

        engine.shieldLevel = ShieldLevel.AGGRESSIVE
        assertTrue(engine.shouldBlockRequest("https://unknown-tracker.biz/metrics", "https://news.example.com", isSubFrame = false))
        assertTrue(engine.shouldBlockRequest("https://unknown-embed.biz/frame", "https://news.example.com", isSubFrame = true))
        // Trusted CDNs stay working even in Aggressive mode
        assertFalse(engine.shouldBlockRequest("https://cdn.jsdelivr.net/npm/app.css", "https://news.example.com", isSubFrame = false))
    }

    @Test
    fun blocksUnsafeNavigationSchemes() {
        val engine = createEngine()
        assertTrue(engine.isAllowedNavigationScheme("https://kyros.browser"))
        assertTrue(engine.isAllowedNavigationScheme("http://example.org"))
        assertFalse(engine.isAllowedNavigationScheme("javascript:alert(1)"))
        assertFalse(engine.isAllowedNavigationScheme("file:///etc/passwd"))
        assertFalse(engine.isAllowedNavigationScheme("content://com.android.contacts/contacts"))
        assertFalse(engine.isAllowedNavigationScheme("intent://evil#Intent;end"))
        assertFalse(engine.isAllowedNavigationScheme("data:text/html,<script>alert(1)</script>"))
    }

    @Test
    fun allowsNormalFirstPartyAndLocalHosts() {
        val engine = createEngine()
        assertFalse(engine.shouldBlockRequest("https://en.wikipedia.org/wiki/Android_TV", "https://en.wikipedia.org"))
        assertFalse(engine.shouldBlockRequest("http://192.168.1.45:8080/abc", "http://192.168.1.45:8080"))
        assertFalse(engine.shouldBlockRequest("http://localhost:3000/api", "http://localhost:3000"))
    }

    @Test
    fun respectsPerSiteAllowlist() {
        val engine = createEngine()
        assertFalse(engine.toggleSiteShields("https://www.mysite.com/article"))
        assertFalse(engine.shouldBlockRequest("https://doubleclick.net/ad.js", "https://www.mysite.com/article"))
        assertTrue(engine.toggleSiteShields("https://mysite.com"))
        assertTrue(engine.shouldBlockRequest("https://doubleclick.net/ad.js", "https://www.mysite.com/article"))
    }

    @Test
    fun upgradesHttpToHttpsExceptLan() {
        val engine = createEngine()
        assertEquals("https://example.org/page", engine.upgradeToHttps("http://example.org/page"))
        assertEquals("http://192.168.1.1/login", engine.upgradeToHttps("http://192.168.1.1/login"))
        assertEquals("http://10.0.0.5:8080/ui", engine.upgradeToHttps("http://10.0.0.5:8080/ui"))
        assertEquals("http://nas.local/files", engine.upgradeToHttps("http://nas.local/files"))
    }

    @Test
    fun stripsCommonTrackingQueryParameters() {
        val engine = createEngine()
        val dirty = "https://example.com/post?id=42&utm_source=x&fbclid=abc123&gclid=xyz&ttclid=99&page=2#top"
        assertEquals("https://example.com/post?id=42&page=2#top", engine.stripTrackingParams(dirty))

        val onlyTrackers = "https://example.com/watch?utm_medium=email&si=999"
        assertEquals("https://example.com/watch", engine.stripTrackingParams(onlyTrackers))
    }

    @Test
    fun parsesWildcardDomainsAndBlocksAdRedirects() {
        assertEquals("doubleclick.net", ShieldEngine.parseRuleLine("*.doubleclick.net"))
        assertEquals("otieu.com", ShieldEngine.parseRuleLine("*.otieu.com"))

        val engine = createEngine()
        assertTrue(engine.shouldBlockNavigation("https://serve.popads.net/go", "https://stream.example.com", isRedirect = false))
        assertTrue(engine.shouldBlockNavigation("https://random-ad-host.xyz/afu.php?zoneid=123", "https://stream.example.com", isRedirect = true))
        assertTrue(engine.shouldBlockNavigation("https://random-ad-host.xyz/click.php?subid=abc", "https://stream.example.com", isRedirect = false))
        assertFalse(engine.shouldBlockNavigation("https://stream.example.com/watch/movie-1", "https://stream.example.com", isRedirect = false))
        assertFalse(engine.shouldBlockNavigation("https://en.wikipedia.org/wiki/Cinema", "https://stream.example.com", isRedirect = false))
    }

    @Test
    fun generatesCosmeticCookieBannerAndAntiPopunderScripts() {
        val engine = createEngine()
        val cosmetic = engine.buildCosmeticHideScript()
        assertTrue(cosmetic.contains("adsbygoogle"))
        assertTrue(cosmetic.contains("onetrust-consent-sdk"))
        assertTrue(cosmetic.contains("CybotCookiebotDialog"))
        assertTrue(cosmetic.contains("overflow-y:auto!important"))
        assertFalse(cosmetic.contains("position:static!important"))

        val shim = engine.buildPrivacyShimScript(
            blockPopups = true,
            blockAllCookies = true,
            antiFingerprint = true
        )
        assertTrue(shim.contains("globalPrivacyControl"))
        assertTrue(shim.contains("window.open"))
        assertTrue(shim.contains("atOptions"))
        assertTrue(shim.contains("cleanOverlays"))
        assertTrue(shim.contains("document,'cookie'"))
        assertTrue(shim.contains("deviceMemory"))
        assertFalse(shim.contains("getImageData"))
    }

    @Test
    fun cloudflareAndYouTubeMusicHelpersWorkCorrectly() {
        val engine = createEngine()
        engine.shieldLevel = ShieldLevel.AGGRESSIVE
        assertTrue(ShieldEngine.isCloudflareVerificationUrl("https://challenges.cloudflare.com/turnstile/v0/api.js"))
        assertTrue(ShieldEngine.isCloudflareVerificationUrl("https://flixbaba.st/cdn-cgi/challenge-platform/h/b"))
        assertFalse(
            engine.shouldBlockRequest(
                "https://challenges.cloudflare.com/turnstile/v0/api.js",
                "https://flixbaba.st",
                isSubFrame = true
            )
        )

        assertEquals(
            "Mozilla/5.0 (Linux; Android 11; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/119.0.6045.193 Mobile Safari/537.36",
            ShieldEngine.stripWebViewMarker(
                "Mozilla/5.0 (Linux; Android 11; TV; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/119.0.6045.193 Mobile Safari/537.36"
            )
        )

        assertTrue(ShieldEngine.isYouTubeUrl("https://music.youtube.com/watch?v=abc"))
        assertTrue(ShieldEngine.isYouTubeUrl("https://m.youtube.com"))
        assertFalse(ShieldEngine.isYouTubeUrl("https://notyoutube.com"))

        val ytSkip = engine.buildYouTubeAdSkipScript()
        assertTrue(ytSkip.contains("adPlacements"))
        assertTrue(ytSkip.contains("/youtubei/v1/player"))
        assertTrue(ytSkip.contains("cleanHeaders.delete('content-length')"))
        assertTrue(ytSkip.contains("cleanHeaders.delete('content-encoding')"))
        assertTrue(ytSkip.contains("offsetParent!==null"))
        assertTrue(ytSkip.contains("playbackRate=16"))
    }

    @Test
    fun bundledHostsContainsTensOfThousandsOfRules() {
        val hostsFile = File("src/main/assets/bundled_hosts.txt")
        assertTrue("Expected bundled_hosts.txt", hostsFile.exists())
        val engine = ShieldEngine()
        val count = hostsFile.inputStream().use { engine.loadDomainsFromStream(it) }
        assertTrue("Expected >= 50,000 bundled hosts, got $count", count >= 50_000)
    }

    @Test
    fun smoothVideoBoostAndCdnFastPathWorkCorrectly() {
        val engine = createEngine()
        assertTrue(ShieldEngine.isVideoSegmentCdn("rr3---sn-abc.googlevideo.com"))
        assertTrue(ShieldEngine.isVideoSegmentCdn("s1.dmcdn.net"))
        assertFalse(ShieldEngine.isVideoSegmentCdn("doubleclick.net"))
        assertFalse(
            engine.shouldBlockRequest(
                "https://rr3---sn-abc.googlevideo.com/videoplayback?id=1",
                "https://m.youtube.com"
            )
        )
        assertTrue(ShieldEngine.isMajorVideoSite("https://www.dailymotion.com/video/x123"))
        assertTrue(ShieldEngine.isMajorVideoSite("https://m.youtube.com"))
        assertTrue(ShieldEngine.isMajorVideoSite("https://music.youtube.com"))

        val smooth = engine.buildSmoothVideoScript()
        assertTrue(smooth.contains("HEAVY_CODECS"))
        assertTrue(smooth.contains("av01"))
        assertTrue(smooth.contains("MediaSource.isTypeSupported"))
        assertTrue(smooth.contains("canPlayType"))
        assertTrue(smooth.contains("cinematics"))

        val shim = engine.buildPrivacyShimScript(blockPopups = true, blockAllCookies = false, antiFingerprint = false)
        assertTrue(shim.contains("body > div, body > a, body > section"))
        assertTrue(shim.contains("dailymotion.com"))

        val ytSkip = engine.buildYouTubeAdSkipScript()
        assertTrue(ytSkip.contains("XMLHttpRequest.prototype.open"))
        assertTrue(ytSkip.contains("XMLHttpRequest.prototype.send"))

        val cosmetic = engine.buildCosmeticHideScript()
        assertTrue(cosmetic.contains("__kyrosAdSweep"))
        assertTrue(cosmetic.contains("iframe[title*='advertisement' i]"))

        assertTrue(engine.shouldBlockRequest("https://example.org/api/stats/ads?id=1", "https://m.youtube.com"))
        assertTrue(engine.shouldBlockRequest("https://cdn.other.net/ima3.js", "https://news.example.com"))
        assertTrue(engine.shouldBlockRequest("https://cdn.other.net/get_midroll_info", "https://m.youtube.com"))
    }

    @Test
    fun shieldsSettingsModesAndCustomRulesWork() {
        val engine = createEngine()

        // ShieldLevel.DISABLED allows everything
        engine.shieldLevel = ShieldLevel.DISABLED
        assertFalse(engine.shouldBlockRequest("https://doubleclick.net/ad.js", "https://news.example.com"))
        assertFalse(engine.shouldBlockNavigation("https://popads.net/go", "https://news.example.com"))

        // Adblock-Only mode disables HTTPS upgrade & tracking parameter stripping
        engine.shieldLevel = ShieldLevel.AGGRESSIVE
        engine.adblockOnlyMode = true
        assertEquals("http://example.org/page", engine.upgradeToHttps("http://example.org/page"))
        assertEquals("https://example.org/?utm_source=x", engine.stripTrackingParams("https://example.org/?utm_source=x"))
        assertTrue(engine.shouldBlockRequest("https://doubleclick.net/ad.js", "https://news.example.com"))
        engine.adblockOnlyMode = false

        // Social widgets filter
        engine.blockSocialWidgetsEnabled = true
        assertTrue(engine.shouldBlockRequest("https://platform.twitter.com/widgets.js", "https://news.example.com"))
        engine.blockSocialWidgetsEnabled = false
        assertFalse(engine.shouldBlockRequest("https://platform.twitter.com/widgets.js", "https://news.example.com"))

        // Custom CSS selector safety & private window gate
        assertTrue(ShieldEngine.isSafeCssSelector(".popup-banner"))
        assertFalse(ShieldEngine.isSafeCssSelector("div{color:red};<script>"))
        assertTrue(engine.addCustomElementSelector(".annoying-bar"))
        assertNull(engine.buildCustomElementBlockScript(isPrivate = true, allowInPrivate = false))
        assertTrue(engine.buildCustomElementBlockScript(isPrivate = true, allowInPrivate = true)!!.contains(".annoying-bar"))
        assertTrue(engine.buildCustomElementBlockScript(isPrivate = false, allowInPrivate = false)!!.contains(".annoying-bar"))

        // Custom domain rules text loader
        val added = engine.loadCustomRulesText("my-custom-ad.biz\n# ignore\n0.0.0.0 second-ad.net")
        assertEquals(2, added)
        assertTrue(engine.isDomainBlocked("sub.my-custom-ad.biz"))
        assertTrue(engine.isDomainBlocked("second-ad.net"))
    }
}
