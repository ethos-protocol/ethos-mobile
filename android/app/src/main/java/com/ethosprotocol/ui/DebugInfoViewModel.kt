package com.ethosprotocol.ui

import androidx.lifecycle.ViewModel
import com.ethosprotocol.api.NetworkMonitor
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/**
 * Backs the debug-only app info screen (#427, #941). It exposes the real
 * [NetworkMonitor] so the screen can show live connectivity status.
 */
@HiltViewModel
class DebugInfoViewModel @Inject constructor(
    val networkMonitor: NetworkMonitor,
) : ViewModel()
