package com.ethosprotocol

import com.ethosprotocol.services.AppVersionChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [AppVersionChecker.compareVersions] (#921) — a pre-release
 * build must not satisfy a minimum-version check it does not actually meet.
 */
class AppVersionCheckerCompareVersionsTest {

    @Test
    fun `a release-candidate ranks below the matching release`() {
        assertTrue(AppVersionChecker.compareVersions("1.0.0-rc1", "1.0.0") < 0)
        assertTrue(AppVersionChecker.compareVersions("1.0.0", "1.0.0-rc1") > 0)
    }

    @Test
    fun `a plain version bump still compares correctly`() {
        assertTrue(AppVersionChecker.compareVersions("1.0.0", "1.0.1") < 0)
        assertTrue(AppVersionChecker.compareVersions("1.0.1", "1.0.0") > 0)
    }

    @Test
    fun `a beta suffix ranks below the matching release`() {
        assertTrue(AppVersionChecker.compareVersions("1.4.0-beta", "1.4.0") < 0)
    }

    @Test
    fun `equal versions with no suffix compare equal`() {
        assertEquals(0, AppVersionChecker.compareVersions("1.0.0", "1.0.0"))
    }

    @Test
    fun `equal versions with the same suffix compare equal`() {
        assertEquals(0, AppVersionChecker.compareVersions("1.0.0-rc1", "1.0.0-rc1"))
    }

    @Test
    fun `a higher numeric version still wins even with a pre-release suffix on either side`() {
        assertTrue(AppVersionChecker.compareVersions("2.0.0-rc1", "1.9.9") > 0)
    }
}
