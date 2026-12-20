package com.mortgee.al_mobile.ui.payment

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.AppraisalPaymentOperation
import com.mortgee.al_mobile.data.network.AppraisalPaymentSnapshot
import com.mortgee.al_mobile.data.network.SandboxCheckoutDetails
import com.mortgee.al_mobile.data.repository.AppraisalRepositoryOutcome
import com.mortgee.al_mobile.data.repository.AppraisalRequestScope
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StripeSandboxPaymentSheetTest {
    private val key = SessionKey("fixture", 1)
    private val scope = AppraisalRequestScope(key, "fixture_app")
    private val approved = "pk_test_synthetic"
    private val sessions = MutableStateFlow<SessionState>(
        SessionState.Authenticated(key, key.uid, "fixture@example.invalid", BackendRole.BORROWER))
    private var details = SandboxCheckoutDetails("pi_example", "pi_example_secret_synthetic", approved)
    private var now = 0L
    private var initiated = 0
    private fun owner(coroutines: CoroutineScope) = AppraisalPaymentOwner(sessions, coroutines, { current, op, _ ->
        val snapshot = AppraisalPaymentSnapshot(current.applicationId,
            if (op == AppraisalPaymentOperation.STATUS) "UNPAID" else "PENDING", 1375L, "eur",
            if (op == AppraisalPaymentOperation.STATUS) null else "pi_example", null)
        if (op == AppraisalPaymentOperation.INITIATE) initiated++
        AppraisalRepositoryOutcome.Accepted(current, op, snapshot,
            if (op == AppraisalPaymentOperation.INITIATE) details else null)
    }, { now })

    @Test fun currentOneShotLaunchAndResultOnlyPermitVerification() = runTest {
        val owner = owner(backgroundScope)
        val gate = SandboxCheckoutGate(owner)
        owner.open(scope); runCurrent()
        owner.initiate(scope); runCurrent()
        val handle = checkNotNull(owner.state.value.checkoutHandle)
        var presents = 0
        assertEquals(SandboxLaunchOutcome.LAUNCHED, gate.launch(handle, approved) {
            assertSame(details, it)
            presents++
        })
        assertEquals(SandboxLaunchOutcome.NOT_LAUNCHED, gate.launch(handle, approved) { fail("Unexpected replay") })
        assertTrue(gate.complete(handle, CheckoutReturn.COMPLETED))
        assertFalse(gate.complete(handle, CheckoutReturn.COMPLETED))
        assertEquals(AppraisalStatus.PENDING, owner.state.value.presentation.status)
        assertTrue(owner.state.value.canVerify)
        assertEquals(1, presents)
        assertEquals(1, initiated)
    }

    @Test fun missingLiveAndWrongSandboxKeyNeverPresent() = runTest {
        val owner = owner(backgroundScope)
        val gate = SandboxCheckoutGate(owner)
        owner.open(scope); runCurrent()
        owner.initiate(scope); runCurrent()
        val handle = checkNotNull(owner.state.value.checkoutHandle)
        assertEquals(SandboxLaunchOutcome.NOT_LAUNCHED, gate.launch(handle, null) { fail("Missing key") })
        assertEquals(SandboxLaunchOutcome.NOT_LAUNCHED, gate.launch(handle, "pk_live_synthetic") { fail("Live key") })
        assertEquals(SandboxLaunchOutcome.CONFIGURATION_MISMATCH, gate.launch(handle, "pk_test_other") { fail("Wrong sandbox") })
        assertEquals(PaymentNotice.CHECKOUT_FAILED, owner.state.value.notice)
        assertEquals(AppraisalStatus.PENDING, owner.state.value.presentation.status)
    }

    @Test fun mismatchedIntentAndExpiredLeaseNeverPresent() = runTest {
        val owner = owner(backgroundScope)
        val gate = SandboxCheckoutGate(owner)
        details = SandboxCheckoutDetails("pi_example", "pi_other_secret_synthetic", approved)
        owner.open(scope); runCurrent()
        owner.initiate(scope); runCurrent()
        val badHandle = checkNotNull(owner.state.value.checkoutHandle)
        assertEquals(SandboxLaunchOutcome.CONFIGURATION_MISMATCH, gate.launch(badHandle, approved) { fail("Mismatched intent") })
        details = SandboxCheckoutDetails("pi_example", "pi_example_secret_synthetic", approved)
        owner.refresh(scope); runCurrent(); owner.initiate(scope); runCurrent()
        val expired = checkNotNull(owner.state.value.checkoutHandle)
        now = 60_000_000_000L
        assertEquals(SandboxLaunchOutcome.NOT_LAUNCHED, gate.launch(expired, approved) { fail("Expired lease") })
    }

    @Test fun staleResultCannotReleaseNewerSheetAndFailureRequestsVerify() = runTest {
        val owner = owner(backgroundScope)
        val gate = SandboxCheckoutGate(owner)
        owner.open(scope); runCurrent(); owner.initiate(scope); runCurrent()
        val old = checkNotNull(owner.state.value.checkoutHandle)
        assertEquals(SandboxLaunchOutcome.LAUNCHED, gate.launch(old, approved) {})
        owner.close(scope)
        owner.open(scope); runCurrent(); owner.initiate(scope); runCurrent()
        val current = checkNotNull(owner.state.value.checkoutHandle)
        assertEquals(SandboxLaunchOutcome.NOT_LAUNCHED, gate.launch(current, approved) { fail("Overlap") })
        assertFalse(gate.complete(old, CheckoutReturn.CANCELLED))
        assertEquals(SandboxLaunchOutcome.LAUNCHED, gate.launch(current, approved) {})
        assertFalse(gate.complete(old, CheckoutReturn.COMPLETED))
        assertTrue(gate.complete(current, CheckoutReturn.FAILED))
        assertEquals(PaymentNotice.CHECKOUT_FAILED, owner.state.value.notice)
        assertEquals(AppraisalStatus.PENDING, owner.state.value.presentation.status)
    }

    @Test fun launchExceptionNeverLogsOrMarksPaidAndRequiresReconciliation() = runTest {
        val owner = owner(backgroundScope)
        val gate = SandboxCheckoutGate(owner)
        owner.open(scope); runCurrent(); owner.initiate(scope); runCurrent()
        val handle = checkNotNull(owner.state.value.checkoutHandle)
        assertEquals(SandboxLaunchOutcome.VERIFY_REQUIRED, gate.launch(handle, approved) {
            throw IllegalStateException("synthetic context")
        })
        assertEquals(PaymentNotice.CHECKOUT_FAILED, owner.state.value.notice)
        assertEquals(AppraisalStatus.PENDING, owner.state.value.presentation.status)
    }
}
