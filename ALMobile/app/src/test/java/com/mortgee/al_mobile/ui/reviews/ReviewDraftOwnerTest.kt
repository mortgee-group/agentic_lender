package com.mortgee.al_mobile.ui.reviews

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ReviewFeedbackReceipt
import com.mortgee.al_mobile.data.network.ReviewFeedbackRequest
import com.mortgee.al_mobile.data.repository.ReviewSubmissionOutcome
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReviewDraftOwnerTest {
    private val key = SessionKey("fixture", 1)
    private val next = key.copy(generation = 2)
    private fun auth(owner: SessionKey, role: BackendRole = BackendRole.BORROWER) =
        SessionState.Authenticated(owner, owner.uid, "fixture@example.invalid", role)
    private val sessions = MutableStateFlow<SessionState>(auth(key))
    private val requests = mutableListOf<ReviewFeedbackRequest>()
    private fun confirmed(owner: SessionKey, rating: Int = 5) = ReviewSubmissionOutcome.Confirmed(
        owner, ReviewFeedbackReceipt("review_1", rating, "2026-12-19T10:00:00Z"),
    )
    private fun fill(owner: ReviewDraftOwner, session: SessionKey = key) {
        owner.selectRating(session, 5)
        owner.setComment(session, "  Great  ")
    }

    @Test fun validatesRawDraftAndClearsOnlyConfirmedMatchingReceipt() = runTest {
        val owner = ReviewDraftOwner(sessions, backgroundScope) { k, request ->
            requests += request
            confirmed(k)
        }
        owner.selectRating(key, 0)
        owner.setComment(key, "  Great  ")
        owner.submit(key)
        assertEquals(ReviewDraftStatus.Invalid, owner.state.value.status)
        assertEquals("  Great  ", owner.state.value.comment)
        assertTrue(requests.isEmpty())
        fill(owner)
        owner.submit(key)
        runCurrent()
        assertEquals(listOf(ReviewFeedbackRequest(5, "Great")), requests)
        assertEquals(ReviewDraft(owner = key, status = ReviewDraftStatus.Confirmed), owner.state.value)
        owner.submit(key)
        assertEquals(1, requests.size)
    }

    @Test fun duplicateTapAndReentrantObserverCannotSubmitTwice() = runTest {
        val wait = CompletableDeferred<ReviewSubmissionOutcome>()
        val owner = ReviewDraftOwner(sessions, backgroundScope) { _, request ->
            requests += request
            wait.await()
        }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler), start = CoroutineStart.UNDISPATCHED) {
            owner.state.collect {
                if (it.status == ReviewDraftStatus.Sending) {
                    owner.submit(key)
                    owner.setComment(key, "should not change")
                }
            }
        }
        fill(owner)
        owner.submit(key)
        owner.submit(key)
        runCurrent()
        assertEquals(1, requests.size)
        assertEquals("  Great  ", owner.state.value.comment)
        wait.complete(confirmed(key))
        runCurrent()
        assertEquals(ReviewDraftStatus.Confirmed, owner.state.value.status)
    }

    @Test fun unknownAndMismatchedReceiptRetainDraftAndBlockAnotherSubmit() = runTest {
        for (result in listOf(ReviewSubmissionOutcome.Unconfirmed, confirmed(next), confirmed(key, 4))) {
            var calls = 0
            val owner = ReviewDraftOwner(sessions, backgroundScope) { _, _ ->
                calls++
                result
            }
            fill(owner)
            owner.submit(key)
            runCurrent()
            assertEquals(ReviewDraftStatus.Unconfirmed, owner.state.value.status)
            assertEquals("  Great  ", owner.state.value.comment)
            assertEquals(5, owner.state.value.rating)
            owner.setComment(key, "different")
            owner.submit(key)
            runCurrent()
            assertEquals(1, calls)
            assertEquals("  Great  ", owner.state.value.comment)
        }
    }

    @Test fun invalidDeniedAndNotSentPreserveRawDraft() = runTest {
        val pairs = listOf(ReviewSubmissionOutcome.Invalid to ReviewDraftStatus.Invalid,
            ReviewSubmissionOutcome.Denied to ReviewDraftStatus.Denied,
            ReviewSubmissionOutcome.NotSent to ReviewDraftStatus.NotSent)
        for ((result, status) in pairs) {
            val owner = ReviewDraftOwner(sessions, backgroundScope) { _, _ -> result }
            fill(owner)
            owner.submit(key)
            runCurrent()
            assertEquals(ReviewDraft(key, 5, "  Great  ", status), owner.state.value)
        }
    }

    @Test fun sameUidNewGenerationAndStaleCallbacksDoNotLeakOrAttachOldDraft() = runTest {
        val wait = CompletableDeferred<ReviewSubmissionOutcome>()
        val owner = ReviewDraftOwner(sessions, backgroundScope) { _, request ->
            requests += request
            wait.await()
        }
        fill(owner)
        owner.submit(key)
        runCurrent()
        assertEquals(1, requests.size)
        sessions.value = auth(next)
        assertFalse(owner.owns(key))
        owner.setComment(key, "stale")
        owner.submit(key)
        runCurrent()
        wait.complete(confirmed(key))
        runCurrent()
        assertEquals(ReviewDraft(owner = next), owner.state.value)
        assertEquals(1, requests.size)
    }

    @Test fun sessionSwitchDuringSendingPublicationPreventsDispatch() = runTest {
        val owner = ReviewDraftOwner(sessions, backgroundScope) { _, request ->
            requests += request
            confirmed(key)
        }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler), start = CoroutineStart.UNDISPATCHED) {
            owner.state.collect { if (it.status == ReviewDraftStatus.Sending) sessions.value = auth(next) }
        }
        fill(owner)
        owner.submit(key)
        runCurrent()
        assertTrue(requests.isEmpty())
        assertEquals(ReviewDraft(owner = next), owner.state.value)
    }

    @Test fun staffAndCancelledSubmissionCannotConfirmOrReplay() = runTest {
        val owner = ReviewDraftOwner(sessions, backgroundScope) { _, request ->
            requests += request
            throw CancellationException("fixture")
        }
        sessions.value = auth(key, BackendRole.UNDERWRITER)
        fill(owner)
        owner.submit(key)
        runCurrent()
        assertEquals(ReviewDraft(), owner.state.value)
        assertTrue(requests.isEmpty())
        sessions.value = auth(next)
        fill(owner, next)
        owner.submit(next)
        runCurrent()
        assertEquals(ReviewDraftStatus.Unconfirmed, owner.state.value.status)
        owner.submit(next)
        runCurrent()
        assertEquals(1, requests.size)
    }

    @Test fun discardMatchesExactUnsentSnapshotAndNeverUnlocksPending() = runTest {
        val wait = CompletableDeferred<ReviewSubmissionOutcome>()
        val owner = ReviewDraftOwner(sessions, backgroundScope) { _, _ -> wait.await() }
        fill(owner)
        val old = owner.state.value
        owner.setComment(key, "new edit")
        assertFalse(owner.discard(key, old))
        assertEquals("new edit", owner.state.value.comment)
        assertTrue(owner.discard(key, owner.state.value))
        assertEquals(ReviewDraft(owner = key), owner.state.value)
        fill(owner)
        owner.submit(key)
        runCurrent()
        assertFalse(owner.discard(key, owner.state.value))
        wait.complete(ReviewSubmissionOutcome.Unconfirmed)
        runCurrent()
        assertFalse(owner.discard(key, owner.state.value))
        assertEquals("  Great  ", owner.state.value.comment)
        assertEquals(ReviewDraftStatus.Unconfirmed, owner.state.value.status)
    }
}
