package com.handsoff.vault.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.handsoff.vault.data.Vault
import com.handsoff.vault.ui.components.VaultCard
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class VaultDeepLinkScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun viewDetailsCard_checkInControl_triggersCheckInPath() {
        var checkInTriggered = false
        val vault = Vault(
            id = "vault-1",
            name = "Test Vault",
            balance = 100.0,
            currency = "USD"
        )

        composeTestRule.setContent {
            VaultCard(
                vault = vault,
                onClick = {},
                onCheckIn = { checkInTriggered = true }
            )
        }

        composeTestRule
            .onNodeWithContentDescription("Check in")
            .assertIsDisplayed()
            .performClick()

        composeTestRule.waitForIdle()
        assertTrue("Check-in control should trigger the check-in path", checkInTriggered)
    }
}
