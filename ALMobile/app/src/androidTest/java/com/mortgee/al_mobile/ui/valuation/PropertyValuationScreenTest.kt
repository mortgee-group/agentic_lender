package com.mortgee.al_mobile.ui.valuation

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mortgee.al_mobile.data.session.SessionKey
import java.text.NumberFormat
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PropertyValuationScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testOwner = SessionKey("session-test-owner", 1L)

    private fun validForm(): PropertyValuationForm = PropertyValuationForm(
        county = "Dublin",
        floorArea = "95",
        bedrooms = "3",
        bathrooms = "2",
        yearBuilt = "2008",
        propertyType = PropertyValuationOptions.PROPERTY_TYPES.first(),
        berRating = PropertyValuationOptions.BER_RATINGS.first(),
    )

    @Test
    fun nullOwner_hidesFormAndShowsSignInAndBack() {
        var backCount = 0
        composeRule.setContent {
            MaterialTheme {
                PropertyValuationScreen(
                    state = PropertyValuationUiState(owner = null),
                    onEdit = { _, _, _ -> },
                    onEstimate = {},
                    onRetry = {},
                    onBack = { backCount++ },
                )
            }
        }

        composeRule.onNodeWithTag(PropertyValuationTags.SIGN_IN_MESSAGE).assertIsDisplayed()
        composeRule.onNodeWithTag(PropertyValuationTags.COUNTY).assertDoesNotExist()
        composeRule.onNodeWithTag(PropertyValuationTags.ESTIMATE).assertDoesNotExist()
        composeRule.onNodeWithTag(PropertyValuationTags.BACK).assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(1, backCount) }
    }

    @Test
    fun countySearchAndSelection_emitsCanonicalDublinOnlyAndNeverQuery() {
        var state by mutableStateOf(PropertyValuationUiState(owner = testOwner))
        val edits = mutableListOf<Triple<SessionKey, ValuationField, String>>()

        composeRule.setContent {
            MaterialTheme {
                PropertyValuationScreen(
                    state = state,
                    onEdit = { owner, field, value ->
                        edits += Triple(owner, field, value)
                        if (field == ValuationField.COUNTY) {
                            state = state.copy(form = state.form.copy(county = value))
                        }
                    },
                    onEstimate = {},
                    onRetry = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag(PropertyValuationTags.COUNTY).performClick()
        composeRule.onNodeWithTag(PropertyValuationTags.SEARCH).performTextInput("dub")
        composeRule.runOnIdle { assertTrue(edits.isEmpty()) }

        composeRule.onNodeWithTag(PropertyValuationTags.option("Dublin")).performClick()
        composeRule.runOnIdle {
            assertEquals(listOf(Triple(testOwner, ValuationField.COUNTY, "Dublin")), edits)
        }
    }

    @Test
    fun replacingOwnerDismissesCountyPickerAndEmitsNoOldSelection() {
        var state by mutableStateOf(PropertyValuationUiState(owner = testOwner))
        val edits = mutableListOf<Triple<SessionKey, ValuationField, String>>()
        composeRule.setContent {
            MaterialTheme {
                PropertyValuationScreen(
                    state = state, onEdit = { owner, field, value -> edits += Triple(owner, field, value) },
                    onEstimate = {}, onRetry = {}, onBack = {},
                )
            }
        }
        composeRule.onNodeWithTag(PropertyValuationTags.COUNTY).performClick()
        composeRule.onNodeWithTag(PropertyValuationTags.SEARCH).performTextInput("dub")
        composeRule.runOnIdle {
            state = PropertyValuationUiState(owner = SessionKey("replacement", 2L))
        }
        composeRule.onNodeWithTag(PropertyValuationTags.SEARCH).assertDoesNotExist()
        composeRule.runOnIdle { assertTrue(edits.isEmpty()) }
    }

    @Test
    fun invalidForm_disablesEstimateAndShowsGuidance() {
        val state by mutableStateOf(
            PropertyValuationUiState(
                owner = testOwner,
                form = PropertyValuationForm(floorArea = "abc"),
            ),
        )

        composeRule.setContent {
            MaterialTheme {
                PropertyValuationScreen(
                    state = state,
                    onEdit = { _, _, _ -> },
                    onEstimate = {},
                    onRetry = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag(PropertyValuationTags.FLOOR_AREA).assertIsDisplayed()
        composeRule.onNodeWithTag(PropertyValuationTags.FORM_GUIDANCE).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PropertyValuationTags.ESTIMATE).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun validForm_estimateInvokesOwnerCallbackOnce() {
        val state by mutableStateOf(
            PropertyValuationUiState(
                owner = testOwner,
                form = validForm(),
            ),
        )
        val estimateOwners = mutableListOf<SessionKey>()

        composeRule.setContent {
            MaterialTheme {
                PropertyValuationScreen(
                    state = state,
                    onEdit = { _, _, _ -> },
                    onEstimate = { estimateOwners += it },
                    onRetry = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag(PropertyValuationTags.ESTIMATE)
            .performScrollTo()
            .assertIsEnabled()
            .performClick()

        composeRule.runOnIdle { assertEquals(listOf(testOwner), estimateOwners) }
    }

    @Test
    fun loadingStatus_disablesControlsAndShowsProgress() {
        val state by mutableStateOf(
            PropertyValuationUiState(
                owner = testOwner,
                form = validForm(),
                status = PropertyValuationStatus.Loading,
            ),
        )

        composeRule.setContent {
            MaterialTheme {
                PropertyValuationScreen(
                    state = state,
                    onEdit = { _, _, _ -> },
                    onEstimate = {},
                    onRetry = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag(PropertyValuationTags.COUNTY).assertIsNotEnabled()
        composeRule.onNodeWithTag(PropertyValuationTags.FLOOR_AREA).assertIsNotEnabled()
        composeRule.onNodeWithTag(PropertyValuationTags.ESTIMATE).performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag(PropertyValuationTags.LOADING).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun indicativeEstimateStatus_displaysFormattedAmountAndLabel() {
        val amount = 425000.0
        val expectedCurrency = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("en-IE")).format(amount)
        val state by mutableStateOf(
            PropertyValuationUiState(
                owner = testOwner,
                form = validForm(),
                status = PropertyValuationStatus.IndicativeEstimate(amount),
            ),
        )

        composeRule.setContent {
            MaterialTheme {
                PropertyValuationScreen(
                    state = state,
                    onEdit = { _, _, _ -> },
                    onEstimate = {},
                    onRetry = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag(PropertyValuationTags.RESULT)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Indicative estimate (EUR)", substring = true)
            .assertTextContains(expectedCurrency, substring = true)
    }

    @Test
    fun retryableStatus_showsExplicitRetryAndErrorFeedback() {
        val state by mutableStateOf(
            PropertyValuationUiState(
                owner = testOwner,
                form = validForm(),
                status = PropertyValuationStatus.Retryable,
            ),
        )
        val retryOwners = mutableListOf<SessionKey>()

        composeRule.setContent {
            MaterialTheme {
                PropertyValuationScreen(
                    state = state,
                    onEdit = { _, _, _ -> },
                    onEstimate = {},
                    onRetry = { retryOwners += it },
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag(PropertyValuationTags.ESTIMATE).assertDoesNotExist()
        composeRule.onNodeWithTag(PropertyValuationTags.STATUS).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(PropertyValuationTags.RETRY)
            .performScrollTo()
            .assertIsEnabled()
            .performClick()

        composeRule.runOnIdle { assertEquals(listOf(testOwner), retryOwners) }
    }
}
