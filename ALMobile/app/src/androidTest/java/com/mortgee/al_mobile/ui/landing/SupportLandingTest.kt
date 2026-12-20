package com.mortgee.al_mobile.ui.landing

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.repository.SupportSubmitResult
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.loan.BorrowerLandingContent
import com.mortgee.al_mobile.ui.loan.activeBorrowerKey
import com.mortgee.al_mobile.ui.support.SupportViewModel
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SupportLandingTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val key = SessionKey("borrower", 1)
    private val borrower = SessionState.Authenticated(key, key.uid, "a@example.invalid", BackendRole.BORROWER)
    private val sessions = MutableStateFlow<SessionState>(borrower)
    private var profile by mutableStateOf<SessionState.Authenticated?>(borrower)
    private var mounted by mutableStateOf(true)
    private var calls = 0
    private var reviewCalls = 0
    private val reply = CompletableDeferred<SupportSubmitResult>()

    private fun show() {
        compose.setContent {
            val support = viewModel {
                SupportViewModel(sessions) { owner, _ ->
                    assertEquals(key, owner)
                    calls++
                    reply.await()
                }
            }
            val live = sessions.collectAsStateWithLifecycle().value.activeBorrowerKey()
            ALMobileTheme(dynamicColor = false) {
                val current = profile
                if (mounted && current != null) {
                    BorrowerLandingContent(
                        authenticatedState = current,
                        liveBorrowerKey = live,
                        support = support,
                        onSignOut = null,
                        onStartLoanApplication = { error("Unexpected loan") },
                        onViewApplicationStatuses = { error("Unexpected status") },
                        onRateService = { reviewCalls++ },
                    )
                } else if (mounted) {
                    AuthenticatedLandingScreen(onOpenSupport = { error("Unexpected support") })
                }
            }
        }
    }

    private fun text(id: Int) = compose.onNodeWithText(context.getString(id))
    private fun open() = text(R.string.support_title).performScrollTo().assertIsEnabled().performClick()
    private fun back() = compose.onNodeWithContentDescription(context.getString(R.string.support_back)).performClick()
    private fun fill() {
        val fields = compose.onAllNodes(hasSetTextAction())
        fields[0].performScrollTo().performTextReplacement("Example")
        fields[1].performScrollTo().performTextReplacement("Synthetic question")
    }

    @Test
    fun borrowerCanOpenFormAndReturnToExistingLandingActions() {
        show()
        open()
        text(R.string.support_subject).assertExists()
        text(R.string.support_submit).assertIsNotEnabled()
        back()
        text(R.string.support_title).performScrollTo().assertIsDisplayed()
        text(R.string.application_status_view).assertIsEnabled()
        compose.onNodeWithText("Apply for a mortgage").assertIsEnabled()
        compose.runOnIdle { assertEquals(0, calls) }
    }

    @Test
    fun reviewCallbackSurvivesSupportLandingWrapper() {
        show()
        text(R.string.review_title).performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, reviewCalls) }

        open()
        text(R.string.review_title).assertDoesNotExist()
        back()
        text(R.string.review_title).performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(2, reviewCalls)
            assertEquals(0, calls)
        }
    }

    @Test
    fun noEntryForStaffMissingOrForeignSessions() {
        show()
        for (role in listOf(BackendRole.BROKER, BackendRole.UNDERWRITER)) {
            compose.runOnIdle { profile = borrower.copy(role = role) }
            text(R.string.support_title).assertDoesNotExist()
            text(R.string.review_title).assertDoesNotExist()
        }
        compose.runOnIdle { profile = null }
        text(R.string.support_title).assertDoesNotExist()
        for (other in listOf(
            SessionState.SignedOut, borrower.copy(key = SessionKey("other", 2), uid = "other"),
            borrower.copy(key = key.copy(generation = 3)), borrower.copy(role = BackendRole.BROKER),
        )) {
            compose.runOnIdle {
                profile = borrower
                sessions.value = other
            }
            text(R.string.support_title).assertDoesNotExist()
            text(R.string.review_title).assertDoesNotExist()
        }
    }

    @Test
    fun unfinishedDraftSurvivesRemountAndDiscardReturnsToLanding() {
        show()
        open()
        fill()
        compose.runOnIdle { mounted = false }
        compose.waitForIdle()
        compose.runOnIdle { mounted = true }
        compose.onNodeWithText("Synthetic question").assertExists()
        back()
        text(R.string.support_keep_editing).performClick()
        compose.onNodeWithText("Example").assertExists()
        back()
        text(R.string.support_discard_leave).performClick()
        open()
        text(R.string.support_submit).assertIsNotEnabled()
        compose.onNodeWithText("Synthetic question").assertDoesNotExist()
    }

    @Test
    fun pendingAndUnknownCannotSubmitAgainAcrossBackAndReopen() {
        show()
        open()
        fill()
        text(R.string.support_submit).performScrollTo().performClick()
        text(R.string.support_sending).assertIsNotEnabled()
        back()
        text(R.string.support_sending).assertExists()
        compose.runOnIdle { reply.complete(SupportSubmitResult.Unknown) }
        text(R.string.support_unknown).assertExists()
        back()
        open()
        text(R.string.support_unknown).assertExists()
        text(R.string.support_submit).assertDoesNotExist()
        compose.onNodeWithText("Synthetic question").assertExists()
        compose.runOnIdle { assertEquals(1, calls) }
    }

    @Test
    fun changedGenerationClosesFormAndNewBorrowerStartsEmpty() {
        show()
        open()
        fill()
        val next = borrower.copy(key = key.copy(generation = 2))
        compose.runOnIdle { sessions.value = next }
        text(R.string.support_title).assertDoesNotExist()
        compose.onNodeWithText("Synthetic question").assertDoesNotExist()
        compose.runOnIdle { profile = next }
        open()
        text(R.string.support_submit).assertIsNotEnabled()
        compose.onNodeWithText("Synthetic question").assertDoesNotExist()
    }
}
