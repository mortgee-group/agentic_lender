package com.mortgee.al_mobile.ui.support

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.SupportRequestCreateDto
import com.mortgee.al_mobile.data.network.SupportRequestReceiptDto
import com.mortgee.al_mobile.data.repository.SupportSubmitResult
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SupportSubmitControllerTest {
    private val first = SessionKey("alpha", 1)
    private val next = first.copy(generation = 2)
    private val active = SessionState.Authenticated(first, first.uid, "a@example.invalid", BackendRole.BORROWER)
    private val sessions = MutableStateFlow<SessionState>(active)
    private val subject = "\u0085 Help \u3000"
    private val message = "  Example\ntext  "
    private val receipt = SupportRequestReceiptDto("req_1", "SUBMITTED", "2026-12-19T10:00:00Z")
    private val success = SupportSubmitResult.Submitted(first, receipt)
    private val calls = mutableListOf<Pair<SessionKey, SupportRequestCreateDto>>()

    private fun TestScope.form(
        scope: CoroutineScope = backgroundScope,
        reply: suspend () -> SupportSubmitResult = { success },
    ) = SupportSubmitController(sessions, scope) { owner, dto ->
        calls.add(owner to dto)
        reply()
    }

    private fun SupportSubmitController.fill(): SupportDraft {
        edit(state.value, subject, message)
        return state.value
    }

    private fun assertRaw(draft: SupportDraft) {
        assertTrue(draft.dirty)
        assertEquals(subject, draft.subject)
        assertEquals(message, draft.message)
    }

    @Test
    fun unicodeFieldErrorsPreserveInputAndPreventDispatch() = runTest {
        val form = form()
        val symbol = "🌍"
        for ((title, body) in listOf(
            "\u0085\u3000" to message, subject to symbol.repeat(2001),
            symbol.repeat(121) to "  ",
        )) {
            form.edit(form.state.value, title, body)
            form.submit(form.state.value)
            val draft = form.state.value
            val errors = draft.status as SupportStatus.FieldErrors
            assertEquals(title != subject, errors.subject)
            assertEquals(body != message, errors.message)
            assertEquals(title, draft.subject)
            assertEquals(body, draft.message)
        }
        runCurrent()
        assertTrue(calls.isEmpty())
        form.edit(form.state.value, " ${symbol.repeat(120)} ", " ${symbol.repeat(2000)} ")
        form.submit(form.state.value)
        runCurrent()
        assertEquals(symbol.repeat(120), calls.single().second.subject)
        assertEquals(symbol.repeat(2000), calls.single().second.message)
    }

    @Test
    fun sendingPublicationCannotReenterOrReplaceReservedAttempt() = runTest {
        val reply = CompletableDeferred<SupportSubmitResult>()
        val form = form { reply.await() }
        val original = form.fill()
        var reentered = false
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            form.state.collect {
                if (it.status == SupportStatus.Sending && !reentered) {
                    reentered = true
                    form.submit(original)
                    form.submit(it)
                    form.edit(it, "replacement", "replacement")
                    form.discard(it)
                }
            }
        }
        form.submit(original)
        assertTrue(reentered)
        assertSame(SupportStatus.Sending, form.state.value.status)
        assertRaw(form.state.value)
        runCurrent()
        val (owner, dto) = calls.single()
        assertEquals(first, owner)
        assertEquals("Help", dto.subject)
        assertEquals("Example\ntext", dto.message)
        reply.complete(success)
        runCurrent()
        assertFalse(form.state.value.dirty)
        assertEquals(receipt, (form.state.value.status as SupportStatus.Submitted).receipt)
        form.submit(original)
        form.discard(original)
        runCurrent()
        assertEquals(1, calls.size)
        assertTrue(form.state.value.status is SupportStatus.Submitted)
    }

    @Test
    fun rejectedDraftSurvivesAndNeedsAnExplicitCorrection() = runTest {
        for ((result, status) in listOf(
            SupportSubmitResult.Invalid to SupportStatus.Invalid,
            SupportSubmitResult.Denied to SupportStatus.Denied,
        )) {
            val form = form { result }
            form.submit(form.fill())
            runCurrent()
            assertRaw(form.state.value)
            assertSame(status, form.state.value.status)
            form.submit(form.state.value)
            form.edit(form.state.value, "Changed", message)
            assertSame(SupportStatus.Editing, form.state.value.status)
            runCurrent()
        }
        assertEquals(2, calls.size)
    }

    @Test
    fun unknownMismatchedAndCancelledRepliesNeverUnlockResend() = runTest {
        val replies = listOf<suspend () -> SupportSubmitResult>(
            { SupportSubmitResult.Unknown },
            { success.copy(owner = next) },
            { SupportSubmitResult.Stale },
            { throw CancellationException() },
            { error("synthetic transport loss") },
        )
        for (reply in replies) {
            val form = form(reply = reply)
            val original = form.fill()
            form.submit(original)
            runCurrent()
            val locked = form.state.value
            assertSame(SupportStatus.Unknown, locked.status)
            form.discard(original)
            form.discard(locked)
            form.edit(locked, "different", "different")
            form.submit(locked)
            runCurrent()
            assertSame(locked, form.state.value)
            assertRaw(locked)
        }
        assertEquals(replies.size, calls.size)
    }

    @Test
    fun discardNeedsSameSnapshotEvenWhenTextMatchesAgain() = runTest {
        val form = form()
        val old = form.fill()
        form.edit(old, "other", message)
        val newer = form.fill()
        form.discard(old)
        form.submit(old)
        form.edit(old, "stale", "stale")
        assertSame(newer, form.state.value)
        form.discard(newer)
        assertFalse(form.state.value.dirty)
        runCurrent()
        assertTrue(calls.isEmpty())
    }

    @Test
    fun ownerChangeBeforeCollectorRejectsOldCallbacksAndQueuedSend() = runTest {
        val form = form()
        val original = form.fill()
        form.submit(original)
        sessions.value = active.copy(key = next)
        form.submit(original)
        form.edit(original, subject, message)
        form.discard(original)
        assertEquals(next, form.state.value.owner)
        assertFalse(form.state.value.dirty)
        runCurrent()
        assertTrue(calls.isEmpty())
    }

    @Test
    fun switchCancelsInFlightAndNonCooperativeReturnCannotClearNewDraft() = runTest {
        val late = CompletableDeferred<Unit>()
        var cancelled = false
        val form = form {
            try {
                awaitCancellation()
            } catch (_: CancellationException) {
                cancelled = true
                withContext(NonCancellable) { late.await() }
                success
            }
        }
        form.submit(form.fill())
        runCurrent()
        sessions.value = active.copy(key = SessionKey("beta", 3), uid = "beta")
        runCurrent()
        assertTrue(cancelled)
        assertFalse(form.state.value.dirty)
        val newer = form.fill()
        late.complete(Unit)
        runCurrent()
        assertSame(newer, form.state.value)
        assertRaw(newer)
    }

    @Test
    fun completionChecksNewGenerationBeforeObserverRuns() = runTest {
        val form = form {
            sessions.value = active.copy(key = next)
            success
        }
        val observed = mutableListOf<SupportStatus>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            form.state.collect { observed.add(it.status) }
        }
        form.submit(form.fill())
        runCurrent()
        assertEquals(next, form.state.value.owner)
        assertFalse(observed.any { it is SupportStatus.Submitted })
    }

    @Test
    fun invalidRoleUidOrSignOutClearsPrivateState() = runTest {
        val form = form()
        form.submit(form.fill())
        runCurrent()
        for (session in listOf(active.copy(role = BackendRole.BROKER), active.copy(uid = "other"), SessionState.SignedOut)) {
            sessions.value = session
            runCurrent()
            form.submit(form.fill())
            assertSame(SupportStatus.Unavailable, form.state.value.status)
            assertFalse(form.state.value.dirty)
        }
        assertEquals(1, calls.size)
    }

    @Test
    fun cancellationBeforeDispatchIsNotSentButAfterDispatchIsUnknown() = runTest {
        for (started in listOf(false, true)) {
            val job = Job()
            val form = form(CoroutineScope(backgroundScope.coroutineContext + job)) { awaitCancellation() }
            form.submit(form.fill())
            if (started) runCurrent()
            job.cancel()
            runCurrent()
            assertSame(if (started) SupportStatus.Unknown else SupportStatus.NotSent, form.state.value.status)
            assertRaw(form.state.value)
        }
        assertEquals(1, calls.size)
    }
}
