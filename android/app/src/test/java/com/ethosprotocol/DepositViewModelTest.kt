package com.ethosprotocol

import com.ethosprotocol.api.ApiClient
import com.ethosprotocol.api.ApiResult
import com.ethosprotocol.models.Vault
import com.ethosprotocol.ui.DepositViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for [DepositViewModel]'s re-entrancy guard (#937) — a second call to
 * [DepositViewModel.deposit] while the first is still in flight must not send a
 * second request, since the UI's disabled-button binding on `isLoading` only takes
 * effect on the next recomposition, not synchronously.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DepositViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val apiClient: ApiClient = mockk()
    private lateinit var vm: DepositViewModel

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        vm = DepositViewModel(apiClient)
    }

    @After
    fun teardown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `two rapid deposit calls while the first is in flight only submit once`() = runTest {
        val gate = CompletableDeferred<ApiResult<Vault>>()
        coEvery { apiClient.deposit(any(), any(), any()) } coAnswers { gate.await() }

        // First call starts and suspends on the network response (gate not yet completed).
        vm.deposit("vault-1", "5.0")
        assertTrue(vm.state.value.isLoading)

        // A second tap while the first is still in flight must not reach the api at all.
        vm.deposit("vault-1", "5.0")

        gate.complete(ApiResult.NetworkUnavailable)

        coVerify(exactly = 1) { apiClient.deposit(any(), any(), any()) }
    }

    @Test
    fun `deposit sends the same idempotency key it was called with once`() = runTest {
        coEvery { apiClient.deposit(any(), any(), any()) } returns ApiResult.Success(mockk(relaxed = true))

        vm.deposit("vault-1", "5.0")

        coVerify(exactly = 1) { apiClient.deposit("vault-1", 50_000_000L, any()) }
    }
}
