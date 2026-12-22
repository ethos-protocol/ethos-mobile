package com.example.app.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Represents a single active session for the signed-in account.
 */
data class Session(
    val id: String,
    val deviceName: String,
    val lastActive: String,
    val isCurrent: Boolean = false
)

/**
 * ViewModel backing the Android session list screen. Exposes the list of
 * sessions and supports revoking a session, which removes it from the list.
 */
class SessionsViewModel(
    private val onRevoke: suspend (String) -> Unit = {}
) : ViewModel() {

    private val _sessions = MutableStateFlow<List<Session>>(emptyList())
    val sessions: StateFlow<List<Session>> = _sessions.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    fun loadSessions(initial: List<Session> = emptyList()) {
        _sessions.value = initial
    }

    fun revokeSession(sessionId: String) {
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                onRevoke(sessionId)
                _sessions.value = _sessions.value.filterNot { it.id == sessionId }
            } catch (e: Exception) {
                _error.value = e.message ?: "Failed to revoke session"
            } finally {
                _isLoading.value = false
            }
        }
    }
}
