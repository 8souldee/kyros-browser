package com.kyros.browser

import com.kyros.browser.nuvio.NuvioAddonClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NuvioAddonClientTest {

    @Test
    fun normalizeBaseUrl_enforcesHttpsAndStripsManifest() {
        assertEquals(
            "https://v3-cinemeta.strem.io",
            NuvioAddonClient.normalizeBaseUrl("https://v3-cinemeta.strem.io/manifest.json")
        )
        assertEquals(
            "https://addon.example.com/path",
            NuvioAddonClient.normalizeBaseUrl("stremio://addon.example.com/path/manifest.json")
        )
        assertNull(NuvioAddonClient.normalizeBaseUrl("http://insecure.example.com/manifest.json"))
    }

    @Test
    fun extractQualityBadge_detectsResolutions() {
        assertEquals("4K", NuvioAddonClient.extractQualityBadge("Addon 2160p HDR10"))
        assertEquals("1080p", NuvioAddonClient.extractQualityBadge("Stream 1080p BluRay"))
        assertEquals("720p", NuvioAddonClient.extractQualityBadge("Fast 720p"))
        assertEquals("HD", NuvioAddonClient.extractQualityBadge("Standard Stream"))
    }
}
