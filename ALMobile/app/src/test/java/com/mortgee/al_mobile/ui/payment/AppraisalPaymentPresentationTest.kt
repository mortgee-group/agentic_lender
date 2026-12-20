package com.mortgee.al_mobile.ui.payment

import com.mortgee.al_mobile.data.session.SessionKey
import org.junit.Assert.*
import org.junit.Test

class AppraisalPaymentPresentationTest {
    private val scope = PaymentScope(SessionKey("synthetic-owner", 1), "synthetic-app")
    private val base = AppraisalPaymentEvidence(scope, scope.applicationId,
        PaymentResponseSource.CORE_STATUS, "UNPAID", 1375L, "eur")
    private fun show(evidence: AppraisalPaymentEvidence) = presentAppraisalPayment(scope, evidence)

    @Test fun unpaidQuoteComesFromCore() {
        val result = show(base)
        assertEquals(1375L, result.amountCents)
        assertTrue(result.mayInitiate)
        assertFalse(result.mayPresentCheckout)
    }

    @Test fun pendingCheckoutRequiresAllEvidenceFromInitiation() {
        val pending = base.copy(status = "PENDING", source = PaymentResponseSource.CORE_INITIATION,
            paymentId = "synthetic-intent", hasValidCheckoutDetails = true)
        assertTrue(show(pending).mayPresentCheckout)
        assertFalse(show(pending.copy(hasValidCheckoutDetails = false)).mayPresentCheckout)
        assertFalse(show(pending.copy(paymentId = null)).mayPresentCheckout)
        assertFalse(show(pending.copy(source = PaymentResponseSource.CORE_STATUS)).mayPresentCheckout)
        assertTrue(show(pending.copy(hasValidCheckoutDetails = false)).needsVerification)
    }

    @Test fun providerReturnRequestsVerificationOnlyForMatchingScope() {
        assertTrue(afterAppraisalCheckoutReturn(scope, scope))
        assertFalse(afterAppraisalCheckoutReturn(scope.copy(applicationId = "other"), scope))
        assertFalse(afterAppraisalCheckoutReturn(null, scope))
        assertEquals(AppraisalStatus.PENDING, show(base.copy(status = "PENDING")).status)
    }

    @Test fun onlyCompleteCorePaidEvidenceForCurrentScopeShowsPaid() {
        val paid = base.copy(status = "PAID", source = PaymentResponseSource.CORE_VERIFICATION,
            paymentId = "synthetic-intent", paidAt = "2026-12-20T12:00:00Z")
        assertEquals(AppraisalStatus.PAID, show(paid).status)
        assertFalse(show(paid).mayPresentCheckout)
        assertEquals(AppraisalStatus.UNAVAILABLE, show(paid.copy(paymentId = null)).status)
        assertEquals(AppraisalStatus.UNAVAILABLE, show(paid.copy(paidAt = null)).status)
        assertEquals(AppraisalStatus.UNAVAILABLE, show(paid.copy(applicationId = "other")).status)
        assertEquals(AppraisalStatus.UNAVAILABLE,
            presentAppraisalPayment(scope.copy(session = SessionKey("synthetic-owner", 2)), paid).status)
        assertNull(presentAppraisalPayment(null, paid).amountCents)
    }

    @Test fun failedOrMalformedEvidenceNeverEnablesCheckout() {
        assertFalse(show(base.copy(status = "FAILED")).mayPresentCheckout)
        for (invalid in listOf(base.copy(amountCents = 0), base.copy(amountCents = null),
            base.copy(currency = "usd"), base.copy(status = "unknown"))) {
            assertEquals(AppraisalStatus.UNAVAILABLE, show(invalid).status)
            assertFalse(show(invalid).mayInitiate)
        }
    }
}
