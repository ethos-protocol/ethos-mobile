package com.ethosprotocol.services

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Minimal unblocking stub. CheckInReminderWorker (#421) has called `pendingCheckInStore.add(
 * vaultId)` since commit a8345f0, but this class was never actually added, so the worker (and
 * any test of it) could not compile. Only the one real call site's shape — `add(vaultId)` — is
 * implemented here; #421's own badge-count/dismiss read API is a separate, larger piece of that
 * feature and is intentionally left for its own implementation rather than guessed at here.
 */
@Singleton
class PendingCheckInStore @Inject constructor() {
    private val pendingVaultIds = ConcurrentHashMap.newKeySet<String>()

    fun add(vaultId: String) {
        pendingVaultIds.add(vaultId)
    }
}
