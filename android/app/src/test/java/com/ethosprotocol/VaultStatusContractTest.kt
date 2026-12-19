package com.ethosprotocol

import com.ethosprotocol.models.Vault
import com.ethosprotocol.models.VaultStatus
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

/**
 * Contract test for VaultStatus unknown-value handling (#954).
 *
 * Verifies that:
 *  1. A vault carrying a status value not known to this client decodes successfully
 *     instead of throwing a serialization exception.
 *  2. The decoded status is a VaultStatus.unknown instance carrying the original string.
 *  3. The vault is flagged as read-only.
 *  4. A VaultPage containing a mix of known and unknown statuses decodes in full —
 *     the unknown entry does not fail the entire list.
 */
class VaultStatusContractTest {

    private val json = Json { ignoreUnknownKeys = true }

    // ----------------------------------------------------------------------------------
    // Single-vault fixture with a status this client does not know yet ("frozen").
    // ----------------------------------------------------------------------------------

    private val unknownStatusVaultJson = """
        {
          "id": "vault-future",
          "owner": "GABC",
          "beneficiary": "GXYZ",
          "balance": 10000000,
          "check_in_interval": 2592000,
          "last_check_in": "2026-04-01T00:00:00Z",
          "ttl_remaining": 86400,
          "status": "frozen"
        }
    """.trimIndent()

    @Test
    fun `unknown status decodes without throwing`() {
        val vault = json.decodeFromString<Vault>(unknownStatusVaultJson)
        assertTrue(
            "Expected VaultStatus.unknown, got ${vault.status}",
            vault.status is VaultStatus.unknown
        )
    }

    @Test
    fun `unknown status preserves raw string value`() {
        val vault = json.decodeFromString<Vault>(unknownStatusVaultJson)
        val status = vault.status as VaultStatus.unknown
        assertEquals("frozen", status.raw)
    }

    @Test
    fun `unknown status is read-only`() {
        val vault = json.decodeFromString<Vault>(unknownStatusVaultJson)
        assertTrue("Vault with unknown status must be read-only", vault.status.isReadOnly)
    }

    @Test
    fun `known status is not read-only`() {
        assertFalse(VaultStatus.active.isReadOnly)
        assertFalse(VaultStatus.expired.isReadOnly)
        assertFalse(VaultStatus.released.isReadOnly)
        assertFalse(VaultStatus.paused.isReadOnly)
    }

    // ----------------------------------------------------------------------------------
    // VaultPage fixture with one known and one unknown status.
    // The whole list must decode — a single unknown entry must not fail the response.
    // ----------------------------------------------------------------------------------

    private val mixedVaultPageJson = """
        {
          "vaults": [
            {
              "id": "v1", "owner": "GA", "beneficiary": "GB",
              "balance": 1000000, "check_in_interval": 86400,
              "last_check_in": "2026-04-01T00:00:00Z",
              "status": "active"
            },
            {
              "id": "v2", "owner": "GA", "beneficiary": "GB",
              "balance": 2000000, "check_in_interval": 86400,
              "last_check_in": "2026-04-01T00:00:00Z",
              "status": "frozen"
            }
          ],
          "next_cursor": null,
          "has_more": false
        }
    """.trimIndent()

    @Test
    fun `vault page with unknown status decodes all vaults`() {
        // Import inline to avoid a top-level import that breaks if VaultPage moves.
        val page = json.decodeFromString<com.ethosprotocol.models.VaultPage>(mixedVaultPageJson)
        assertEquals(2, page.vaults.size)
    }

    @Test
    fun `vault page known vault has correct status`() {
        val page = json.decodeFromString<com.ethosprotocol.models.VaultPage>(mixedVaultPageJson)
        assertTrue(page.vaults[0].status is VaultStatus.active)
    }

    @Test
    fun `vault page unknown vault has unknown status with raw value`() {
        val page = json.decodeFromString<com.ethosprotocol.models.VaultPage>(mixedVaultPageJson)
        val status = page.vaults[1].status
        assertTrue("Expected VaultStatus.unknown, got $status", status is VaultStatus.unknown)
        assertEquals("frozen", (status as VaultStatus.unknown).raw)
    }
}
