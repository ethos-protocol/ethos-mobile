package com.ethosprotocol.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ethosprotocol.services.UpdateStatus

/**
 * Renders the forced-update gate / optional-update banner on top of the rest
 * of the app, driven by [AppVersionCheckViewModel]. Placed at the root of the
 * navigation tree so a [UpdateStatus.ForcedUpdate] blocks every screen (#920).
 */
@Composable
fun AppVersionGate(vm: AppVersionCheckViewModel = hiltViewModel()) {
    val status by vm.status.collectAsStateWithLifecycle()

    when (val current = status) {
        is UpdateStatus.ForcedUpdate -> ForcedUpdateScreen(latestVersion = current.latest)
        is UpdateStatus.OptionalUpdate -> {
            if (vm.shouldShowOptionalUpdate(current.latest)) {
                OptionalUpdateBanner(
                    latestVersion = current.latest,
                    onDismiss = { vm.dismissOptionalUpdate(current.latest) }
                )
            }
        }
        UpdateStatus.UpToDate, UpdateStatus.Unknown -> Unit
    }
}

/** Full-screen, non-dismissible: the installed version is below the server's minimum. */
@Composable
private fun ForcedUpdateScreen(latestVersion: String) {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(Icons.Default.SystemUpdate, contentDescription = null)
            Text("Update Required", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Version $latestVersion is required to continue using Ethos-Protocol. " +
                    "Please update from the Play Store.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 8.dp)
            )
            Button(
                onClick = { /* deep link to Play Store listing is out of scope for #920 */ },
                modifier = Modifier.padding(top = 24.dp)
            ) {
                Text("Update Now")
            }
        }
    }
}

/** Dismissible: a newer version exists but the installed one still meets the minimum. */
@Composable
private fun OptionalUpdateBanner(latestVersion: String, onDismiss: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Version $latestVersion is available.",
                    style = MaterialTheme.typography.bodyMedium
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Dismiss")
                }
            }
        }
    }
}
