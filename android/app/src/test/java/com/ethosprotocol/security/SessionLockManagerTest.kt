package com.ethosprotocol.security

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

class SessionLockManagerTest {

    /** Fake monotonic clock; advanced explicitly so no test needs real time or Thread.sleep. */
    private var fakeNow = 1_000_000_000L

    @Before
    fun setUp() {
        SessionLockManager.clock = { fakeNow }
        // Reset to a clean unlocked state with the default timeout before each test.
        SessionLockManager.timeoutMs = 5 * 60 * 1_000L
        SessionLockManager.isLocked.value = false
        SessionLockManager.lastActivityTime = SessionLockManager.clock()
        SessionLockManager.lastRefreshTime = null
        SessionLockManager.refreshHandler = null
    }

    @After
    fun tearDown() {
        // Restore defaults so other tests are not affected.
        SessionLockManager.isLocked.value = false
        SessionLockManager.timeoutMs = 5 * 60 * 1_000L
        SessionLockManager.lastActivityTime = SessionLockManager.clock()
        SessionLockManager.lastRefreshTime = null
        SessionLockManager.refreshHandler = null
    }

    // -------------------------------------------------------------------------
    // testNoLockBeforeTimeout
    // -------------------------------------------------------------------------

    /**
     * When the app foregrounds before the timeout has elapsed, the session
     * must NOT be locked.
     */
    @Test
    fun testNoLockBeforeTimeout() {
        // Seed lastActivityTime to 60 s ago with a 300 s (300_000 ms) timeout.
        SessionLockManager.timeoutMs = 300_000L
        SessionLockManager.lastActivityTime = SessionLockManager.clock() - 60_000L

        SessionLockManager.onAppForeground()

        assertFalse(
            "Session should NOT be locked when only 60 s have elapsed with a 300 s timeout",
            SessionLockManager.isLocked.value
        )
    }

    // -------------------------------------------------------------------------
    // testLockAfterTimeout
    // -------------------------------------------------------------------------

    /**
     * When the app foregrounds after the timeout has been exceeded, the session
     * MUST be locked.
     */
    @Test
    fun testLockAfterTimeout() {
        // Seed lastActivityTime to 301 s ago — just over the 300 s (300_000 ms) limit.
        SessionLockManager.timeoutMs = 300_000L
        SessionLockManager.lastActivityTime = SessionLockManager.clock() - 301_000L

        SessionLockManager.onAppForeground()

        assertTrue(
            "Session MUST be locked when 301 s have elapsed with a 300 s timeout",
            SessionLockManager.isLocked.value
        )
    }

    /**
     * Boundary: elapsed time exactly equal to the timeout should also lock.
     */
    @Test
    fun testLockAtExactTimeout() {
        SessionLockManager.timeoutMs = 300_000L
        SessionLockManager.lastActivityTime = SessionLockManager.clock() - 300_000L

        SessionLockManager.onAppForeground()

        assertTrue(
            "Session MUST be locked when elapsed time equals the timeout exactly",
            SessionLockManager.isLocked.value
        )
    }

    // -------------------------------------------------------------------------
    // testUnlockResetsLock
    // -------------------------------------------------------------------------

    /**
     * After [SessionLockManager.unlock] is called, [SessionLockManager.isLocked]
     * must be `false` and the inactivity clock must be reset so that a
     * subsequent immediate foreground check does not re-lock the session.
     */
    @Test
    fun testUnlockResetsLock() {
        // Put the session into a locked state.
        SessionLockManager.timeoutMs = 300_000L
        SessionLockManager.lastActivityTime = SessionLockManager.clock() - 600_000L
        SessionLockManager.onAppForeground()
        assertTrue("Pre-condition: session should be locked", SessionLockManager.isLocked.value)

        SessionLockManager.unlock()

        assertFalse(
            "isLocked should be false immediately after unlock()",
            SessionLockManager.isLocked.value
        )

        // Simulate a near-instant return to foreground (0 ms elapsed after unlock).
        SessionLockManager.onAppForeground()
        assertFalse(
            "Session should NOT re-lock immediately after unlock() resets the clock",
            SessionLockManager.isLocked.value
        )
    }

    // -------------------------------------------------------------------------
    // recordActivity prevents lock
    // -------------------------------------------------------------------------

    /**
     * [SessionLockManager.recordActivity] resets the clock; a foreground check
     * after recording activity should not lock even if the seeded time was stale.
     */
    @Test
    fun testRecordActivityPreventsLock() {
        SessionLockManager.timeoutMs = 300_000L
        SessionLockManager.lastActivityTime = SessionLockManager.clock() - 600_000L

        // User interacts — clock is reset to now.
        SessionLockManager.recordActivity()
        SessionLockManager.onAppForeground()

        assertFalse(
            "Session should NOT lock after recordActivity() refreshes the clock",
            SessionLockManager.isLocked.value
        )
    }

    // -------------------------------------------------------------------------
    // onAppBackground refreshes the clock
    // -------------------------------------------------------------------------

    /**
     * [SessionLockManager.onAppBackground] should refresh [lastActivityTime] so
     * that a brief background trip does not trigger a lock on the next foreground.
     */
    @Test
    fun testOnAppBackgroundRefreshesClock() {
        SessionLockManager.timeoutMs = 300_000L
        // Stale activity time — if onAppBackground didn't reset the clock this
        // foreground check would lock the session.
        SessionLockManager.lastActivityTime = SessionLockManager.clock() - 600_000L

        SessionLockManager.onAppBackground()
        // Return to foreground almost immediately (< 1 ms).
        SessionLockManager.onAppForeground()

        assertFalse(
            "onAppBackground() should reset the clock so a brief background trip doesn't lock",
            SessionLockManager.isLocked.value
        )
    }

    @Test
    fun testRefreshToken_networkExceptionDoesNotLockSession() {
        SessionLockManager.refreshHandler = { throw IOException("offline") }

        assertFalse(SessionLockManager.refreshToken())
        assertFalse("A transient network failure must not lock the session", SessionLockManager.isLocked.value)
    }

    @Test
    fun testRefreshToken_authenticationFailureLocksSession() {
        SessionLockManager.refreshHandler = { SessionLockManager.RefreshResult.AUTHENTICATION_FAILED }

        assertFalse(SessionLockManager.refreshToken())
        assertTrue("An explicit refresh rejection must lock the session", SessionLockManager.isLocked.value)
    }

    // #927: a programming error in the refresh handler (anything that isn't the IOException
    // that #649 already carves out above) must fail closed immediately rather than being
    // treated as a retryable transient failure — nothing else in this class would ever flip
    // isLocked back on, so treating it as TEMPORARY_FAILURE left the session unlocked forever.
    // There is no retry-count mechanism in this class to drive to a limit: the fix is to lock
    // on the very first such exception, which trivially satisfies "locks after the retry
    // limit" since zero retries are permitted for a non-network failure.
    @Test
    fun testRefreshToken_unexpectedExceptionLocksSessionImmediately() {
        SessionLockManager.refreshHandler = { throw NullPointerException("bug in refresh handler") }

        assertFalse(SessionLockManager.refreshToken())
        assertTrue(
            "An unexpected (non-network) exception from the refresh handler must fail closed",
            SessionLockManager.isLocked.value
        )
    }

    @Test
    fun testRefreshToken_unexpectedExceptionLocksOnEveryAttempt() {
        SessionLockManager.refreshHandler = { throw IllegalStateException("bug in refresh handler") }

        SessionLockManager.refreshToken()
        SessionLockManager.unlock()
        SessionLockManager.refreshToken()

        assertTrue(
            "A repeatedly-throwing handler must keep failing closed, not silently stay unlocked",
            SessionLockManager.isLocked.value
        )
    }
}
