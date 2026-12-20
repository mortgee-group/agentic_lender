package com.mortgee.al_mobile.ui.reviews

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReviewScreenTest {
    @get:Rule val composeRule = createComposeRule()
    private val key = SessionKey("fixture", 1)
    private var state by mutableStateOf(ReviewDraft(owner = key))
    private var trusted by mutableStateOf(true)
    private var submissions = 0

    private fun show() {
        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                ReviewScreen(
                    expectedOwner = key,
                    state = state,
                    owns = { owner, draft -> trusted && owner == key && draft.owner == owner },
                    onRating = { _, rating -> state = state.copy(rating = rating, status = ReviewDraftStatus.Idle) },
                    onComment = { _, comment -> state = state.copy(comment = comment, status = ReviewDraftStatus.Idle) },
                    onSubmit = { submissions++ },
                    onBack = {},
                )
            }
        }
    }

    private fun submitButton() = composeRule.onNodeWithText("Submit review")
    private fun comment() = composeRule.onNode(hasSetTextAction())

    @Test fun selectsAccessibleRatingAndSubmitsValidDraftWithoutClearing() {
        show()
        submitButton().performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithText("5 of 5").performScrollTo()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick().assertIsSelected()
        comment().performScrollTo().performTextReplacement("  Great  ")
        composeRule.onNodeWithText("5 / 1000 characters").performScrollTo().assertIsDisplayed()
        submitButton().performScrollTo().assertIsEnabled().performClick()
        composeRule.runOnIdle {
            assertEquals(1, submissions)
            assertEquals("  Great  ", state.comment)
            assertEquals(5, state.rating)
        }
    }

    @Test fun overLimitRetainsRawDraftAndDisablesSubmit() {
        state = ReviewDraft(key, 5, "😀".repeat(1001))
        show()
        composeRule.onNodeWithText("1001 / 1000 characters").performScrollTo().assertIsDisplayed()
        submitButton().performScrollTo().assertIsNotEnabled()
        composeRule.runOnIdle { assertEquals(2002, state.comment.length) }
    }

    @Test fun sendingAndUnconfirmedDisableReplayRetainInputThenConfirmedShowsResult() {
        state = ReviewDraft(key, 5, "Synthetic draft", ReviewDraftStatus.Sending)
        show()
        composeRule.onNodeWithText("Submitting review…").performScrollTo().assertIsDisplayed()
        submitButton().performScrollTo().assertIsNotEnabled()
        composeRule.runOnIdle { state = state.copy(status = ReviewDraftStatus.Unconfirmed) }
        composeRule.onNodeWithText("Submission not confirmed.", substring = true).performScrollTo().assertIsDisplayed()
        submitButton().performScrollTo().assertIsNotEnabled()
        composeRule.runOnIdle {
            assertEquals("Synthetic draft", state.comment)
            assertEquals(0, submissions)
            state = ReviewDraft(owner = key, status = ReviewDraftStatus.Confirmed)
        }
        composeRule.onNodeWithText("Review submitted").performScrollTo().assertIsDisplayed()
        submitButton().performScrollTo().assertIsNotEnabled()
    }

    @Test fun trustedOwnerLossHidesDraftAndSubmissionControls() {
        state = ReviewDraft(key, 4, "Private fixture")
        show()
        composeRule.runOnIdle { trusted = false }
        composeRule.onNodeWithText("Review is unavailable.").assertIsDisplayed()
        composeRule.onNodeWithText("Private fixture").assertDoesNotExist()
        submitButton().assertDoesNotExist()
    }
}
