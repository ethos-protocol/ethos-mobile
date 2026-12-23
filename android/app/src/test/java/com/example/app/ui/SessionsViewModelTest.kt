package com.example.app.ui

import com.example.app.ui.viewmodels.SessionsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionsViewModelTest {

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
    fun revokingSessionRemovesItsRow() = runTest(dispatcher) {
        val viewModel = SessionsViewModel()
        advanceUntilIdle()

        val initialSessions = viewModel.sessions.value
        assertFalse("Expected at least one session to revoke", initialSessions.isEmpty())

        val target = initialSessions.first()
        viewModel.revokeSession(target.id)
        advanceUntilIdle()

        val remaining = viewModel.sessions.value
        assertEquals(initialSessions.size - 1, remaining.size)
        assertFalse(
            "Revoked session should no longer be listed",
            remaining.any { it.id == target.id }
        )
    }
}
