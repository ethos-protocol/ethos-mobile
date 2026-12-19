package com.ethosprotocol

import com.ethosprotocol.services.AppVersionChecker
import com.ethosprotocol.services.UpdateStatus
import com.ethosprotocol.ui.AppVersionCheckViewModel
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for [AppVersionCheckViewModel] (#920) — the ViewModel that wires
 * [AppVersionChecker] into app startup/foreground so a server-published forced
 * update actually reaches the UI instead of having no caller at all.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppVersionCheckViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val checker: AppVersionChecker = mockk()

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun teardown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `UpToDate status is exposed as-is after the initial check`() = runTest {
        coEvery { checker.check() } returns UpdateStatus.UpToDate

        val vm = AppVersionCheckViewModel(checker)

        assertEquals(UpdateStatus.UpToDate, vm.status.value)
    }

    @Test
    fun `ForcedUpdate status is exposed as-is after the initial check`() = runTest {
        coEvery { checker.check() } returns UpdateStatus.ForcedUpdate(latest = "2.0.0")

        val vm = AppVersionCheckViewModel(checker)

        assertEquals(UpdateStatus.ForcedUpdate(latest = "2.0.0"), vm.status.value)
    }

    @Test
    fun `OptionalUpdate status is exposed as-is after the initial check`() = runTest {
        coEvery { checker.check() } returns UpdateStatus.OptionalUpdate(latest = "1.5.0")

        val vm = AppVersionCheckViewModel(checker)

        assertEquals(UpdateStatus.OptionalUpdate(latest = "1.5.0"), vm.status.value)
    }

    @Test
    fun `Unknown status is exposed as-is when the server call fails`() = runTest {
        coEvery { checker.check() } returns UpdateStatus.Unknown

        val vm = AppVersionCheckViewModel(checker)

        assertEquals(UpdateStatus.Unknown, vm.status.value)
    }

    @Test
    fun `recheck re-runs the checker so a later foreground resume can pick up a new status`() = runTest {
        coEvery { checker.check() } returns UpdateStatus.UpToDate
        val vm = AppVersionCheckViewModel(checker)
        assertEquals(UpdateStatus.UpToDate, vm.status.value)

        coEvery { checker.check() } returns UpdateStatus.OptionalUpdate(latest = "1.6.0")
        vm.recheck()

        assertEquals(UpdateStatus.OptionalUpdate(latest = "1.6.0"), vm.status.value)
    }

    @Test
    fun `dismissing an optional update hides only that version`() = runTest {
        coEvery { checker.check() } returns UpdateStatus.OptionalUpdate(latest = "1.6.0")
        val vm = AppVersionCheckViewModel(checker)

        assertTrue(vm.shouldShowOptionalUpdate("1.6.0"))
        vm.dismissOptionalUpdate("1.6.0")
        assertFalse(vm.shouldShowOptionalUpdate("1.6.0"))
        assertTrue(vm.shouldShowOptionalUpdate("1.7.0"))
    }
}
