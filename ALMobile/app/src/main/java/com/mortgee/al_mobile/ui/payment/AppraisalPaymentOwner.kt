package com.mortgee.al_mobile.ui.payment

import androidx.annotation.MainThread
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.AppraisalPaymentOperation
import com.mortgee.al_mobile.data.network.SandboxCheckoutDetails
import com.mortgee.al_mobile.data.network.appraisalApplicationIdPattern
import com.mortgee.al_mobile.data.repository.AppraisalRepositoryOutcome
import com.mortgee.al_mobile.data.repository.AppraisalRequestScope
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal enum class PaymentPhase { IDLE, LOADING, INITIATING, VERIFYING, CHECKOUT_READY, CHECKOUT_OPEN }
internal enum class PaymentNotice {
    NONE, NOT_SENT, UNCONFIRMED, DENIED, INVALID, NOT_FOUND, CONFLICT, SERVICE_UNAVAILABLE,
    VERIFICATION_REQUIRED, CHECKOUT_CANCELLED, CHECKOUT_FAILED, CHECKOUT_EXPIRED
}
internal enum class CheckoutReturn { COMPLETED, CANCELLED, FAILED }
internal data class CheckoutHandle(val scope: AppraisalRequestScope, val generation: Long)

internal data class AppraisalPaymentState(
    val scope: AppraisalRequestScope? = null,
    val presentation: AppraisalPaymentPresentation = AppraisalPaymentPresentation(AppraisalStatus.UNAVAILABLE),
    val phase: PaymentPhase = PaymentPhase.IDLE,
    val notice: PaymentNotice = PaymentNotice.NONE,
    val checkoutHandle: CheckoutHandle? = null,
) {
    val canRefresh: Boolean get() = scope != null && phase == PaymentPhase.IDLE
    val canInitiate: Boolean get() = canRefresh && notice == PaymentNotice.NONE &&
        presentation.status in setOf(AppraisalStatus.UNPAID, AppraisalStatus.PENDING)
    val canVerify: Boolean get() = canRefresh && presentation.needsVerification &&
        notice != PaymentNotice.DENIED && notice != PaymentNotice.NOT_FOUND
}

/** Main-thread-only owner. Route supplies a trusted selected application from current
 * borrower history. Secrets are call-local or held in a short-lived single-use lease,
 * never in observable state, a saved snapshot, or logs. No automatic POST/polling. */
internal class AppraisalPaymentOwner(
    private val sessions: StateFlow<SessionState>,
    private val scope: CoroutineScope,
    private val execute: suspend (
        AppraisalRequestScope, AppraisalPaymentOperation, (AppraisalRequestScope) -> Boolean
    ) -> AppraisalRepositoryOutcome,
    private val nowNanos: () -> Long = System::nanoTime,
) {
    private val _state = MutableStateFlow(AppraisalPaymentState())
    val state: StateFlow<AppraisalPaymentState> = _state.asStateFlow()

    private class Attempt(val owner: AppraisalRequestScope, val generation: Long,
        val operation: AppraisalPaymentOperation, val job: Job)
    private class CheckoutLease(val handle: CheckoutHandle, val details: SandboxCheckoutDetails, val issued: Long)
    private var generation = 0L
    private var inFlight: Attempt? = null
    private var ready: CheckoutLease? = null
    private var launched: CheckoutHandle? = null
    private var expiry: Job? = null

    init { scope.launch { sessions.collect { syncSession() } } }

    private fun isBorrower(expected: AppraisalRequestScope): Boolean {
        val auth = sessions.value as? SessionState.Authenticated ?: return false
        return auth.key == expected.session && auth.uid == expected.session.uid && auth.role == BackendRole.BORROWER
    }

    @MainThread
    fun owns(expected: AppraisalRequestScope): Boolean =
        isBorrower(expected) && _state.value.scope == expected

    /** Initial/reopened route explicitly reads status; if pending, caller may request one verify. */
    @MainThread
    fun open(expected: AppraisalRequestScope) {
        syncSession()
        if (!isBorrower(expected) || !appraisalApplicationIdPattern.matches(expected.applicationId)) return
        if (owns(expected) && _state.value.phase != PaymentPhase.IDLE) return
        reset(expected)
        // No post-publication stale write if a state observer changes selection synchronously.
        if (owns(expected) && _state.value.phase == PaymentPhase.IDLE) refresh(expected)
    }

    @MainThread
    fun close(expected: AppraisalRequestScope) {
        syncSession()
        if (owns(expected)) reset(null)
    }

    @MainThread
    fun refresh(expected: AppraisalRequestScope) {
        syncSession()
        if (owns(expected) && state.value.canRefresh) start(expected, AppraisalPaymentOperation.STATUS)
    }

    @MainThread
    fun initiate(expected: AppraisalRequestScope) {
        syncSession()
        if (owns(expected) && state.value.canInitiate) start(expected, AppraisalPaymentOperation.INITIATE)
    }

    @MainThread
    fun verify(expected: AppraisalRequestScope) {
        syncSession()
        if (owns(expected) && state.value.canVerify) start(expected, AppraisalPaymentOperation.VERIFY)
    }

    /** Lease is one-shot. The actual provider integration is deferred. */
    @MainThread
    fun takeCheckout(handle: CheckoutHandle): SandboxCheckoutDetails? {
        syncSession()
        val lease = ready ?: return null
        if (!owns(handle.scope) || lease.handle != handle || state.value.checkoutHandle != handle ||
            state.value.phase != PaymentPhase.CHECKOUT_READY) return null
        ready = null
        expiry?.cancel()
        expiry = null
        if (nowNanos() - lease.issued !in 0 until 60_000_000_000L) {
            _state.value = state.value.copy(phase = PaymentPhase.IDLE, checkoutHandle = null,
                presentation = state.value.presentation.copy(mayPresentCheckout = false),
                notice = PaymentNotice.CHECKOUT_EXPIRED)
            return null
        }
        launched = handle
        _state.value = state.value.copy(phase = PaymentPhase.CHECKOUT_OPEN, checkoutHandle = null,
            presentation = state.value.presentation.copy(mayPresentCheckout = false))
        return lease.details.takeIf { owns(handle.scope) && launched == handle }
    }

    /** Return true once to request Core verify. Even completed sheets never set PAID. */
    @MainThread
    fun onCheckoutReturned(handle: CheckoutHandle, result: CheckoutReturn): Boolean {
        syncSession()
        if (!owns(handle.scope) || launched != handle || state.value.phase != PaymentPhase.CHECKOUT_OPEN)
            return false
        launched = null
        _state.value = state.value.copy(phase = PaymentPhase.IDLE, checkoutHandle = null,
            notice = when (result) {
                CheckoutReturn.COMPLETED -> PaymentNotice.VERIFICATION_REQUIRED
                CheckoutReturn.CANCELLED -> PaymentNotice.CHECKOUT_CANCELLED
                CheckoutReturn.FAILED -> PaymentNotice.CHECKOUT_FAILED
            })
        return owns(handle.scope) && generation == handle.generation
    }

    private fun start(expected: AppraisalRequestScope, operation: AppraisalPaymentOperation) {
        if (inFlight != null || !scope.isActive) return
        val before = state.value
        lateinit var attempt: Attempt
        val job = scope.launch(start = CoroutineStart.LAZY) {
            if (!current(attempt)) return@launch
            try {
                val result = execute(expected, operation) { it == expected && current(attempt) }
                finish(attempt, if (isActive) result else AppraisalRepositoryOutcome.Unconfirmed)
            } catch (cancelled: CancellationException) {
                finish(attempt, AppraisalRepositoryOutcome.Unconfirmed)
                throw cancelled
            } catch (_: Exception) {
                finish(attempt, AppraisalRepositoryOutcome.Unconfirmed)
            }
        }
        attempt = Attempt(expected, ++generation, operation, job)
        inFlight = attempt
        ready = null
        launched = null
        _state.value = before.copy(phase = when (operation) {
            AppraisalPaymentOperation.STATUS -> PaymentPhase.LOADING
            AppraisalPaymentOperation.INITIATE -> PaymentPhase.INITIATING
            AppraisalPaymentOperation.VERIFY -> PaymentPhase.VERIFYING
        }, notice = PaymentNotice.NONE, checkoutHandle = null)
        if (current(attempt)) job.start()
        else {
            if (inFlight === attempt) inFlight = null
            job.cancel()
            syncSession()
        }
    }

    private fun current(attempt: Attempt): Boolean = inFlight === attempt &&
        generation == attempt.generation && owns(attempt.owner)

    private fun finish(attempt: Attempt, result: AppraisalRepositoryOutcome) {
        if (!current(attempt)) {
            syncSession()
            return
        }
        val before = state.value
        inFlight = null
        if (result is AppraisalRepositoryOutcome.Accepted &&
            result.scope == attempt.owner && result.operation == attempt.operation) {
            val snap = result.snapshot
            val active = PaymentScope(attempt.owner.session, attempt.owner.applicationId)
            val presented = presentAppraisalPayment(active, AppraisalPaymentEvidence(
                active, snap.applicationId, when (attempt.operation) {
                    AppraisalPaymentOperation.STATUS -> PaymentResponseSource.CORE_STATUS
                    AppraisalPaymentOperation.INITIATE -> PaymentResponseSource.CORE_INITIATION
                    AppraisalPaymentOperation.VERIFY -> PaymentResponseSource.CORE_VERIFICATION
                }, snap.status, snap.amountCents, snap.currency, snap.paymentId, snap.paidAt, result.checkout != null,
            ))
            if (presented.status != AppraisalStatus.UNAVAILABLE &&
                !(before.presentation.status == AppraisalStatus.PAID && presented.status != AppraisalStatus.PAID)) {
                if (presented.mayPresentCheckout && result.checkout != null) {
                    val handle = CheckoutHandle(attempt.owner, attempt.generation)
                    ready = CheckoutLease(handle, result.checkout, nowNanos())
                    val expiring = scope.launch(start = CoroutineStart.LAZY) {
                        delay(60_000)
                        if (ready?.handle == handle && owns(handle.scope)) {
                            ready = null
                            expiry = null
                            _state.value = state.value.copy(phase = PaymentPhase.IDLE, checkoutHandle = null,
                                presentation = state.value.presentation.copy(mayPresentCheckout = false),
                                notice = PaymentNotice.CHECKOUT_EXPIRED)
                        }
                    }
                    expiry = expiring
                    _state.value = before.copy(presentation = presented, phase = PaymentPhase.CHECKOUT_READY,
                        notice = PaymentNotice.NONE, checkoutHandle = handle)
                    if (ready?.handle == handle) expiring.start() else expiring.cancel()
                } else {
                    _state.value = before.copy(presentation = presented, phase = PaymentPhase.IDLE,
                        notice = PaymentNotice.NONE, checkoutHandle = null)
                }
                return
            }
        }
        val notice = when (result) {
            AppraisalRepositoryOutcome.NotSent -> PaymentNotice.NOT_SENT
            AppraisalRepositoryOutcome.InvalidApplication -> PaymentNotice.INVALID
            is AppraisalRepositoryOutcome.Http -> when (result.code) {
                401, 403 -> PaymentNotice.DENIED
                404 -> PaymentNotice.NOT_FOUND
                409 -> PaymentNotice.CONFLICT
                422 -> PaymentNotice.INVALID
                502, 503 -> PaymentNotice.SERVICE_UNAVAILABLE
                else -> PaymentNotice.UNCONFIRMED
            }
            else -> PaymentNotice.UNCONFIRMED
        }
        _state.value = before.copy(phase = PaymentPhase.IDLE, notice = notice, checkoutHandle = null,
            presentation = if (notice in setOf(PaymentNotice.DENIED, PaymentNotice.NOT_FOUND))
                AppraisalPaymentPresentation(AppraisalStatus.UNAVAILABLE)
            else before.presentation.copy(mayPresentCheckout = false))
    }

    private fun syncSession() {
        val owner = _state.value.scope ?: return
        if (!isBorrower(owner)) reset(null)
    }

    private fun reset(next: AppraisalRequestScope?) {
        val old = inFlight
        inFlight = null
        generation++
        expiry?.cancel()
        expiry = null
        ready = null
        launched = null
        _state.value = AppraisalPaymentState(scope = next)
        old?.job?.cancel()
    }
}
