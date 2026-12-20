package com.mortgee.al_mobile.ui.payment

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
import com.mortgee.al_mobile.data.repository.AppraisalRequestScope
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.ui.theme.ALMobileTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppraisalPaymentPanelTest {
    @get:Rule val composeRule = createComposeRule()
    private val scope = AppraisalRequestScope(SessionKey("fixture", 1), "fixture-app")
    private val unpaid = AppraisalPaymentPresentation(AppraisalStatus.UNPAID, 1375L, mayInitiate = true)
    private val pending = AppraisalPaymentPresentation(AppraisalStatus.PENDING, 1375L, needsVerification = true)
    private var state by mutableStateOf(AppraisalPaymentState(scope, unpaid))
    private var trusted by mutableStateOf(true)
    private var initiated = 0
    private var verified = 0
    private var refreshed = 0
    private var checkout: CheckoutHandle? = null

    private fun show() {
        composeRule.setContent {
            ALMobileTheme(dynamicColor = false) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AppraisalPaymentPanelContent(scope, state,
                        owns = { expected, snapshot -> trusted && expected == scope && snapshot == state },
                        onRefresh = { assertEquals(scope, it); refreshed++ },
                        onInitiate = { assertEquals(scope, it); initiated++ },
                        onVerify = { assertEquals(scope, it); verified++ },
                        onCheckout = { checkout = it },
                    )
                }
            }
        }
    }

    @Test fun unpaidQuoteAndAccessiblePayAction() {
        show()
        composeRule.onNodeWithText("Unpaid").assertIsDisplayed()
        composeRule.onNodeWithText("Fee:", substring = true).assertIsDisplayed()
        // Device locale may change symbol placement; fee derives from fixture cents, never default €50.
        composeRule.onNodeWithText("13", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Pay appraisal fee").performScrollTo().assertHeightIsAtLeast(48.dp)
            .assertIsEnabled().performClick()
        composeRule.runOnIdle { assertEquals(1, initiated) }
    }

    @Test fun loadingAndUnknownBlockRetryAndAllowRefreshOnlyWhenIdle() {
        state = state.copy(phase = PaymentPhase.INITIATING)
        show()
        composeRule.onNodeWithText("Preparing sandbox checkout…").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Pay appraisal fee").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithText("Refresh payment status").performScrollTo().assertIsNotEnabled()
        composeRule.runOnIdle { state = state.copy(phase = PaymentPhase.IDLE, notice = PaymentNotice.UNCONFIRMED) }
        composeRule.onNodeWithText("Payment not confirmed.", substring = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Pay appraisal fee").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithText("Refresh payment status").performScrollTo().assertIsEnabled().performClick()
        composeRule.runOnIdle { assertEquals(0, initiated); assertEquals(1, refreshed) }
    }

    @Test fun pendingCallbackDoesNotShowPaidAndVerifyIsExplicit() {
        state = state.copy(presentation = pending, notice = PaymentNotice.VERIFICATION_REQUIRED)
        show()
        composeRule.onNodeWithText("Payment pending").assertIsDisplayed()
        composeRule.onNodeWithText("Paid — verified by the lender").assertDoesNotExist()
        composeRule.onNodeWithText("Resume checkout").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithText("Verify payment").performScrollTo().assertIsEnabled().performClick()
        composeRule.runOnIdle {
            assertEquals(1, verified)
            state = state.copy(presentation = AppraisalPaymentPresentation(AppraisalStatus.PAID, 1375L),
                notice = PaymentNotice.NONE)
        }
        composeRule.onNodeWithText("Paid — verified by the lender").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Resume checkout").assertDoesNotExist()
        composeRule.onNodeWithText("Verify payment").assertDoesNotExist()
    }

    @Test fun staleOwnerHidesAllPaymentDetailsAndActions() {
        show()
        composeRule.runOnIdle { trusted = false }
        composeRule.onNodeWithText("Payment status unavailable.").assertIsDisplayed()
        composeRule.onNodeWithText("Fee:", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Pay appraisal fee").assertDoesNotExist()
        composeRule.onNodeWithText("Refresh payment status").assertDoesNotExist()
    }

    @Test fun checkoutHandleOnlyAndFailedDoesNotOfferReplacement() {
        val handle = CheckoutHandle(scope, 1)
        state = state.copy(presentation = pending.copy(mayPresentCheckout = true),
            phase = PaymentPhase.CHECKOUT_READY, checkoutHandle = handle)
        show()
        composeRule.onNodeWithText("Continue to sandbox checkout").performScrollTo()
            .assertHeightIsAtLeast(48.dp).performClick()
        composeRule.runOnIdle {
            assertEquals(handle, checkout)
            state = state.copy(presentation = pending.copy(status = AppraisalStatus.FAILED),
                phase = PaymentPhase.IDLE, checkoutHandle = null)
        }
        composeRule.onNodeWithText("Payment failed.", substring = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Pay appraisal fee").assertDoesNotExist()
        composeRule.onNodeWithText("Resume checkout").assertDoesNotExist()
        composeRule.onNodeWithText("Verify payment").performScrollTo().assertIsEnabled()
    }
}
