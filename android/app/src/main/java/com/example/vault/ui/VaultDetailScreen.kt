package com.example.vault.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.vault.ui.VaultHistoryViewModel

@Composable
fun VaultDetailScreen(
    vaultId: String,
    onBack: () -> Unit,
    onOpenHistory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Vault",
                style = MaterialTheme.typography.headlineSmall,
            )
            Button(onClick = onBack) {
                Text("Back")
            }
        }

        Text(
            text = "Vault ID: $vaultId",
            style = MaterialTheme.typography.bodyMedium,
        )

        Button(
            onClick = onOpenHistory,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("View History")
        }
    }
}

@Composable
fun VaultHistoryScreen(
    viewModel: VaultHistoryViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.loadInitialPage()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Vault History",
                style = MaterialTheme.typography.headlineSmall,
            )
            Button(onClick = onBack) {
                Text("Back")
            }
        }

        if (state.isLoading && state.entries.isEmpty()) {
            CircularProgressIndicator()
        } else if (state.error != null && state.entries.isEmpty()) {
            Text(
                text = state.error ?: "Unable to load history",
                color = MaterialTheme.colorScheme.error,
            )
        } else if (state.entries.isEmpty()) {
            Text(
                text = "No history entries yet.",
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(state.entries) { entry ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                    ) {
                        Text(
                            text = entry.action,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = entry.timestamp,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }

                if (state.nextCursor != null) {
                    item {
                        Button(
                            onClick = { viewModel.loadNextPage() },
                            enabled = !state.isLoading,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (state.isLoading) "Loading..." else "Load more")
                        }
                    }
                }
            }
        }
    }
}
