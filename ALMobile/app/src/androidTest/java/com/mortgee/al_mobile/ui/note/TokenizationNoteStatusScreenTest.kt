package com.mortgee.al_mobile.ui.note

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mortgee.al_mobile.data.network.ApplicationStatusDto
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.ui.loan.ApplicationStatusScreen
import com.mortgee.al_mobile.ui.loan.ApplicationStatusUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TokenizationNoteStatusScreenTest {
    @get:Rule val composeRule = createComposeRule()
    private val key = SessionKey("fixture", 1)

    @Test fun uniqueOwnedApplicationRowsOfferDigitalLoanNoteWithoutApprovalRestriction() {
        var opened: String? = null
        var state by mutableStateOf<ApplicationStatusUiState>(ApplicationStatusUiState.Loaded(key, listOf(
            ApplicationStatusDto("mine", "APPLIED", rawBorrowerId = key.uid),
            ApplicationStatusDto("closed", "CLOSED", "REJECTED", rawBorrowerId = key.uid),
            ApplicationStatusDto("foreign", "APPLIED", rawBorrowerId = "other"),
            ApplicationStatusDto("missing-owner", "APPLIED"),
        )))
        composeRule.setContent {
            ApplicationStatusScreen(state, {}, {}, onOpenContacts = {}, onOpenDigitalLoanNote = { opened = it })
        }
        composeRule.onNodeWithContentDescription("Digital loan note for application mine").performScrollTo()
            .assertHeightIsAtLeast(48.dp).performClick()
        composeRule.runOnIdle { assertEquals("mine", opened) }
        composeRule.onNodeWithContentDescription("Digital loan note for application closed").performScrollTo()
            .assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals("closed", opened) }
        composeRule.onNodeWithContentDescription("Digital loan note for application foreign").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Digital loan note for application missing-owner").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Contacts for application mine").performScrollTo().assertIsDisplayed()
        composeRule.runOnIdle { state = ApplicationStatusUiState.Loading(key) }
        composeRule.onNodeWithText("Digital loan note").assertDoesNotExist()
    }
}
