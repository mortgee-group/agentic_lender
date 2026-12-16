package com.mortgee.al_mobile.ui.loan

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mortgee.al_mobile.data.network.ApplicationStatusDto
import com.mortgee.al_mobile.data.session.SessionKey
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ApplicationStatusScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val key = SessionKey("borrower", 1L)

    @Test
    fun showsApplicationIdAndReadableStatusIncludingRejectionOverride() {
        var row by mutableStateOf(ApplicationStatusDto("sample-1", "APPLIED"))
        composeRule.setContent {
            ApplicationStatusScreen(ApplicationStatusUiState.Loaded(key, listOf(row)), {}, {})
        }
        composeRule.onNodeWithText("Your applications").assertIsDisplayed()
        composeRule.onNodeWithText("Application ID: sample-1").assertIsDisplayed()

        for ((status, label) in listOf(
            "APPLIED" to "Submitted",
            "AI_DELIBERATED" to "AI review complete",
            "UNDERWRITER_APPROVED" to "Approved",
            "FUNDED" to "Funded",
            "CLOSED" to "Closed",
            "NEW_STATUS" to "Status unavailable",
        )) {
            composeRule.runOnIdle { row = row.copy(lifecycleStatus = status) }
            composeRule.onNodeWithText(label).assertIsDisplayed()
            composeRule.onNodeWithText(status).assertDoesNotExist()
        }

        composeRule.runOnIdle {
            row = ApplicationStatusDto("sample-2", "UNDERWRITER_APPROVED", "REJECTED")
        }
        composeRule.onNodeWithText("Not approved").assertIsDisplayed()
        composeRule.onNodeWithText("Approved").assertDoesNotExist()
        composeRule.onNodeWithText("REJECTED").assertDoesNotExist()
    }

    @Test
    fun loadingAndEmptyStatesOfferBack() {
        var state by mutableStateOf<ApplicationStatusUiState>(ApplicationStatusUiState.Loading(key))
        var backs = 0
        composeRule.setContent {
            ApplicationStatusScreen(state, onRetry = {}, onBack = { backs++ })
        }
        composeRule.onNodeWithText("Loading applications…").assertIsDisplayed()
        composeRule.runOnIdle { state = ApplicationStatusUiState.Loaded(key, emptyList()) }
        composeRule.onNodeWithText("No applications yet").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.runOnIdle { assertEquals(1, backs) }
    }

    @Test
    fun failureOffersOneRetryPerTap() {
        var retries = 0
        composeRule.setContent {
            ApplicationStatusScreen(ApplicationStatusUiState.Failed(key), { retries++ }, {})
        }
        composeRule.onNodeWithText("We couldn’t load your applications.").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(1, retries) }
    }
}
