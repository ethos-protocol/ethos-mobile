package com.handsoff.vault.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.handsoff.vault.data.model.Vault
import com.handsoff.vault.ui.components.VaultCard

/**
 * Screen shown when the app is opened via a deep link.
 *
 * Supports two actions:
 *  - [DeepLinkAction.VIEW_DETAILS]: show the vault card with working check-in and detail handlers.
 *  - [DeepLinkAction.CHECK_IN]: trigger check-in for the vault.
 */
@Composable
fun VaultDeepLinkScreen(
    vaultId: String,
    action: DeepLinkAction,
    vault: Vault?,
    isLoading: Boolean,
    onCheckIn: (Vault) -> Unit,
    onViewDetails: (Vault) -> Unit,
    onError: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var checkInTriggered by remember(vaultId, action) { mutableStateOf(false) }

    LaunchedEffect(vaultId, action, vault) {
        if (action == DeepLinkAction.CHECK_IN && vault != null && !checkInTriggered) {
            checkInTriggered = true
            onCheckIn(vault)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when {
            isLoading -> {
                CircularProgressIndicator()
                Text(
                    text = "Loading vault...",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }

            vault == null -> {
                Text(
                    text = "Vault not found",
                    style = MaterialTheme.typography.titleMedium,
                )
                LaunchedEffect(vaultId) {
                    onError("Vault not found: $vaultId")
                }
            }

            else -> {
                VaultCard(
                    vault = vault,
                    onClick = { onViewDetails(vault) },
                    onCheckIn = { onCheckIn(vault) },
                )
            }
        }
    }
}

/** Actions that can be requested via a deep link. */
enum class DeepLinkAction {
    VIEW_DETAILS,
    CHECK_IN,
}
