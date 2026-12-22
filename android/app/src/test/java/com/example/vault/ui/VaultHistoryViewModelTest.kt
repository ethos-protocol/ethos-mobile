package com.example.vault.ui

import com.handsoff.vault.ui.VaultHistoryViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VaultHistoryViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `loads second page when cursor is present`() = runTest(dispatcher) {
        val firstPage = listOf(
            VaultHistoryEntry(id = "1", action = "deposit", timestamp = 1L),
            VaultHistoryEntry(id = "2", action = "withdraw", timestamp = 2L)
        )
        val secondPage = listOf(
            VaultHistoryEntry(id = "3", action = "deposit", timestamp = 3L)
        )

        val repository = FakeVaultHistoryRepository(
            pages = listOf(
                VaultHistoryPage(entries = firstPage, nextCursor = "cursor-2"),
                VaultHistoryPage(entries = secondPage, nextCursor = null)
            )
        )
        val viewModel = VaultHistoryViewModel(repository)

        viewModel.loadNextPage()
        advanceUntilIdle()

        assertEquals(firstPage, viewModel.uiState.value.entries)
        assertNotNull(viewModel.uiState.value.nextCursor)

        viewModel.loadNextPage()
        advanceUntilIdle()

        assertEquals(firstPage + secondPage, viewModel.uiState.value.entries)
        assertEquals(null, viewModel.uiState.value.nextCursor)
        assertEquals(2, repository.requestedCursors.size)
        assertEquals(null, repository.requestedCursors[0])
        assertEquals("cursor-2", repository.requestedCursors[1])
    }

    private class FakeVaultHistoryRepository(
        private val pages: List<VaultHistoryPage>
    ) : VaultHistoryRepository {
        val requestedCursors = mutableListOf<String?>()

        override suspend fun getHistory(vaultId: String, cursor: String?): VaultHistoryPage {
            requestedCursors.add(cursor)
            return pages[requestedCursors.size - 1]
        }
    }
}
