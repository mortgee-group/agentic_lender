package com.mortgee.al_mobile.ui.landing

import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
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
import com.mortgee.al_mobile.ui.loan.BorrowerLandingDestinationGate
import com.mortgee.al_mobile.ui.loan.LandingDestination
import com.mortgee.al_mobile.ui.loan.LandingDestinationState
import com.mortgee.al_mobile.ui.loan.activeBorrowerKey
import com.mortgee.al_mobile.ui.support.SupportViewModel
import com.mortgee.al_mobile.ui.support.SupportRoute
import com.mortgee.al_mobile.ui.support.SupportBack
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
    private var valuationCalls = 0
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
            val liveState = sessions.collectAsStateWithLifecycle().value
            val live = liveState.activeBorrowerKey()
            val current = profile
            val expected = current?.key ?: key
            val eligible = current != null && current.activeBorrowerKey() == expected && live == expected
            // Model the gate in the fixture's parent: like the production host, it
            // survives child unmount/remount without storing a parallel support flag.
            val gate = remember(expected, eligible) { BorrowerLandingDestinationGate(expected) }
            DisposableEffect(gate) { onDispose { gate.discard() } }
            val snapshot by gate.state.collectAsStateWithLifecycle()
            val idle = snapshot as? LandingDestinationState.Idle
            val active = current?.let {
                gate.activeIfEligible(it, liveState, true, false, false, snapshot)
            }
            val supportDraft = support.state.collectAsStateWithLifecycle().value
            LaunchedEffect(gate, current, liveState) {
                if (current != null) gate.reconcile(current, liveState, true, false, false)
            }

            ALMobileTheme(dynamicColor = false) {
                if (mounted && current != null) {
                    if (active?.destination == LandingDestination.SUPPORT) {
                        SupportRoute(
                            expectedOwner = active.owner,
                            viewModel = support,
                            onBack = {
                                val latest = support.state.value
                                if (!support.owns(active.owner, latest) ||
                                    support.back(active.owner, latest) == SupportBack.Leave
                                ) gate.close(active)
                            },
                        )
                    } else {
                        BorrowerLandingContent(
                            authenticatedState = current,
                            liveBorrowerKey = live,
                            onSignOut = null,
                            onStartLoanApplication = { error("Unexpected loan") },
                            onViewApplicationStatuses = { error("Unexpected status") },
                            onRateService = { reviewCalls++ },
                            onCheckPropertyValue = { valuationCalls++ },
                            onOpenSupport = if (eligible && idle != null && support.owns(expected, supportDraft)) {
                                {
                                    if (support.owns(expected, support.state.value)) {
                                        gate.tryOpen(
                                            idle, expected, LandingDestination.SUPPORT,
                                            current, sessions.value, true, false, false,
                                        )
                                    }
                                }
                            } else null,
                        )
                    }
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
        text(R.string.property_valuation_entry).performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, reviewCalls)
            assertEquals(1, valuationCalls)
        }

        open()
        text(R.string.review_title).assertDoesNotExist()
        text(R.string.property_valuation_entry).assertDoesNotExist()
        back()
        text(R.string.review_title).performScrollTo().assertIsEnabled().performClick()
        text(R.string.property_valuation_entry).performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(2, reviewCalls)
            assertEquals(2, valuationCalls)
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
            text(R.string.property_valuation_entry).assertDoesNotExist()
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
            text(R.string.property_valuation_entry).assertDoesNotExist()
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
