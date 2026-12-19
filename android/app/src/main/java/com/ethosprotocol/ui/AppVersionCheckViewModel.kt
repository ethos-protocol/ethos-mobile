package com.ethosprotocol.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ethosprotocol.services.AppVersionChecker
import com.ethosprotocol.services.UpdateStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Runs [AppVersionChecker] at startup and whenever the app returns to the
 * foreground, so a forced-update gate published by the server actually takes
 * effect instead of only being reachable from `AppModule`'s provider (#920).
 */
@HiltViewModel
class AppVersionCheckViewModel @Inject constructor(
    private val checker: AppVersionChecker
) : ViewModel() {

    private val _status = MutableStateFlow<UpdateStatus>(UpdateStatus.Unknown)
    val status: StateFlow<UpdateStatus> = _status.asStateFlow()

    private var dismissedOptionalVersion: String? = null

    init {
        recheck()
    }

    /** Re-runs the version check. Call on startup and on every foreground resume. */
    fun recheck() {
        viewModelScope.launch {
            _status.value = checker.check()
        }
    }

    /** Dismisses the optional-update banner until a newer version is published. */
    fun dismissOptionalUpdate(latest: String) {
        dismissedOptionalVersion = latest
    }

    /** Whether the optional-update banner should currently be shown. */
    fun shouldShowOptionalUpdate(latest: String): Boolean = dismissedOptionalVersion != latest
}
