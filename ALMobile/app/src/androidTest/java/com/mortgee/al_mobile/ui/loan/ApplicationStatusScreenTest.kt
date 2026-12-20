package com.mortgee.al_mobile.ui.loan

import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mortgee.al_mobile.data.network.ApplicationStatusDto
import com.mortgee.al_mobile.data.session.SessionKey
import java.util.Locale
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
    fun showsApprovalLikelihoodForAiDeliberatedWithoutDecisionAndPreservesRatiosAndContacts() {
        var row by mutableStateOf(
            ApplicationStatusDto(
                applicationId = "sample-1",
                lifecycleStatus = "AI_DELIBERATED",
                underwriterDecision = null,
                estimatedLtv = 80.5,
                dti = 34.25,
                rawApprovalLikelihood = "High",
            ),
        )
        var openedApplicationId: String? = null
        composeRule.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply { setLocale(Locale.US) }
            CompositionLocalProvider(LocalConfiguration provides configuration) {
                ApplicationStatusScreen(
                    state = ApplicationStatusUiState.Loaded(key, listOf(row)),
                    onRetry = {},
                    onBack = {},
                    onOpenContacts = { openedApplicationId = it },
                )
            }
        }

        for (value in listOf("High", "Medium", "Low")) {
            composeRule.runOnIdle { row = row.copy(rawApprovalLikelihood = value) }
            composeRule.onNodeWithText("AI review complete").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Loan-to-value (LTV): 80.5%").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Debt-to-income (DTI): 34.25%").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Indicative approval likelihood: $value")
                .performScrollTo()
                .assertIsDisplayed()
        }

        composeRule.onNodeWithContentDescription("Contacts for application sample-1")
            .performScrollTo()
            .performClick()
        composeRule.runOnIdle { assertEquals("sample-1", openedApplicationId) }
    }

    @Test
    fun showsUnavailableLikelihoodForAbsentMalformedNonDeliberatedOrUnknownDecision() {
        var row by mutableStateOf(
            ApplicationStatusDto(
                applicationId = "sample-1",
                lifecycleStatus = "AI_DELIBERATED",
                underwriterDecision = null,
                rawApprovalLikelihood = null,
            ),
        )
        composeRule.setContent {
            ApplicationStatusScreen(ApplicationStatusUiState.Loaded(key, listOf(row)), {}, {})
        }

        val unavailableCases = listOf(
            ApplicationStatusDto("sample-1", "AI_DELIBERATED", null, rawApprovalLikelihood = null),
            ApplicationStatusDto("sample-1", "AI_DELIBERATED", null, rawApprovalLikelihood = "HIGH"),
            ApplicationStatusDto("sample-1", "AI_DELIBERATED", null, rawApprovalLikelihood = "high"),
            ApplicationStatusDto("sample-1", "AI_DELIBERATED", null, rawApprovalLikelihood = "Unknown"),
            ApplicationStatusDto("sample-1", "AI_DELIBERATED", null, rawApprovalLikelihood = 123),
            ApplicationStatusDto("sample-1", "APPLIED", null, rawApprovalLikelihood = "High"),
            ApplicationStatusDto("sample-1", "NEW_STATUS", null, rawApprovalLikelihood = "High"),
            ApplicationStatusDto("sample-1", "AI_DELIBERATED", "PENDING_REVIEW", rawApprovalLikelihood = "High"),
        )

        for (candidate in unavailableCases) {
            composeRule.runOnIdle { row = candidate }
            composeRule.onNodeWithText("Indicative approval likelihood: Not available yet")
                .performScrollTo()
                .assertIsDisplayed()
            composeRule.onNodeWithText("Indicative approval likelihood: High").assertDoesNotExist()
        }
    }

    @Test
    fun suppressesApprovalLikelihoodAfterFinalDecisionWhilePreservingFinalStatus() {
        var row by mutableStateOf(
            ApplicationStatusDto(
                applicationId = "sample-1",
                lifecycleStatus = "AI_DELIBERATED",
                underwriterDecision = "REJECTED",
                rawApprovalLikelihood = "High",
            ),
        )
        composeRule.setContent {
            ApplicationStatusScreen(ApplicationStatusUiState.Loaded(key, listOf(row)), {}, {})
        }

        val finalCases = listOf(
            Triple("AI_DELIBERATED", "REJECTED", "Not approved"),
            Triple("AI_DELIBERATED", "APPROVED", "AI review complete"),
            Triple("UNDERWRITER_APPROVED", "APPROVED", "Approved"),
            Triple("UNDERWRITER_APPROVED", null, "Approved"),
            Triple("UNDERWRITER_APPROVED", "REJECTED", "Not approved"),
            Triple("FUNDED", "APPROVED", "Funded"),
            Triple("CLOSED", null, "Closed"),
        )

        for ((lifecycle, decision, expectedStatus) in finalCases) {
            composeRule.runOnIdle {
                row = ApplicationStatusDto(
                    applicationId = "sample-1",
                    lifecycleStatus = lifecycle,
                    underwriterDecision = decision,
                    rawApprovalLikelihood = "High",
                )
            }
            composeRule.onNodeWithText(expectedStatus).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Indicative approval likelihood: Not applicable after final decision")
                .performScrollTo()
                .assertIsDisplayed()
            composeRule.onNodeWithText("Indicative approval likelihood: High").assertDoesNotExist()
        }
    }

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

    @Test
    fun showsServerPercentagesAndDistinguishesZeroFromMissingForEachRatio() {
        var row by mutableStateOf(
            ApplicationStatusDto("sample-1", "APPLIED", estimatedLtv = 108.8, dti = 36.5),
        )
        composeRule.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply { setLocale(Locale.US) }
            CompositionLocalProvider(LocalConfiguration provides configuration) {
                ApplicationStatusScreen(ApplicationStatusUiState.Loaded(key, listOf(row)), {}, {})
            }
        }

        fun assertRatios(ltv: String, dti: String) {
            composeRule.onNodeWithText("Loan-to-value (LTV): $ltv").assertIsDisplayed()
            composeRule.onNodeWithText("Debt-to-income (DTI): $dti").assertIsDisplayed()
        }

        assertRatios("108.8%", "36.5%")
        composeRule.runOnIdle { row = row.copy(estimatedLtv = 0.0, dti = null) }
        assertRatios("0%", "Not available yet")
        composeRule.runOnIdle { row = row.copy(estimatedLtv = null, dti = 0.0) }
        assertRatios("Not available yet", "0%")
        composeRule.runOnIdle { row = row.copy(estimatedLtv = 80.1256, dti = 25.25) }
        assertRatios("80.13%", "25.25%")
    }
    @Test
    fun onlyOwnedAppliedRowShowsPaymentEntryAndContactsRemainAvailable() {
        var opened: String? = null
        var state by mutableStateOf<ApplicationStatusUiState>(ApplicationStatusUiState.Loaded(key, listOf(
            ApplicationStatusDto("mine", "APPLIED", rawBorrowerId = key.uid),
            ApplicationStatusDto("foreign", "APPLIED", rawBorrowerId = "other"),
            ApplicationStatusDto("closed", "CLOSED", rawBorrowerId = key.uid),
            ApplicationStatusDto("unknown-owner", "APPLIED"),
        )))
        composeRule.setContent {
            ApplicationStatusScreen(state, {}, {}, onOpenContacts = {}, onOpenAppraisalPayment = { opened = it })
        }
        composeRule.onNodeWithContentDescription("Appraisal fee for application mine").performScrollTo()
            .assertHeightIsAtLeast(48.dp).performClick()
        composeRule.runOnIdle { assertEquals("mine", opened) }
        composeRule.onNodeWithContentDescription("Appraisal fee for application foreign").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Appraisal fee for application closed").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Appraisal fee for application unknown-owner").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Contacts for application mine").assertExists()
        composeRule.runOnIdle { state = ApplicationStatusUiState.Loading(key) }
        composeRule.onNodeWithText("Appraisal fee").assertDoesNotExist()
    }

}
