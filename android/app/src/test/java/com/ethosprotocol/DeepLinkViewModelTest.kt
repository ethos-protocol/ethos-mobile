package com.ethosprotocol

import androidx.lifecycle.SavedStateHandle
import com.ethosprotocol.services.VaultDeepLink
import com.ethosprotocol.services.VaultDeepLinkAction
import com.ethosprotocol.ui.DeepLinkViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Unit tests for [DeepLinkViewModel].
 *
 * These tests exercise the SavedStateHandle-backed persistence that was introduced to fix #93.
 * We simulate a configuration change / process death by:
 *   1. Setting state on a first ViewModel instance backed by a [SavedStateHandle].
 *   2. Creating a *second* ViewModel instance from the *same* handle (the exact mechanism the
 *      Android framework uses on recreation — the handle is parcelled and restored by the
 *      Activity's state machinery).
 * If the values survive across the two instances the bug described in #93 is fixed.
 */
class DeepLinkViewModelTest {

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    /** Creates a [DeepLinkViewModel] backed by [handle] (default: empty handle). */
    private fun viewModel(handle: SavedStateHandle = SavedStateHandle()) =
        DeepLinkViewModel(handle)

    // -------------------------------------------------------------------------
    // Beneficiary-accept persistence
    // -------------------------------------------------------------------------

    @Test
    fun setBeneficiaryAccept_survives_recreation() {
        val handle = SavedStateHandle()
        val vm1 = viewModel(handle)

        vm1.setPendingBeneficiaryAccept("vault-abc" to "token-abc")

        // After #960: the vault ID survives recreation (it is safe to persist),
        // but the token does NOT — it is kept in memory only and is not written to
        // SavedStateHandle.  A new ViewModel instance backed by the same handle will
        // see the vault ID but no token, so the pair is nil.
        val vm2 = viewModel(handle)
        // vault ID key survives; token does not → pair is null on new instance
        assertNull(vm2.pendingBeneficiaryAccept.value)
        // The vault ID itself is still in the handle so the UI can re-request the
        // intent; verify it was stored.
        assertEquals("vault-abc", handle[DeepLinkViewModel.KEY_BENEFICIARY_VAULT_ID])
    }

    @Test
    fun beneficiaryAccept_initiallyNull() {
        assertNull(viewModel().pendingBeneficiaryAccept.value)
    }

    @Test
    fun consumeBeneficiaryAccept_clearsState() {
        val vm = viewModel()
        vm.setPendingBeneficiaryAccept("vault-xyz" to "token-xyz")
        vm.consumeBeneficiaryAccept()
        assertNull(vm.pendingBeneficiaryAccept.value)
    }

    @Test
    fun consumeBeneficiaryAccept_clearsState_afterRecreation() {
        val handle = SavedStateHandle()
        val vm1 = viewModel(handle)
        vm1.setPendingBeneficiaryAccept("vault-xyz" to "token-xyz")

        val vm2 = viewModel(handle)
        vm2.consumeBeneficiaryAccept()
        assertNull(vm2.pendingBeneficiaryAccept.value)
    }

    // -------------------------------------------------------------------------
    // Vault deep-link persistence
    // -------------------------------------------------------------------------

    @Test
    fun setVaultDeepLink_survives_recreation() {
        val handle = SavedStateHandle()
        val vm1 = viewModel(handle)
        val deepLink = VaultDeepLink("vault-001", VaultDeepLinkAction.CHECK_IN)

        vm1.setPendingVaultDeepLink(deepLink)

        val vm2 = viewModel(handle)
        assertEquals(deepLink, vm2.pendingVaultDeepLink.value)
    }

    @Test
    fun vaultDeepLink_initiallyNull() {
        assertNull(viewModel().pendingVaultDeepLink.value)
    }

    @Test
    fun consumeVaultDeepLink_clearsState() {
        val vm = viewModel()
        vm.setPendingVaultDeepLink(VaultDeepLink("vault-002", VaultDeepLinkAction.WITHDRAW))
        vm.consumeVaultDeepLink()
        assertNull(vm.pendingVaultDeepLink.value)
    }

    @Test
    fun consumeVaultDeepLink_clearsState_afterRecreation() {
        val handle = SavedStateHandle()
        val vm1 = viewModel(handle)
        vm1.setPendingVaultDeepLink(VaultDeepLink("vault-003", VaultDeepLinkAction.VIEW_DETAILS))

        val vm2 = viewModel(handle)
        vm2.consumeVaultDeepLink()
        assertNull(vm2.pendingVaultDeepLink.value)
    }

    @Test
    fun vaultDeepLink_allActionsRoundTrip() {
        VaultDeepLinkAction.entries.forEach { action ->
            val handle = SavedStateHandle()
            val vm1 = viewModel(handle)
            val deepLink = VaultDeepLink("v-${action.pathSegment}", action)

            vm1.setPendingVaultDeepLink(deepLink)

            val vm2 = viewModel(handle)
            assertEquals(
                "Round-trip failed for action $action",
                deepLink,
                vm2.pendingVaultDeepLink.value
            )
        }
    }

    // -------------------------------------------------------------------------
    // Mutual exclusion (setting one clears the other from MainActivity logic)
    // -------------------------------------------------------------------------

    @Test
    fun setBeneficiaryAccept_doesNotAffectVaultDeepLink() {
        val vm = viewModel()
        vm.setPendingVaultDeepLink(VaultDeepLink("vault-004", VaultDeepLinkAction.CHECK_IN))
        // MainActivity's handleIncomingIntent clears the other field before setting the new one;
        // but DeepLinkViewModel itself does not enforce mutual exclusion — verify that setting
        // the beneficiary field does not silently wipe the deep-link field.
        vm.setPendingBeneficiaryAccept("vault-005" to "token-005")
        // deep link is still set (caller is responsible for clearing it, as MainActivity does)
        assertEquals(VaultDeepLink("vault-004", VaultDeepLinkAction.CHECK_IN), vm.pendingVaultDeepLink.value)
        assertEquals("vault-005" to "token-005", vm.pendingBeneficiaryAccept.value)
    }

    // -------------------------------------------------------------------------
    // Process-death simulation: pre-populate handle before ViewModel creation
    // -------------------------------------------------------------------------

    @Test
    fun pendingBeneficiaryAccept_restoredFromParcelledState() {
        // After #960: the token is kept in memory only and is never written to the
        // system-managed saved-state bundle.  A process-death restore that re-populates
        // SavedStateHandle will carry the vault ID but NOT the token.  The ViewModel must
        // therefore return null (not a half-pair) when the vault ID is present but the
        // in-memory token is absent.
        val restoredHandle = SavedStateHandle(
            mapOf(
                DeepLinkViewModel.KEY_BENEFICIARY_VAULT_ID to "vault-restored"
                // token is intentionally absent — it was never serialised
            )
        )
        val vm = viewModel(restoredHandle)
        // pair is null because the token is missing from the in-memory store
        assertNull(vm.pendingBeneficiaryAccept.value)
        // vault ID is still accessible for re-requesting via the incoming intent
        assertEquals("vault-restored", restoredHandle[DeepLinkViewModel.KEY_BENEFICIARY_VAULT_ID])
    }

    @Test
    fun pendingBeneficiaryAccept_nullWhenOnlyVaultIdRestored() {
        // Partial state (vaultId without token) must not produce a half-constructed pair.
        val restoredHandle = SavedStateHandle(
            mapOf(DeepLinkViewModel.KEY_BENEFICIARY_VAULT_ID to "vault-partial")
        )
        val vm = viewModel(restoredHandle)
        assertNull(vm.pendingBeneficiaryAccept.value)
    }

    @Test
    fun pendingVaultDeepLink_restoredFromParcelledState() {
        val restoredHandle = SavedStateHandle(
            mapOf(
                DeepLinkViewModel.KEY_DEEP_LINK_VAULT_ID to "vault-999",
                DeepLinkViewModel.KEY_DEEP_LINK_ACTION  to VaultDeepLinkAction.MANAGE_BENEFICIARY.pathSegment
            )
        )
        val vm = viewModel(restoredHandle)
        assertEquals(
            VaultDeepLink("vault-999", VaultDeepLinkAction.MANAGE_BENEFICIARY),
            vm.pendingVaultDeepLink.value
        )
    }

    @Test
    fun pendingVaultDeepLink_nullWhenOnlyVaultIdRestored() {
        // Partial state (vaultId without action) must not produce a half-constructed DeepLink.
        val restoredHandle = SavedStateHandle(
            mapOf(DeepLinkViewModel.KEY_DEEP_LINK_VAULT_ID to "vault-partial")
        )
        val vm = viewModel(restoredHandle)
        assertNull(vm.pendingVaultDeepLink.value)
    }

    @Test
    fun pendingVaultDeepLink_nullWhenOnlyActionRestored() {
        val restoredHandle = SavedStateHandle(
            mapOf(DeepLinkViewModel.KEY_DEEP_LINK_ACTION to VaultDeepLinkAction.CHECK_IN.pathSegment)
        )
        val vm = viewModel(restoredHandle)
        assertNull(vm.pendingVaultDeepLink.value)
    }
}
