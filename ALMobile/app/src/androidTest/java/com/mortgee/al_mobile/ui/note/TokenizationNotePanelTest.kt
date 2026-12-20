package com.mortgee.al_mobile.ui.note

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mortgee.al_mobile.data.repository.MortgageNoteStatus
import com.mortgee.al_mobile.data.repository.TokenizationReadScope
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TokenizationNotePanelTest {
    @get:Rule val composeRule = createComposeRule()
    private val selection = TokenizationNoteSelection(TokenizationReadScope(SessionKey("fixture", 1), "fixture-app"))
    private var state by mutableStateOf(TokenizationNoteState(selection, loading = true))
    private var trusted by mutableStateOf(true)
    private var refreshes = 0

    private fun show() {
        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TokenizationNotePanelContent(selection, state,
                        owns = { trusted && it === selection },
                        onRefresh = { assertSame(selection, it); refreshes++ })
                }
            }
        }
    }

    @Test fun loadingDisablesRefreshThenPendingAllowsOneExplicitReadAction() {
        show()
        composeRule.onNodeWithText("Checking note status…").assertIsDisplayed()
        composeRule.onNodeWithText("Refresh note status").performScrollTo().assertIsNotEnabled()
        composeRule.runOnIdle { state = TokenizationNoteState(selection, status = MortgageNoteStatus.PENDING) }
        composeRule.onNodeWithText("Tokenization pending").assertIsDisplayed()
        composeRule.onNodeWithText("Refresh note status").performScrollTo().assertHeightIsAtLeast(48.dp)
            .assertIsEnabled().performClick()
        composeRule.runOnIdle { assertEquals(1, refreshes) }
    }

    @Test fun completedStoredRecordDoesNotClaimOnChainVerificationOrLoanApproval() {
        state = TokenizationNoteState(selection, status = MortgageNoteStatus.COMPLETED_STORED)
        show()
        composeRule.onNodeWithText("Completed note record").assertIsDisplayed()
        composeRule.onNodeWithText("does not independently verify the blockchain", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Approved").assertDoesNotExist()
    }

    @Test fun noRecordDeniedAndUnavailableAreSeparateStates() {
        state = TokenizationNoteState(selection, status = MortgageNoteStatus.NOT_RETURNED)
        show()
        composeRule.onNodeWithText("No note record returned.").assertIsDisplayed()
        composeRule.runOnIdle { state = state.copy(status = MortgageNoteStatus.DENIED) }
        composeRule.onNodeWithText("Note access denied.").assertIsDisplayed()
        composeRule.runOnIdle { state = state.copy(status = MortgageNoteStatus.UNAVAILABLE) }
        composeRule.onNodeWithText("Note status unavailable.").assertIsDisplayed()
        composeRule.onNodeWithText("Refresh note status").performScrollTo().assertIsEnabled()
    }

    @Test fun staleSelectionHidesPrivateStatusAndRefresh() {
        state = TokenizationNoteState(selection, status = MortgageNoteStatus.COMPLETED_STORED)
        show()
        composeRule.runOnIdle { trusted = false }
        composeRule.onNodeWithText("Note status unavailable.").assertIsDisplayed()
        composeRule.onNodeWithText("Completed note record").assertDoesNotExist()
        composeRule.onNodeWithText("Refresh note status").assertDoesNotExist()
    }
}
