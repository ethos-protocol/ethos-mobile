package com.example.app.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * View model backing the Android passkey management screen.
 *
 * Exposes the list of registered passkey credentials and a remove action that
 * delegates to the existing delete path and refreshes the list afterwards.
 */
class PasskeyManagementViewModel(
    private val repository: PasskeyRepository
) : ViewModel() {

    private val _credentials = MutableStateFlow<List<PasskeyCredential>>(emptyList())
    val credentials: StateFlow<List<PasskeyCredential>> = _credentials.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    init {
        refresh()
    }

    /** Reloads the registered passkey credentials from the repository. */
    fun refresh() {
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                _credentials.value = repository.listCredentials()
            } catch (e: Exception) {
                _error.value = e.message ?: "Failed to load passkeys"
            } finally {
                _isLoading.value = false
            }
        }
    }

    /**
     * Removes the given credential via the existing delete path and refreshes
     * the list so the UI reflects the removal.
     */
    fun removeCredential(credential: PasskeyCredential) {
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                repository.deleteCredential(credential.id)
                _credentials.value = repository.listCredentials()
            } catch (e: Exception) {
                _error.value = e.message ?: "Failed to remove passkey"
            } finally {
                _isLoading.value = false
            }
        }
    }
}
