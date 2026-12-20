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
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppraisalPaymentRouteControllerTest {
    private val session = SessionKey("fixture", 1)
    private val selected = AppraisalRequestScope(session, "app_one")
    private val other = selected.copy(applicationId = "app_two")
    private val approved = "pk_test_synthetic"
    private val sessions = MutableStateFlow<SessionState>(auth(session))
    private val calls = mutableListOf<AppraisalPaymentOperation>()
    private var preparations = 0

    private fun auth(key: SessionKey, role: BackendRole = BackendRole.BORROWER) =
        SessionState.Authenticated(key, key.uid, "fixture@example.invalid", role)

    private class Fixture(val controller: AppraisalPaymentRouteController, val gate: SandboxCheckoutGate)
    private fun fixture(coroutines: CoroutineScope, configuredKey: String?): Fixture {
        val owner = AppraisalPaymentOwner(sessions, coroutines, { scope, op, _ ->
            calls += op
            val snapshot = AppraisalPaymentSnapshot(scope.applicationId,
                when (op) {
                    AppraisalPaymentOperation.STATUS -> "UNPAID"
                    AppraisalPaymentOperation.INITIATE -> "PENDING"
                    AppraisalPaymentOperation.VERIFY -> "PAID"
                }, 1375L, "eur", if (op == AppraisalPaymentOperation.STATUS) null else "pi_example",
                if (op == AppraisalPaymentOperation.VERIFY) "2026-12-20T12:00:00Z" else null)
            AppraisalRepositoryOutcome.Accepted(scope, op, snapshot,
                if (op == AppraisalPaymentOperation.INITIATE)
                    SandboxCheckoutDetails("pi_example", "pi_example_secret_synthetic", approved) else null)
        })
        val gate = SandboxCheckoutGate(owner)
        return Fixture(AppraisalPaymentRouteController(owner, sessions, coroutines, configuredKey, gate::abandon), gate)
    }

    private fun launch(f: Fixture, handle: CheckoutHandle) {
        f.controller.presentOnce(handle) { approvedKey ->
            assertEquals(approved, approvedKey)
            f.gate.launch(handle, approvedKey) { preparations++ }
        }
    }

    @Test fun missingOrLiveKeyDisablesAllMutationAndAllowsRead() = runTest {
        for (invalid in listOf(null, "", "pk_live_synthetic")) {
            calls.clear()
            val f = fixture(backgroundScope, invalid)
            f.controller.open(selected); runCurrent()
            assertFalse(f.controller.checkoutConfigured)
            f.controller.initiate(selected)
            f.controller.verify(selected)
            f.controller.requestCheckout(CheckoutHandle(selected, 1))
            runCurrent()
            assertNull(f.controller.binding.value)
            assertEquals(listOf(AppraisalPaymentOperation.STATUS), calls)
            f.controller.refresh(selected); runCurrent()
            assertEquals(listOf(AppraisalPaymentOperation.STATUS, AppraisalPaymentOperation.STATUS), calls)
            f.controller.close(selected)
        }
    }

    @Test fun originalHandleRegistersOnceAndOnlyCoreVerificationCanShowPaid() = runTest {
        val f = fixture(backgroundScope, approved)
        f.controller.open(selected); runCurrent()
        f.controller.initiate(selected); runCurrent()
        val handle = checkNotNull(f.controller.owner.state.value.checkoutHandle)
        f.controller.requestCheckout(handle); f.controller.requestCheckout(handle)
        assertEquals(handle, f.controller.binding.value)
        launch(f, handle)
        launch(f, handle) // recreation cannot launch again
        assertEquals(1, preparations)
        f.controller.open(selected); runCurrent() // same route after rotation
        assertEquals(handle, f.controller.binding.value)
        assertEquals(AppraisalStatus.PENDING, f.controller.owner.state.value.presentation.status)
        f.controller.onResult(handle) { f.gate.complete(handle, CheckoutReturn.COMPLETED) }
        f.controller.onResult(handle) { fail("Duplicate provider result"); false }
        assertEquals(AppraisalStatus.PENDING, f.controller.owner.state.value.presentation.status)
        runCurrent()
        assertEquals(AppraisalStatus.PAID, f.controller.owner.state.value.presentation.status)
        assertNull(f.controller.binding.value)
        assertEquals(listOf(AppraisalPaymentOperation.STATUS, AppraisalPaymentOperation.INITIATE,
            AppraisalPaymentOperation.VERIFY), calls)
    }

    @Test fun accountAndApplicationChangeRetireOriginalRegistration() = runTest {
        val f = fixture(backgroundScope, approved)
        f.controller.open(selected); runCurrent()
        f.controller.initiate(selected); runCurrent()
        val old = checkNotNull(f.controller.owner.state.value.checkoutHandle)
        f.controller.requestCheckout(old); launch(f, old)
        f.controller.open(other); runCurrent()
        f.controller.initiate(other); runCurrent()
        val fresh = checkNotNull(f.controller.owner.state.value.checkoutHandle)
        f.controller.requestCheckout(fresh); launch(f, fresh)
        f.controller.onResult(old) { fail("Stale callback"); false }
        assertEquals(fresh, f.controller.binding.value)
        sessions.value = auth(session.copy(generation = 2))
        runCurrent()
        f.controller.onResult(fresh) { fail("Old account callback"); false }
        assertNull(f.controller.binding.value)
        assertNull(f.controller.owner.state.value.scope)
        assertFalse(calls.contains(AppraisalPaymentOperation.VERIFY))
    }

    @Test fun backClearsPendingLeaseAndReopeningOnlyReadsStatus() = runTest {
        val f = fixture(backgroundScope, approved)
        f.controller.open(selected); runCurrent()
        f.controller.initiate(selected); runCurrent()
        val handle = checkNotNull(f.controller.owner.state.value.checkoutHandle)
        f.controller.requestCheckout(handle)
        f.controller.close(selected)
        launch(f, handle)
        assertEquals(0, preparations)
        assertNull(f.controller.binding.value)
        assertNull(f.controller.owner.state.value.scope)
        f.controller.open(selected); runCurrent()
        assertEquals(listOf(AppraisalPaymentOperation.STATUS, AppraisalPaymentOperation.INITIATE,
            AppraisalPaymentOperation.STATUS), calls)
    }

    @Test fun bindingObserverReopeningOnCloseCannotLoseFreshSelection() = runTest {
        val f = fixture(backgroundScope, approved)
        f.controller.open(selected); runCurrent()
        f.controller.initiate(selected); runCurrent()
        val handle = checkNotNull(f.controller.owner.state.value.checkoutHandle)
        f.controller.requestCheckout(handle)
        var reopened = false
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            f.controller.binding.collect { binding ->
                if (binding == null && !reopened) {
                    reopened = true
                    f.controller.open(selected)
                }
            }
        }
        f.controller.close(selected); runCurrent()
        assertTrue(reopened)
        assertTrue(f.controller.owns(selected))
        assertEquals(AppraisalStatus.UNPAID, f.controller.owner.state.value.presentation.status)
        assertNull(f.controller.binding.value)
    }

    @Test fun mismatchLocksFurtherPaymentMutationsAndNeverRequestsVerification() = runTest {
        val f = fixture(backgroundScope, "pk_test_other")
        f.controller.open(selected); runCurrent()
        f.controller.initiate(selected); runCurrent()
        val handle = checkNotNull(f.controller.owner.state.value.checkoutHandle)
        f.controller.requestCheckout(handle)
        f.controller.presentOnce(handle) { approvedKey ->
            f.gate.launch(handle, approvedKey) { fail("Mismatched key must not launch") }
        }
        runCurrent()
        assertTrue(f.controller.configurationMismatch.value)
        assertFalse(f.controller.checkoutConfigured)
        assertNull(f.controller.binding.value)
        assertEquals(listOf(AppraisalPaymentOperation.STATUS, AppraisalPaymentOperation.INITIATE), calls)
        f.controller.refresh(selected); runCurrent()
        f.controller.initiate(selected); f.controller.verify(selected); runCurrent()
        assertEquals(listOf(AppraisalPaymentOperation.STATUS, AppraisalPaymentOperation.INITIATE,
            AppraisalPaymentOperation.STATUS), calls)
    }

    @Test fun staffOrWrongGenerationNeverOpenOrDispatch() = runTest {
        val f = fixture(backgroundScope, approved)
        sessions.value = auth(session, BackendRole.BROKER)
        f.controller.open(selected); runCurrent()
        sessions.value = auth(session.copy(generation = 2))
        f.controller.open(selected); runCurrent()
        assertTrue(calls.isEmpty())
        assertNull(f.controller.owner.state.value.scope)
    }
}
