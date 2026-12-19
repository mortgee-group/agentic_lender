package com.mortgee.al_mobile.ui.messaging

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.repository.ConversationSendOutcome
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationSendViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val key = SessionKey("fixture", 1)
    private val owner = SendOwner(key, "C1")
    private val raw = "  x\n"
    private val receipt = ConversationSendOutcome.Confirmed("C1", "M1", key.uid)

    private class Call(
        val owner: SendOwner,
        val message: String,
        val reply: Continuation<ConversationSendOutcome>,
    )

    private val calls = mutableListOf<Call>()
    private val vm by lazy {
        ConversationSendViewModel { session, id, message ->
            // Intentionally allow a response after cancellation.
            suspendCoroutine { calls += Call(SendOwner(session, id), message, it) }
        }
    }

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun compose() {
        vm.open(key, "C1")
        vm.updateDraft(raw)
    }

    private fun assertState(draft: String, status: SendStatus) {
        assertEquals(ConversationSendUiState(owner, draft, status), vm.state.value)
    }

    @Test
    fun explicitSendLocksSynchronouslyAndConfirmsOnlyOnce() = runTest(dispatcher) {
        vm.updateDraft(raw)
        vm.send()
        assertEquals(ConversationSendUiState(), vm.state.value)
        compose()
        runCurrent()
        assertTrue(calls.isEmpty())
        vm.send()
        assertState(raw, SendStatus.Sending)
        vm.send()
        runCurrent()
        vm.open(key, "C1")
        vm.updateDraft(raw)
        vm.send()
        runCurrent()
        val call = calls.single()
        assertEquals(owner, call.owner)
        assertEquals(raw, call.message)
        call.reply.resume(receipt)
        runCurrent()
        assertState("", SendStatus.Confirmed("M1"))
    }

    @Test
    fun confirmationPreservesEditsEvenWhenTextReturnsToOriginal() = runTest(dispatcher) {
        for (latest in listOf("y", raw)) {
            compose()
            vm.send()
            runCurrent()
            vm.updateDraft("y")
            vm.updateDraft(latest)
            vm.send()
            runCurrent()
            calls.last().reply.resume(receipt)
            runCurrent()
            assertState(latest, SendStatus.Confirmed("M1"))
            assertTrue(vm.acknowledgeConfirmedReceipt(ConfirmedSendReceipt(owner, "M1")))
        }
        assertEquals(2, calls.size)
    }

    @Test
    fun validationUsesRawCodePointsBeforeTrimmingAndDoesNotDispatch() = runTest(dispatcher) {
        vm.open(key, "C1")
        for (invalid in listOf("", " \t\u0085\u00a0", " " + "x".repeat(2000))) {
            vm.updateDraft(invalid)
            vm.send()
            runCurrent()
            assertState(invalid, SendStatus.InvalidDraft)
            assertTrue(calls.isEmpty())
        }
        val valid = "\uD83D\uDE00".repeat(2000)
        vm.updateDraft(valid)
        vm.send()
        runCurrent()
        calls.single().reply.resume(receipt)
        runCurrent()
        assertState("", SendStatus.Confirmed("M1"))
    }

    @Test
    fun definiteFailuresKeepDraftAndAllowOnlyExplicitRetry() = runTest(dispatcher) {
        compose()
        val failures = listOf(
            ConversationSendOutcome.TokenUnavailable to SendStatus.TokenUnavailable,
            ConversationSendOutcome.Denied(403) to SendStatus.Denied(403),
            ConversationSendOutcome.Rejected(422) to SendStatus.Rejected(422),
        )
        for ((outcome, status) in failures) {
            vm.send()
            runCurrent()
            calls.last().reply.resume(outcome)
            runCurrent()
            assertState(raw, status)
        }
        assertEquals(failures.size, calls.size)
    }

    @Test
    fun unknownAndInvalidReceiptsBlockEvenAfterEditingOrReopeningSameOwner() = runTest(dispatcher) {
        val outcomes = listOf(
            ConversationSendOutcome.Unconfirmed,
            receipt.copy(conversationId = "C2"),
            receipt.copy(senderId = "other"),
            receipt.copy(messageId = " "),
        )
        for (outcome in outcomes) {
            compose()
            vm.send()
            runCurrent()
            calls.last().reply.resume(outcome)
            runCurrent()
            assertState(raw, SendStatus.Unconfirmed)
            vm.open(key, "C1")
            vm.send()
            vm.updateDraft("z")
            vm.send()
            runCurrent()
            assertState("z", SendStatus.Unconfirmed)
            vm.open(null, null)
        }
        assertEquals(outcomes.size, calls.size)
    }

    @Test
    fun cancellationAndLostResponseRemainUnconfirmed() = runTest(dispatcher) {
        for (failure in listOf(CancellationException(), IOException())) {
            compose()
            vm.send()
            runCurrent()
            val reply = calls.last().reply
            reply.resumeWithException(failure)
            runCurrent()
            if (failure is CancellationException) assertTrue(reply.context[Job]!!.isCancelled)
            assertState(raw, SendStatus.Unconfirmed)
            vm.send()
            runCurrent()
            assertState(raw, SendStatus.Unconfirmed)
            vm.open(null, null)
        }
        assertEquals(2, calls.size)
    }

    @Test
    fun cancelledJobCannotConfirmEvenIfSubmissionReturnsSuccess() = runTest(dispatcher) {
        compose()
        vm.send()
        runCurrent()
        val reply = calls.single().reply
        reply.context[Job]!!.cancel()
        reply.resume(receipt)
        runCurrent()
        assertState(raw, SendStatus.Unconfirmed)
        vm.send()
        runCurrent()
        assertEquals(1, calls.size)
    }

    @Test
    fun leavingInFlightAndReturningBlocksDuplicatesEvenAfterLateSuccess() = runTest(dispatcher) {
        compose()
        vm.send()
        runCurrent()
        val late = calls.single().reply
        vm.open(key, "C2")
        assertTrue(late.context[Job]!!.isCancelled)
        assertEquals(ConversationSendUiState(SendOwner(key, "C2")), vm.state.value)
        vm.updateDraft("other draft")
        vm.open(key, "C1")
        assertState("", SendStatus.Unconfirmed)
        vm.updateDraft(raw)
        vm.send()
        runCurrent()
        late.resume(receipt)
        runCurrent()
        assertState(raw, SendStatus.Unconfirmed)
        vm.send()
        runCurrent()
        assertEquals(1, calls.size)
    }

    @Test
    fun unconfirmedGuardsSurviveRoundTripByExactIdWithoutDrafts() = runTest(dispatcher) {
        for (id in listOf("C1", "c1")) {
            vm.open(key, id)
            assertEquals(ConversationSendUiState(SendOwner(key, id)), vm.state.value)
            vm.updateDraft(raw)
            vm.send()
            runCurrent()
            calls.last().reply.resume(ConversationSendOutcome.Unconfirmed)
            runCurrent()
        }
        for (id in listOf("C1", "c1")) {
            vm.open(key, id)
            assertEquals(
                ConversationSendUiState(SendOwner(key, id), status = SendStatus.Unconfirmed),
                vm.state.value,
            )
            vm.updateDraft("edited")
            vm.send()
            runCurrent()
        }
        assertEquals(2, calls.size)
    }

    @Test
    fun closeKeepsGuardUntilGenerationChangesEvenWhileClosed() = runTest(dispatcher) {
        compose()
        vm.send()
        runCurrent()
        calls.single().reply.resume(ConversationSendOutcome.Unconfirmed)
        runCurrent()
        vm.open(key, null)
        assertEquals(ConversationSendUiState(), vm.state.value)
        vm.open(key, "C1")
        assertState("", SendStatus.Unconfirmed)
        vm.updateDraft(raw)
        vm.send()
        runCurrent()
        assertEquals(1, calls.size)

        vm.open(key, null)
        val next = key.copy(generation = 2)
        vm.open(next, null)
        vm.open(next, "C1")
        assertEquals(ConversationSendUiState(SendOwner(next, "C1")), vm.state.value)
        vm.updateDraft(raw)
        vm.send()
        runCurrent()
        assertEquals(2, calls.size)
        assertEquals(SendOwner(next, "C1"), calls.last().owner)
        calls.last().reply.resume(receipt)
        runCurrent()
    }

    @Test
    fun identityChangesClearAndLateReturnsCannotUnlockReopenedScope() = runTest(dispatcher) {
        val switches = listOf(
            owner.copy(key = key.copy(generation = 2)),
            owner.copy(key = key.copy(uid = "other")),
            null,
        )
        for (next in switches) {
            compose()
            vm.send()
            runCurrent()
            val late = calls.last().reply
            vm.open(next?.key, next?.conversationId)
            assertEquals(ConversationSendUiState(next), vm.state.value)
            assertTrue(late.context[Job]!!.isCancelled)
            compose()
            vm.send()
            runCurrent()
            late.resume(receipt)
            runCurrent()
            assertState(raw, SendStatus.Sending)
            vm.send()
            runCurrent()
            calls.last().reply.resume(receipt)
            runCurrent()
            assertState("", SendStatus.Confirmed("M1"))
            assertTrue(vm.acknowledgeConfirmedReceipt(ConfirmedSendReceipt(owner, "M1")))
        }
        assertEquals(switches.size * 2, calls.size)
    }

    @Test
    fun sessionLossClearsOwnerAndDraft() = runTest(dispatcher) {
        for (outcome in listOf(ConversationSendOutcome.NoActiveSession, ConversationSendOutcome.StaleSession)) {
            compose()
            vm.send()
            runCurrent()
            calls.last().reply.resume(outcome)
            runCurrent()
            assertEquals(ConversationSendUiState(), vm.state.value)
        }
    }

    private fun authenticated(
        sessionKey: SessionKey,
        role: BackendRole = BackendRole.BORROWER,
        uid: String = sessionKey.uid,
        displayName: String? = null,
    ): SessionState.Authenticated = SessionState.Authenticated(
        key = sessionKey,
        uid = uid,
        email = "${sessionKey.uid}@example.com",
        role = role,
        displayName = displayName,
    )

    private fun observedVm(sessions: MutableStateFlow<SessionState>): ConversationSendViewModel =
        ConversationSendViewModel(sessions) { session, id, message ->
            suspendCoroutine { calls += Call(SendOwner(session, id), message, it) }
        }

    @Test
    fun sessionObserverClearsUnmountedDraftAndUnresolvedGuardOnSignOutRoleOrAccountSwitch() = runTest(dispatcher) {
        val sessions = MutableStateFlow<SessionState>(authenticated(key))
        val observed = observedVm(sessions)
        observed.open(key, "C1")
        observed.updateDraft(raw)
        observed.send()
        runCurrent()
        calls.single().reply.resume(ConversationSendOutcome.Unconfirmed)
        runCurrent()
        assertEquals(ConversationSendUiState(owner, raw, SendStatus.Unconfirmed), observed.state.value)

        observed.open(key, null)
        sessions.value = authenticated(key, displayName = "Back")
        runCurrent()
        observed.open(key, "C1")
        assertEquals(ConversationSendUiState(owner, "", SendStatus.Unconfirmed), observed.state.value)
        assertTrue(observed.owns(owner))

        observed.open(key, null)
        sessions.value = SessionState.SignedOut
        runCurrent()
        val keyGen2 = key.copy(generation = 2)
        val ownerGen2 = SendOwner(keyGen2, "C1")
        sessions.value = authenticated(keyGen2)
        runCurrent()
        observed.open(keyGen2, "C1")
        assertEquals(ConversationSendUiState(ownerGen2, "", SendStatus.Idle), observed.state.value)

        observed.updateDraft(raw)
        observed.send()
        runCurrent()
        val lateGen2 = calls.last().reply
        val keyB = SessionKey("userB", 3)
        val ownerB = SendOwner(keyB, "C1")
        sessions.value = authenticated(keyB)
        assertFalse(observed.owns(ownerGen2))
        assertFalse(observed.owns(ownerB))
        runCurrent()
        assertEquals(ConversationSendUiState(), observed.state.value)
        assertTrue(lateGen2.context[Job]!!.isCancelled)
        lateGen2.resume(receipt)
        runCurrent()
        assertEquals(ConversationSendUiState(), observed.state.value)

        observed.open(keyB, "C1")
        observed.updateDraft(raw)
        observed.send()
        runCurrent()
        val lateB = calls.last().reply
        sessions.value = authenticated(keyB, role = BackendRole.BROKER)
        assertFalse(observed.owns(ownerB))
        runCurrent()
        assertEquals(ConversationSendUiState(), observed.state.value)
        assertTrue(lateB.context[Job]!!.isCancelled)
    }

    @Test
    fun imperativeChecksBlockStaleDraftSendAndLateACallbackCannotClearActiveB() = runTest(dispatcher) {
        val keyA = SessionKey("userA", 1)
        val keyB = SessionKey("userB", 2)
        val ownerA = SendOwner(keyA, "C1")
        val ownerB = SendOwner(keyB, "C1")
        val sessions = MutableStateFlow<SessionState>(authenticated(keyA))
        val observed = observedVm(sessions)
        observed.open(keyA, "C1")
        observed.updateDraft(raw)
        observed.send()
        runCurrent()
        val lateA = calls.single().reply

        sessions.value = authenticated(keyB)
        assertFalse(observed.owns(ownerA))
        observed.updateDraft("stale")
        assertEquals(ConversationSendUiState(), observed.state.value)
        assertTrue(lateA.context[Job]!!.isCancelled)
        observed.send()
        assertEquals(1, calls.size)

        observed.open(keyB, "C1")
        observed.updateDraft("hello B")
        observed.send()
        runCurrent()
        assertEquals(ConversationSendUiState(ownerB, "hello B", SendStatus.Sending), observed.state.value)
        assertTrue(observed.owns(ownerB))
        assertEquals(2, calls.size)

        observed.open(keyA, "C1")
        runCurrent()
        assertEquals(ConversationSendUiState(ownerB, "hello B", SendStatus.Sending), observed.state.value)
        assertFalse(calls.last().reply.context[Job]!!.isCancelled)

        lateA.resume(ConversationSendOutcome.StaleSession)
        runCurrent()
        assertEquals(ConversationSendUiState(ownerB, "hello B", SendStatus.Sending), observed.state.value)
        assertFalse(calls.last().reply.context[Job]!!.isCancelled)

        calls.last().reply.resume(ConversationSendOutcome.Confirmed("C1", "MB", keyB.uid))
        runCurrent()
        assertEquals(ConversationSendUiState(ownerB, "", SendStatus.Confirmed("MB")), observed.state.value)
        assertTrue(observed.acknowledgeConfirmedReceipt(ConfirmedSendReceipt(ownerB, "MB")))

        observed.updateDraft("again")
        observed.send()
        runCurrent()
        val inFlightB = calls.last().reply
        sessions.value = SessionState.SignedOut
        inFlightB.resume(ConversationSendOutcome.Confirmed("C1", "MB2", keyB.uid))
        runCurrent()
        assertEquals(ConversationSendUiState(), observed.state.value)
        assertFalse(observed.owns(ownerB))
    }

    @Test
    fun sameActiveKeyPreservesDraftInFlightSendAndExplicitCloseGuard() = runTest(dispatcher) {
        val sessions = MutableStateFlow<SessionState>(authenticated(key))
        val observed = observedVm(sessions)
        observed.open(key, "C1")
        observed.updateDraft(raw)
        observed.send()
        runCurrent()
        val inFlight = calls.single().reply

        sessions.value = authenticated(key, displayName = "Same Key")
        runCurrent()
        assertEquals(ConversationSendUiState(owner, raw, SendStatus.Sending), observed.state.value)
        assertFalse(inFlight.context[Job]!!.isCancelled)
        assertTrue(observed.owns(owner))

        observed.open(key, null)
        assertTrue(inFlight.context[Job]!!.isCancelled)
        assertEquals(ConversationSendUiState(), observed.state.value)
        sessions.value = authenticated(key, displayName = "Still Same")
        runCurrent()

        observed.open(key, "C1")
        assertEquals(ConversationSendUiState(owner, "", SendStatus.Unconfirmed), observed.state.value)
        assertTrue(observed.owns(owner))
        observed.updateDraft("retry")
        observed.send()
        runCurrent()
        assertEquals(1, calls.size)
    }

    @Test
    fun pendingConfirmedReceiptSurvivesDraftEditAndBlocksSecondSendUntilExactAck() = runTest(dispatcher) {
        compose()
        vm.send()
        runCurrent()
        calls.single().reply.resume(receipt)
        runCurrent()

        val receipt1 = ConfirmedSendReceipt(owner, "M1")
        assertEquals(receipt1, vm.pendingConfirmedReceipt.value)
        assertState("", SendStatus.Confirmed("M1"))

        // Draft edit transitions editable status to Idle without clearing sticky receipt.
        vm.updateDraft("second message")
        assertState("second message", SendStatus.Idle)
        assertEquals(receipt1, vm.pendingConfirmedReceipt.value)

        // Second send is blocked at authoritative VM mutation boundary while prior receipt awaits acceptance.
        vm.send()
        runCurrent()
        assertEquals(1, calls.size)
        assertState("second message", SendStatus.Idle)
        assertEquals(receipt1, vm.pendingConfirmedReceipt.value)

        // Even an invalid draft does not mutate status to InvalidDraft while blocked by pending receipt.
        vm.updateDraft("   ")
        vm.send()
        runCurrent()
        assertEquals(1, calls.size)
        assertState("   ", SendStatus.Idle)
        assertEquals(receipt1, vm.pendingConfirmedReceipt.value)

        // Stale or mismatched acknowledgements cannot clear the current receipt.
        assertFalse(vm.acknowledgeConfirmedReceipt(ConfirmedSendReceipt(owner, "M0")))
        assertFalse(vm.acknowledgeConfirmedReceipt(ConfirmedSendReceipt(SendOwner(key, "C2"), "M1")))
        assertFalse(vm.acknowledgeConfirmedReceipt(ConfirmedSendReceipt(SendOwner(key.copy(generation = 2), "C1"), "M1")))
        assertFalse(vm.acknowledgeConfirmedReceipt(ConfirmedSendReceipt(owner, " ")))
        assertEquals(receipt1, vm.pendingConfirmedReceipt.value)

        // Exact matching receipt is acknowledged only once.
        assertTrue(vm.acknowledgeConfirmedReceipt(receipt1))
        assertNull(vm.pendingConfirmedReceipt.value)
        assertFalse(vm.acknowledgeConfirmedReceipt(receipt1))

        // After exact acceptance, a second send dispatches and produces a distinct receipt.
        vm.updateDraft("second message")
        vm.send()
        runCurrent()
        assertEquals(2, calls.size)
        calls.last().reply.resume(ConversationSendOutcome.Confirmed("C1", "M2", key.uid))
        runCurrent()

        val receipt2 = ConfirmedSendReceipt(owner, "M2")
        assertEquals(receipt2, vm.pendingConfirmedReceipt.value)
        assertState("", SendStatus.Confirmed("M2"))

        // Stale older ack for M1 cannot clear current M2 receipt.
        assertFalse(vm.acknowledgeConfirmedReceipt(receipt1))
        assertEquals(receipt2, vm.pendingConfirmedReceipt.value)
        assertTrue(vm.acknowledgeConfirmedReceipt(receipt2))
        assertNull(vm.pendingConfirmedReceipt.value)
    }

    @Test
    fun pendingConfirmedReceiptPreservedOnSameOpenAndClearedOnCloseSwitchOrOwnerLoss() = runTest(dispatcher) {
        val sessions = MutableStateFlow<SessionState>(authenticated(key))
        val observed = observedVm(sessions)
        observed.open(key, "C1")
        observed.updateDraft(raw)
        observed.send()
        runCurrent()
        calls.last().reply.resume(receipt)
        runCurrent()

        val receipt1 = ConfirmedSendReceipt(owner, "M1")
        assertEquals(receipt1, observed.pendingConfirmedReceipt.value)

        // Idempotent reopen for same owner + conversation (config recreation) preserves sticky receipt.
        observed.open(key, "C1")
        assertEquals(receipt1, observed.pendingConfirmedReceipt.value)

        // Explicit close clears pending confirmed receipt.
        observed.open(key, null)
        assertNull(observed.pendingConfirmedReceipt.value)
        assertFalse(observed.acknowledgeConfirmedReceipt(receipt1))

        // Conversation switch clears pending confirmed receipt.
        observed.open(key, "C1")
        observed.updateDraft(raw)
        observed.send()
        runCurrent()
        calls.last().reply.resume(ConversationSendOutcome.Confirmed("C1", "M2", key.uid))
        runCurrent()
        assertEquals(ConfirmedSendReceipt(owner, "M2"), observed.pendingConfirmedReceipt.value)
        observed.open(key, "C2")
        assertNull(observed.pendingConfirmedReceipt.value)

        // Real owner/session loss clears pending confirmed receipt immediately.
        observed.updateDraft(raw)
        observed.send()
        runCurrent()
        calls.last().reply.resume(ConversationSendOutcome.Confirmed("C2", "M3", key.uid))
        runCurrent()
        val receipt3 = ConfirmedSendReceipt(SendOwner(key, "C2"), "M3")
        assertEquals(receipt3, observed.pendingConfirmedReceipt.value)

        sessions.value = SessionState.SignedOut
        assertFalse(observed.acknowledgeConfirmedReceipt(receipt3))
        assertNull(observed.pendingConfirmedReceipt.value)
        assertEquals(ConversationSendUiState(), observed.state.value)
    }
}
