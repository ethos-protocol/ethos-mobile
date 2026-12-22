package com.example.vault.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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

/**
 * Renders the paged vault history entries exposed by [VaultHistoryViewModel].
 *
 * The view model owns cursor paging; this screen simply observes its state and
 * triggers [VaultHistoryViewModel.loadNextPage] when the user requests more
 * entries (or automatically when the cursor is present and the list is empty).
 */
@Composable
fun VaultHistoryScreen(
    vaultId: String,
    viewModel: VaultHistoryViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsState()

    LaunchedEffect(vaultId) {
        viewModel.loadInitialPage(vaultId)
    }

    Column(modifier = modifier.fillMaxSize().padding(16.dp)) {
        Text(
            text = "Vault History",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(bottom = 12.dp),
        )

        when {
            state.isLoading && state.entries.isEmpty() -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }

            state.error != null && state.entries.isEmpty() -> {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = state.error ?: "Unable to load vault history",
                        color = MaterialTheme.colorScheme.error,
                    )
                    Button(
                        onClick = { viewModel.loadInitialPage(vaultId) },
                        modifier = Modifier.padding(top = 12.dp),
                    ) {
                        Text("Retry")
                    }
                }
            }

            state.entries.isEmpty() -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("No history yet")
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.entries, key = { it.id }) { entry ->
                        VaultHistoryEntryRow(entry)
                    }

                    if (state.nextCursor != null) {
                        item(key = "load-more") {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (state.isLoading) {
                                    CircularProgressIndicator()
                                } else {
                                    Button(onClick = { viewModel.loadNextPage() }) {
                                        Text("Load more")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultHistoryEntryRow(entry: VaultHistoryEntry) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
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
        if (entry.actor.isNotBlank()) {
            Text(
                text = entry.actor,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
