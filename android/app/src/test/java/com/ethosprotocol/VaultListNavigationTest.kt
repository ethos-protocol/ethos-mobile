package com.ethosprotocol

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.ethosprotocol.models.Vault
import com.ethosprotocol.models.VaultStatus
import com.ethosprotocol.services.ExpiringVaultsBannerState
import com.ethosprotocol.ui.screens.VaultDeepLinkScreen
import com.ethosprotocol.ui.screens.VaultDetailScreen
import com.ethosprotocol.ui.screens.VaultListScreen
import com.ethosprotocol.ui.TwoFactorUiState
import com.ethosprotocol.ui.TwoFactorViewModel
import com.ethosprotocol.ui.VaultViewModel
import com.ethosprotocol.ui.VaultUiState
import io.mockk.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Verifies that tapping a vault row in [VaultListScreen] navigates to
 * [VaultDetailScreen] and that the back button returns to the list.
 *
 * Also verifies that the widget deep-link path ("vault/{id}/view-details")
 * and the list-tap path ("vault-detail/{id}") both reach their respective
 * screens correctly, so neither entry point is broken by the other.
 *
 * Uses the same Robolectric + createComposeRule approach as
 * [VaultDeepLinkScreenTest] — no manifest override needed because
 * createComposeRule() hosts a real ComponentActivity that Robolectric
 * can resolve with the default manifest.
 */
@RunWith(RobolectricTestRunner::class)
class VaultListNavigationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    // ── helpers ──────────────────────────────────────────────────────────────

    private fun fakeVault(id: String = "vault-abc123") = Vault(
        id = id,
        owner = "GOWNER",
        beneficiary = "GBENEF",
        balance = 5_000_000L,
        checkInInterval = 86_400L,
        lastCheckIn = "2026-01-01T00:00:00Z",
        ttlRemaining = 86_400L,
        status = VaultStatus.active
    )

    private fun fakeVaultVm(vault: Vault): VaultViewModel {
        val vm = mockk<VaultViewModel>(relaxed = true)
        every { vm.state } returns MutableStateFlow(
            VaultUiState(vaults = listOf(vault), isLoading = false, error = null)
        )
        every { vm.expiringVaultsState } returns MutableStateFlow(
            ExpiringVaultsBannerState()
        )
        return vm
    }

    // ── Task 1: tapping a row opens the detail screen ────────────────────────

    /**
     * The nav graph wires onVaultClick = { navController.navigate("vault-detail/$id") }.
     * We replicate just that graph so the test owns the whole navigation tree and
     * does not depend on Hilt or a real Activity.
     */
    @Test
    fun `tapping a vault row navigates to VaultDetailScreen`() {
        val vault = fakeVault()
        val listVm = fakeVaultVm(vault)
        val twoFactorVm = mockk<com.ethosprotocol.ui.TwoFactorViewModel>(relaxed = true)
        every { twoFactorVm.state } returns MutableStateFlow(com.ethosprotocol.ui.TwoFactorUiState())

        composeTestRule.setContent {
            val navController = rememberNavController()
            NavHost(navController, startDestination = "vaults") {
                composable("vaults") {
                    VaultListScreen(
                        onVaultClick = { id -> navController.navigate("vault-detail/$id") },
                        vm = listVm
                    )
                }
                composable("vault-detail/{vaultId}") { back ->
                    val id = back.arguments?.getString("vaultId") ?: return@composable
                    VaultDetailScreen(
                        vaultId = id,
                        onBack = { navController.popBackStack() },
                        twoFactorVm = twoFactorVm
                    )
                }
            }
        }

        // The card is tagged "vaultCard_{id}" by VaultCard's Modifier.testTag(…)
        composeTestRule.onNodeWithTag("vaultCard_${vault.id}").performClick()

        // VaultDetailScreen renders the truncated id in its TopAppBar title
        composeTestRule
            .onNodeWithText("Vault ${vault.id.take(12)}…", substring = true)
            .assertIsDisplayed()
    }

    // ── Task 2: back stack returns to the list ────────────────────────────────

    @Test
    fun `back from detail screen returns to the vault list`() {
        val vault = fakeVault()
        val listVm = fakeVaultVm(vault)
        val twoFactorVm = mockk<com.ethosprotocol.ui.TwoFactorViewModel>(relaxed = true)
        every { twoFactorVm.state } returns MutableStateFlow(com.ethosprotocol.ui.TwoFactorUiState())

        composeTestRule.setContent {
            val navController = rememberNavController()
            NavHost(navController, startDestination = "vaults") {
                composable("vaults") {
                    VaultListScreen(
                        onVaultClick = { id -> navController.navigate("vault-detail/$id") },
                        vm = listVm
                    )
                }
                composable("vault-detail/{vaultId}") { back ->
                    val id = back.arguments?.getString("vaultId") ?: return@composable
                    VaultDetailScreen(
                        vaultId = id,
                        onBack = { navController.popBackStack() },
                        twoFactorVm = twoFactorVm
                    )
                }
            }
        }

        // Navigate into the detail screen
        composeTestRule.onNodeWithTag("vaultCard_${vault.id}").performClick()
        composeTestRule
            .onNodeWithText("Vault ${vault.id.take(12)}…", substring = true)
            .assertIsDisplayed()

        // Press the back (ArrowBack) button in the detail screen's TopAppBar
        composeTestRule.onNodeWithContentDescription("Back").performClick()

        // We should be back on the vault list — the card is visible again
        composeTestRule.onNodeWithTag("vaultCard_${vault.id}").assertIsDisplayed()
    }

    // ── Task 3: widget deep link reaches the same underlying vault ────────────
    //
    // The widget emits  ethosprotocol://vault/{id}/view-details  which the nav
    // graph maps to the "vault/{vaultId}/{action}" route and renders via
    // VaultDeepLinkScreen with action VIEW_DETAILS.  VaultDetailScreen is reached
    // from the list via the separate "vault-detail/{vaultId}" route.  Both routes
    // must accept the same vault ID and show the vault's truncated id — that is
    // the invariant we verify here.
    //
    // We test VaultDeepLinkScreen directly (the same way VaultDeepLinkScreenTest
    // does) rather than parsing the full URI, because deep-link URI → nav-graph
    // plumbing is covered by VaultDeepLinkLifecycleTest. What matters here is
    // that "view-details" and "vault-detail" both converge on the same vault.

    @Test
    fun `widget deep link view-details route reaches VaultDeepLinkScreen for the same vault`() {
        val vault = fakeVault(id = "vault-widget-01")
        val vm = fakeVaultVm(vault)

        composeTestRule.setContent {
            VaultDeepLinkScreen(
                vaultId = vault.id,
                actionPath = "view-details",
                onDone = {},
                vm = vm
            )
        }

        // VaultDeepLinkScreen VIEW_DETAILS shows a VaultCard with the vault's id truncated
        composeTestRule
            .onNodeWithText(vault.id.take(12), substring = true)
            .assertIsDisplayed()
    }

    @Test
    fun `list-tap detail route reaches VaultDetailScreen for the same vault`() {
        val vault = fakeVault(id = "vault-widget-01")
        val twoFactorVm = mockk<com.ethosprotocol.ui.TwoFactorViewModel>(relaxed = true)
        every { twoFactorVm.state } returns MutableStateFlow(com.ethosprotocol.ui.TwoFactorUiState())

        composeTestRule.setContent {
            VaultDetailScreen(
                vaultId = vault.id,
                onBack = {},
                twoFactorVm = twoFactorVm
            )
        }

        // VaultDetailScreen renders the same truncated id in its TopAppBar title
        composeTestRule
            .onNodeWithText("Vault ${vault.id.take(12)}…", substring = true)
            .assertIsDisplayed()
    }
}
