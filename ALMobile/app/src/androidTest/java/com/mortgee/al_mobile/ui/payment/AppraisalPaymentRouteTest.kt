package com.mortgee.al_mobile.ui.payment

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.AppraisalPaymentOperation
import com.mortgee.al_mobile.data.network.AppraisalPaymentSnapshot
import com.mortgee.al_mobile.data.network.SandboxCheckoutDetails
import com.mortgee.al_mobile.data.repository.AppraisalRepositoryOutcome
import com.mortgee.al_mobile.data.repository.AppraisalRequestScope
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppraisalPaymentRouteTest {
    @get:Rule val composeRule = createComposeRule()
    private val session = SessionKey("fixture", 1)
    private val selected = AppraisalRequestScope(session, "app_one")
    private val approved = "pk_test_synthetic"
    private val sessions = MutableStateFlow<SessionState>(
        SessionState.Authenticated(session, session.uid, "fixture@example.invalid", BackendRole.BORROWER))
    private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val calls = mutableListOf<AppraisalPaymentOperation>()
    private var returned = 0
    private var registrations = 0
    private lateinit var route: AppraisalPaymentRouteController

    @After fun cleanup() { coroutineScope.cancel() }

    private fun show(key: String?) {
        composeRule.setContent {
            val owner = androidx.compose.runtime.remember {
                AppraisalPaymentOwner(sessions, coroutineScope, { ownerScope, operation, _ ->
                    calls += operation
                    AppraisalRepositoryOutcome.Accepted(ownerScope, operation, AppraisalPaymentSnapshot(
                        ownerScope.applicationId, if (operation == AppraisalPaymentOperation.STATUS) "UNPAID" else "PENDING",
                        1375L, "eur", if (operation == AppraisalPaymentOperation.STATUS) null else "pi_example", null),
                        if (operation == AppraisalPaymentOperation.INITIATE)
                            SandboxCheckoutDetails("pi_example", "pi_example_secret_synthetic", approved) else null)
                })
            }
            val controller = androidx.compose.runtime.remember {
                AppraisalPaymentRouteController(owner, sessions, coroutineScope, key, {})
            }
            route = controller
            ALMobileTheme(dynamicColor = false) {
                AppraisalPaymentRouteContent(selected, controller, onBack = { returned++ }) { handle ->
                    androidx.compose.runtime.LaunchedEffect(handle) { registrations++ }
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test fun unconfiguredSandboxShowsExplanationAndDisablesCheckoutButStatusCanRefresh() {
        show(null)
        composeRule.onNodeWithText("Sandbox not configured.", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Pay appraisal fee").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithText("Refresh payment status").performScrollTo().assertIsEnabled().performClick()
        composeRule.runOnIdle {
            assertEquals(listOf(AppraisalPaymentOperation.STATUS, AppraisalPaymentOperation.STATUS), calls)
            assertEquals(0, registrations)
        }
    }

    @Test fun checkoutRegistrationIsOpaqueAndBackClearsItWithoutProvider() {
        show(approved)
        composeRule.onNodeWithText("Pay appraisal fee").performScrollTo().assertIsEnabled().performClick()
        composeRule.onNodeWithText("Continue to sandbox checkout").performScrollTo().assertIsEnabled().performClick()
        composeRule.runOnIdle { assertEquals(1, registrations); assertNotNull(route.binding.value) }
        composeRule.onNodeWithText("Back").performScrollTo().performClick()
        composeRule.runOnIdle {
            assertEquals(1, returned)
            assertNull(route.binding.value)
            assertNull(route.owner.state.value.scope)
        }
    }

    @Test fun staleAccountImmediatelyHidesPaymentControls() {
        show(approved)
        composeRule.runOnIdle {
            val fresh = session.copy(generation = 2)
            sessions.value = SessionState.Authenticated(fresh, fresh.uid, "fixture@example.invalid", BackendRole.BORROWER)
        }
        composeRule.onNodeWithText("Payment status unavailable.").assertIsDisplayed()
        composeRule.onNodeWithText("Pay appraisal fee").assertDoesNotExist()
        composeRule.runOnIdle { assertNull(route.owner.state.value.scope); assertEquals(1, calls.size) }
    }
}
