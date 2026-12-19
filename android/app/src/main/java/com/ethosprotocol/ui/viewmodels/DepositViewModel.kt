package com.ethosprotocol.ui

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ethosprotocol.BuildConfig
import com.ethosprotocol.api.ApiCallFailedException
import com.ethosprotocol.api.ApiClient
import com.ethosprotocol.api.ApiErrorMapper
import com.ethosprotocol.api.ApiResult
import com.ethosprotocol.api.NetworkMonitor
import com.ethosprotocol.api.OfflineCache
import com.ethosprotocol.api.TokenProvider
import com.ethosprotocol.models.*
import com.ethosprotocol.models.CreateVaultRequest
import com.ethosprotocol.models.Vault
import com.ethosprotocol.models.TwoFactorMethod
import com.ethosprotocol.models.TwoFactorStatus
import com.ethosprotocol.models.Enable2FARequest
import com.ethosprotocol.models.Enable2FAResponse
import com.ethosprotocol.models.Verify2FARequest
import com.ethosprotocol.models.Verify2FAResponse
import com.ethosprotocol.models.Switch2FARequest
import com.ethosprotocol.models.BackupCodesResponse
import com.ethosprotocol.services.NotificationHelper
import com.ethosprotocol.services.PasskeyException
import com.ethosprotocol.services.PasskeyService
import com.ethosprotocol.services.PendingAction
import com.ethosprotocol.services.PendingActionDao
import com.ethosprotocol.services.PendingActionSyncWorker
import com.ethosprotocol.services.PendingActionType
import com.ethosprotocol.services.VaultAssociationStore
import com.ethosprotocol.services.VaultEventSocket
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import javax.inject.Inject
// --- Deposit ViewModel ---

@Immutable
data class DepositUiState(
    val isLoading: Boolean = false,
    val isSuccess: Boolean = false,
    val error: String? = null
)

@HiltViewModel
class DepositViewModel @Inject constructor(
    private val apiClient: ApiClient
) : ViewModel() {

    private val _state = MutableStateFlow(DepositUiState())
    val state = _state.asStateFlow()

    /**
     * Validates and submits a deposit for [vaultId].
     *
     * [amountXlm] is the user-entered string in XLM (e.g. "5.0"). It is converted
     * to stroops (1 XLM = 10,000,000 stroops) here so the ViewModel owns the
     * parsing/validation logic and the UI only has to display [state].
     */
    fun deposit(vaultId: String, amountXlm: String) {
        // Checked and set synchronously, before launching the coroutine, so a second
        // call arriving before the first request completes (e.g. a fast double-tap)
        // is rejected here rather than racing it — the UI's disabled-button binding
        // on this same flag only takes effect once Compose next recomposes (#937).
        if (_state.value.isLoading) return
        val stroops = parseStroops(amountXlm)
        if (stroops == null || stroops <= 0) {
            _state.update { it.copy(error = "Enter a valid positive XLM amount.") }
            return
        }
        _state.update { it.copy(isLoading = true, error = null) }
        // Generated once and reused for both this attempt and ApiClient.post's one-time
        // replay-recovery retry, so a request that is retried or resubmitted can't move
        // funds twice (#938).
        val idempotencyKey = java.util.UUID.randomUUID().toString()
        viewModelScope.launch {
            when (val result = apiClient.deposit(vaultId, stroops, idempotencyKey = idempotencyKey)) {
                is ApiResult.Success -> _state.update { it.copy(isLoading = false, isSuccess = true) }
                is ApiResult.Error -> _state.update { it.copy(isLoading = false, error = result.message) }
                ApiResult.NetworkUnavailable -> _state.update { it.copy(isLoading = false, error = "No network") }
            }
        }
    }

    fun clearError() = _state.update { it.copy(error = null) }

    /** Converts an XLM string to stroops, or null if the input is invalid. */
    private fun parseStroops(xlm: String): Long? {
        val value = xlm.toDoubleOrNull() ?: return null
        if (!value.isFinite() || value <= 0.0) return null
        val stroops = value * 10_000_000.0
        if (stroops > Long.MAX_VALUE.toDouble()) return null
        return stroops.toLong()
    }
}

