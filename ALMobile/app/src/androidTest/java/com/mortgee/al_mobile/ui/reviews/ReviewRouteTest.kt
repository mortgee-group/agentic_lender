package com.mortgee.al_mobile.ui.reviews

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.repository.ReviewSubmissionOutcome
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReviewRouteTest {
    @get:Rule val composeRule = createComposeRule()
    private val key = SessionKey("fixture", 1)
    private val sessions = MutableStateFlow<SessionState>(
        SessionState.Authenticated(key, key.uid, "fixture@example.invalid", BackendRole.BORROWER),
    )
    private val reply = CompletableDeferred<ReviewSubmissionOutcome>()
    private lateinit var owner: ReviewDraftOwner
    private var exits = 0

    private fun show() {
        composeRule.setContent {
            val scope = rememberCoroutineScope()
            owner = remember { ReviewDraftOwner(sessions, scope) { _, _ -> reply.await() } }
            ALMobileTheme(dynamicColor = false) {
                ReviewRouteContent(key, owner, sessions, onBack = { exits++ })
            }
        }
        composeRule.runOnIdle {
            owner.selectRating(key, 5)
            owner.setComment(key, "Synthetic draft")
        }
    }

    @Test fun dirtyBackRequiresConfirmationAndOnlyDiscardClears() {
        show()
        composeRule.onNodeWithText("Back").performScrollTo().performClick()
        composeRule.onNodeWithText("Discard review draft?").assertIsDisplayed()
        composeRule.onNodeWithText("Keep editing").performClick()
        composeRule.runOnIdle { assertEquals("Synthetic draft", owner.state.value.comment); assertEquals(0, exits) }
        composeRule.onNodeWithText("Back").performScrollTo().performClick()
        composeRule.onNodeWithText("Discard and leave").performClick()
        composeRule.runOnIdle { assertEquals(ReviewDraft(owner = key), owner.state.value); assertEquals(1, exits) }
    }

    @Test fun pendingBackWarnsAndPreservesLockedDraft() {
        show()
        composeRule.onNodeWithText("Submit review").performScrollTo().performClick()
        composeRule.onNodeWithText("Back").performScrollTo().performClick()
        composeRule.onNodeWithText("Leave this review?").assertIsDisplayed()
        composeRule.onNodeWithText("Leave and keep draft").performClick()
        composeRule.runOnIdle {
            assertEquals("Synthetic draft", owner.state.value.comment)
            assertFalse(owner.discard(key, owner.state.value))
            assertEquals(1, exits)
            reply.complete(ReviewSubmissionOutcome.Unconfirmed)
        }
    }

    @Test fun sessionLossHidesOldDraftAndDismissesPrompt() {
        show()
        composeRule.onNodeWithText("Back").performScrollTo().performClick()
        composeRule.onNodeWithText("Discard review draft?").assertIsDisplayed()
        composeRule.runOnIdle { sessions.value = SessionState.SignedOut }
        composeRule.onNodeWithText("Review is unavailable.").assertIsDisplayed()
        composeRule.onNodeWithText("Discard review draft?").assertDoesNotExist()
        composeRule.onNodeWithText("Synthetic draft").assertDoesNotExist()
    }
}
