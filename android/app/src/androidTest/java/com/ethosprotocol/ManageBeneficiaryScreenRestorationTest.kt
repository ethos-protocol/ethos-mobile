package com.ethosprotocol

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.ethosprotocol.models.Vault
import com.ethosprotocol.ui.screens.ManageBeneficiaryScreen
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * #932: newBeneficiary and showConfirmation previously used `remember`, so
 * rotating the device mid-confirmation cleared the typed address and bounced
 * the user back to the input step. Verifies both now survive a simulated
 * configuration change via StateRestorationTester.
 */
@HiltAndroidTest
class ManageBeneficiaryScreenRestorationTest {

    @get:Rule(order = 0) val hiltRule = HiltAndroidRule(this)
    @get:Rule(order = 1) val composeRule = createComposeRule()

    private val restorationTester = StateRestorationTester(composeRule)

    @Before fun setup() { hiltRule.inject() }

    private val validBeneficiary = "GAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAWHF"
    private val vault = Vault(id = "vault-1", beneficiary = "GBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB7E4")

    @Test
    fun confirmationStep_survivesConfigurationChange_withAddressIntact() {
        restorationTester.setContent {
            ManageBeneficiaryScreen(vault = vault, onDone = {})
        }

        composeRule.onNodeWithText("New Beneficiary (Stellar address)").performTextInput(validBeneficiary)
        composeRule.onNodeWithText("Continue").performClick()
        // "Back" only renders on the confirmation step (the input step's equivalent
        // action is "Cancel"), so it unambiguously identifies which step is showing.
        composeRule.onNodeWithText("Back").assertExists()
        composeRule.onNodeWithText(validBeneficiary).assertExists()

        restorationTester.emulateSavedInstanceStateRestore()

        // Still on the confirmation step, with the typed address preserved —
        // not bounced back to the input step with an empty field.
        composeRule.onNodeWithText("Back").assertExists()
        composeRule.onNodeWithText(validBeneficiary).assertExists()
    }

    // #934: a malformed address must be caught client-side — the inline hint
    // should show and Continue should stay disabled — instead of only being
    // rejected by the server after the user has confirmed the change.
    @Test
    fun malformedAddress_showsInlineError_andKeepsContinueDisabled() {
        composeRule.setContent {
            ManageBeneficiaryScreen(vault = vault, onDone = {})
        }

        composeRule.onNodeWithText("New Beneficiary (Stellar address)")
            .performTextInput("not-a-real-stellar-address")

        composeRule.onNodeWithText("Enter a valid Stellar address (56 characters, starting with G).")
            .assertExists()
        composeRule.onNodeWithText("Continue").assertIsNotEnabled()
    }
}
