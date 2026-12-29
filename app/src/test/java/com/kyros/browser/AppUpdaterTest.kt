package com.kyros.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun versionComparisonWorksAcrossSemanticVersions() {
        assertTrue(AppUpdater.isNewerVersion("v1.6.1", "1.6.0"))
        assertTrue(AppUpdater.isNewerVersion("v1.10.0", "1.9.9"))
        assertTrue(AppUpdater.isNewerVersion("v2.0.0", "1.9.9"))
        assertFalse(AppUpdater.isNewerVersion("v1.6.0", "1.6.0"))
        assertFalse(AppUpdater.isNewerVersion("1.5.1", "1.6.0"))
        assertFalse(AppUpdater.isNewerVersion("v1.6.0-beta", "1.6.0"))
    }
}
