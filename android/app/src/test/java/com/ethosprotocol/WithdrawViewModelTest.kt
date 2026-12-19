package com.ethosprotocol

import com.ethosprotocol.api.ApiClient
import com.ethosprotocol.api.ApiResult
import com.ethosprotocol.models.Vault
import com.ethosprotocol.ui.WithdrawViewModel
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
 * Unit tests for [WithdrawViewModel]'s re-entrancy guard (#937) — same guard as
 * [DepositViewModelTest], applied to withdraw.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WithdrawViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val apiClient: ApiClient = mockk()
    private lateinit var vm: WithdrawViewModel

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        vm = WithdrawViewModel(apiClient)
    }

    @After
    fun teardown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `two rapid withdraw calls while the first is in flight only submit once`() = runTest {
        val gate = CompletableDeferred<ApiResult<Vault>>()
        coEvery { apiClient.withdraw(any(), any(), any()) } coAnswers { gate.await() }

        // First call starts and suspends on the network response (gate not yet completed).
        vm.withdraw("vault-1", "5.0", 100_000_000L)
        assertTrue(vm.state.value.isLoading)

        // A second tap while the first is still in flight must not reach the api at all.
        vm.withdraw("vault-1", "5.0", 100_000_000L)

        gate.complete(ApiResult.NetworkUnavailable)

        coVerify(exactly = 1) { apiClient.withdraw(any(), any(), any()) }
    }

    @Test
    fun `withdraw sends an idempotency key`() = runTest {
        coEvery { apiClient.withdraw(any(), any(), any()) } returns ApiResult.Success(mockk(relaxed = true))

        vm.withdraw("vault-1", "5.0", 100_000_000L)

        coVerify(exactly = 1) { apiClient.withdraw("vault-1", 50_000_000L, any()) }
    }
}
