package com.mortgee.al_mobile.ui.payment

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.AppraisalPaymentOperation
import com.mortgee.al_mobile.data.network.AppraisalPaymentSnapshot
import com.mortgee.al_mobile.data.network.SandboxCheckoutDetails
import com.mortgee.al_mobile.data.repository.AppraisalRepositoryOutcome
import com.mortgee.al_mobile.data.repository.AppraisalRequestScope
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppraisalPaymentOwnerTest {
    private val key = SessionKey("fixture", 1)
    private val first = AppraisalRequestScope(key, "app_one")
    private val second = first.copy(applicationId = "app_two")
    private val quote = AppraisalPaymentSnapshot(first.applicationId, "UNPAID", 1375L, "eur", null, null)
    private val pending = quote.copy(status = "PENDING", paymentId = "pi_example")
    private val paid = pending.copy(status = "PAID", paidAt = "2026-12-20T12:00:00Z")
    private val details = SandboxCheckoutDetails("pi_example", "pi_example_secret_synthetic", "pk_test_synthetic")
    private fun auth(k: SessionKey = key) = SessionState.Authenticated(k, k.uid, "fixture@example.invalid", BackendRole.BORROWER)
    private val sessions = MutableStateFlow<SessionState>(auth())
    private var now = 0L
    private val operations = mutableListOf<AppraisalPaymentOperation>()
    private var reply: suspend (AppraisalRequestScope, AppraisalPaymentOperation) -> AppraisalRepositoryOutcome =
        { s, op -> AppraisalRepositoryOutcome.Accepted(s, op, quote.copy(applicationId = s.applicationId), null) }

    private fun accepted(s: AppraisalRequestScope, op: AppraisalPaymentOperation,
        snap: AppraisalPaymentSnapshot, checkout: SandboxCheckoutDetails? = null) =
        AppraisalRepositoryOutcome.Accepted(s, op, snap.copy(applicationId = s.applicationId), checkout)

    private fun owner(scope: kotlinx.coroutines.CoroutineScope) =
        AppraisalPaymentOwner(sessions, scope, { s, op, guard ->
            assertTrue(guard(s))
            operations += op
            reply(s, op)
        }, { now })

    @Test fun explicitFlowNeverMarksPaidFromSheetAndDuplicateTapIsBlocked() = runTest {
        val owner = owner(backgroundScope)
        owner.open(first); runCurrent()
        assertTrue(owner.state.value.canInitiate)
        assertEquals(1375L, owner.state.value.presentation.amountCents)
        reply = { s, op -> accepted(s, op, pending, details) }
        owner.initiate(first); owner.initiate(first); runCurrent()
        assertEquals(listOf(AppraisalPaymentOperation.STATUS, AppraisalPaymentOperation.INITIATE), operations)
        val handle = checkNotNull(owner.state.value.checkoutHandle)
        assertFalse(owner.state.value.toString().contains("secret_synthetic"))
        assertSame(details, owner.takeCheckout(handle))
        assertNull(owner.takeCheckout(handle))
        assertTrue(owner.onCheckoutReturned(handle, CheckoutReturn.COMPLETED))
        assertFalse(owner.onCheckoutReturned(handle, CheckoutReturn.COMPLETED))
        assertEquals(AppraisalStatus.PENDING, owner.state.value.presentation.status)
        assertFalse(owner.state.value.canInitiate)
        assertTrue(owner.state.value.canVerify)
        reply = { s, op -> accepted(s, op, paid) }
        owner.verify(first); owner.verify(first); runCurrent()
        assertEquals(AppraisalStatus.PAID, owner.state.value.presentation.status)
        assertFalse(owner.state.value.canInitiate)
        assertEquals(3, operations.size)
    }

    @Test fun unknownInitiationForcesReadBeforeResumeAndReopenIsReadOnly() = runTest {
        val owner = owner(backgroundScope)
        owner.open(first); runCurrent()
        reply = { _, _ -> AppraisalRepositoryOutcome.Unconfirmed }
        owner.initiate(first); runCurrent()
        assertEquals(PaymentNotice.UNCONFIRMED, owner.state.value.notice)
        assertFalse(owner.state.value.canInitiate)
        owner.initiate(first); runCurrent(); assertEquals(2, operations.size)
        reply = { s, op -> accepted(s, op, pending) }
        owner.refresh(first); runCurrent()
        assertTrue(owner.state.value.canInitiate)
        owner.close(first)
        owner.open(first); runCurrent()
        assertEquals(listOf(AppraisalPaymentOperation.STATUS, AppraisalPaymentOperation.INITIATE,
            AppraisalPaymentOperation.STATUS, AppraisalPaymentOperation.STATUS), operations)
        assertTrue(owner.state.value.canVerify)
    }

    @Test fun expiredCheckoutAndStaleCallbacksCannotTriggerVerify() = runTest {
        val owner = owner(backgroundScope)
        owner.open(first); runCurrent()
        reply = { s, op -> accepted(s, op, pending, details) }
        owner.initiate(first); runCurrent()
        val handle = checkNotNull(owner.state.value.checkoutHandle)
        now = 60_000_000_000L
        assertNull(owner.takeCheckout(handle))
        assertEquals(PaymentNotice.CHECKOUT_EXPIRED, owner.state.value.notice)
        assertFalse(owner.onCheckoutReturned(handle, CheckoutReturn.COMPLETED))
        assertFalse(owner.state.value.canInitiate)
        owner.open(second); runCurrent()
        assertFalse(owner.onCheckoutReturned(handle, CheckoutReturn.COMPLETED))
        assertEquals(second, owner.state.value.scope)
    }

    @Test fun unconsumedLeaseExpiresWithoutUserAction() = runTest {
        val owner = owner(backgroundScope)
        owner.open(first); runCurrent()
        reply = { s, op -> accepted(s, op, pending, details) }
        owner.initiate(first); runCurrent()
        val handle = checkNotNull(owner.state.value.checkoutHandle)
        advanceTimeBy(60_000); runCurrent()
        assertNull(owner.state.value.checkoutHandle)
        assertEquals(PaymentNotice.CHECKOUT_EXPIRED, owner.state.value.notice)
        assertNull(owner.takeCheckout(handle))
        assertEquals(2, operations.size)
    }

    @Test fun selectedApplicationAndSessionChangeDiscardLateResultsAndHandles() = runTest {
        val owner = owner(backgroundScope)
        owner.open(first); runCurrent()
        val gate = CompletableDeferred<Unit>()
        reply = { s, op -> gate.await(); accepted(s, op, pending, details) }
        owner.initiate(first); runCurrent()
        owner.open(second)
        reply = { s, op -> accepted(s, op, quote) }
        gate.complete(Unit); runCurrent()
        assertEquals(second, owner.state.value.scope)
        assertNull(owner.state.value.checkoutHandle)
        reply = { s, op -> accepted(s, op, pending, details) }
        owner.initiate(second); runCurrent()
        val handle = checkNotNull(owner.state.value.checkoutHandle)
        sessions.value = auth(key.copy(generation = 2))
        assertNull(owner.takeCheckout(handle))
        runCurrent()
        assertNull(owner.state.value.scope)
        assertFalse(owner.onCheckoutReturned(handle, CheckoutReturn.COMPLETED))
    }

    @Test fun cancellingSheetNeedsVerificationAndTransportCancellationDoesNotUnlockInitiate() = runTest {
        val owner = owner(backgroundScope)
        owner.open(first); runCurrent()
        reply = { s, op -> accepted(s, op, pending, details) }
        owner.initiate(first); runCurrent()
        val handle = checkNotNull(owner.state.value.checkoutHandle)
        assertNotNull(owner.takeCheckout(handle))
        assertTrue(owner.onCheckoutReturned(handle, CheckoutReturn.CANCELLED))
        assertEquals(AppraisalStatus.PENDING, owner.state.value.presentation.status)
        assertEquals(PaymentNotice.CHECKOUT_CANCELLED, owner.state.value.notice)
        assertFalse(owner.state.value.canInitiate)
        reply = { _, _ -> throw CancellationException("fixture") }
        owner.verify(first); runCurrent()
        assertEquals(PaymentNotice.UNCONFIRMED, owner.state.value.notice)
        assertFalse(owner.state.value.canInitiate)
    }

    @Test fun malformedAndDeniedResultsDoNotShowPaidAndFailedNeedsVerification() = runTest {
        val owner = owner(backgroundScope)
        owner.open(first); runCurrent()
        reply = { s, op -> accepted(s, op, paid.copy(paymentId = null)) }
        owner.initiate(first); runCurrent()
        assertEquals(AppraisalStatus.UNPAID, owner.state.value.presentation.status)
        assertEquals(PaymentNotice.UNCONFIRMED, owner.state.value.notice)
        reply = { s, op -> accepted(s, op, pending.copy(status = "FAILED")) }
        owner.refresh(first); runCurrent()
        assertFalse(owner.state.value.canInitiate)
        assertTrue(owner.state.value.canVerify)
        reply = { _, _ -> AppraisalRepositoryOutcome.Http(403) }
        owner.verify(first); runCurrent()
        assertEquals(PaymentNotice.DENIED, owner.state.value.notice)
        assertEquals(AppraisalStatus.UNAVAILABLE, owner.state.value.presentation.status)
    }
}
