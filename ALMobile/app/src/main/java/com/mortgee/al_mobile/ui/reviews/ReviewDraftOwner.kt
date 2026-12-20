package com.mortgee.al_mobile.ui.reviews

import androidx.annotation.MainThread
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ReviewFeedbackRequest
import com.mortgee.al_mobile.data.repository.ReviewSubmissionOutcome
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal enum class ReviewDraftStatus { Idle, Invalid, Sending, NotSent, Denied, Confirmed, Unconfirmed }

internal data class ReviewDraft(
    val owner: SessionKey? = null,
    val rating: Int? = null,
    val comment: String = "",
    val status: ReviewDraftStatus = ReviewDraftStatus.Idle,
) {
    override fun toString() = "ReviewDraft(status=$status)"
}

/**
 * Main-thread-only owner of one borrower review draft, scoped above the future review route.
 * Reset on trusted session change; no persistence or recovery across process death.
 * Unconfirmed locks submission for this owner: the backend cannot reconcile lost receipts.
 */
internal class ReviewDraftOwner(
    private val sessions: StateFlow<SessionState>,
    private val scope: CoroutineScope,
    private val submitReview: suspend (SessionKey, ReviewFeedbackRequest) -> ReviewSubmissionOutcome,
) {
    private val _state = MutableStateFlow(ReviewDraft(owner = currentBorrower()))
    val state: StateFlow<ReviewDraft> = _state.asStateFlow()

    private class Attempt(val owner: SessionKey, val draft: ReviewDraft, val job: Job)
    private var inFlight: Attempt? = null

    init {
        scope.launch { sessions.collect { syncSession() } }
    }

    /** Route checks live ownership before displaying a snapshot or invoking a callback. */
    @MainThread
    fun owns(expected: SessionKey, snapshot: ReviewDraft = state.value): Boolean =
        expected == currentBorrower() && snapshot.owner == expected

    @MainThread
    fun selectRating(expected: SessionKey, rating: Int) {
        syncSession()
        val draft = state.value
        if (!canEdit(expected, draft) || rating !in 1..5 || draft.rating == rating) return
        _state.value = draft.copy(rating = rating, status = ReviewDraftStatus.Idle)
    }

    @MainThread
    fun setComment(expected: SessionKey, raw: String) {
        syncSession()
        val draft = state.value
        if (!canEdit(expected, draft) || draft.comment == raw) return
        _state.value = draft.copy(comment = raw, status = ReviewDraftStatus.Idle)
    }

    /** Discard only a current, definitely unsent draft; never unlock an uncertain submission. */
    @MainThread
    fun discard(expected: SessionKey, snapshot: ReviewDraft): Boolean {
        syncSession()
        val current = state.value
        if (!canEdit(expected, current) || current != snapshot) return false
        _state.value = ReviewDraft(owner = expected)
        return true
    }

    @MainThread
    fun submit(expected: SessionKey) {
        syncSession()
        val draft = state.value
        if (!canEdit(expected, draft) || !scope.isActive || draft.status == ReviewDraftStatus.Confirmed) return
        val request = draft.rating?.let { ReviewFeedbackRequest.fromDraft(it, draft.comment) }
        if (request == null) {
            _state.value = draft.copy(status = ReviewDraftStatus.Invalid)
            return
        }

        lateinit var attempt: Attempt
        val job = scope.launch(start = CoroutineStart.LAZY) {
            if (!isActiveAttempt(attempt)) return@launch
            try {
                val outcome = submitReview(expected, request)
                finish(attempt, if (isActive) outcome else ReviewSubmissionOutcome.Unconfirmed)
            } catch (cancelled: CancellationException) {
                finish(attempt, ReviewSubmissionOutcome.Unconfirmed)
                throw cancelled
            } catch (_: Exception) {
                finish(attempt, ReviewSubmissionOutcome.Unconfirmed)
            }
        }
        attempt = Attempt(expected, draft, job)
        // Reserve before Publishing Sending. Synchronous observers cannot submit again.
        inFlight = attempt
        _state.value = draft.copy(status = ReviewDraftStatus.Sending)
        if (isActiveAttempt(attempt)) {
            job.start()
        } else {
            if (inFlight === attempt) inFlight = null
            job.cancel()
            syncSession()
        }
    }

    private fun canEdit(expected: SessionKey, draft: ReviewDraft): Boolean =
        owns(expected, draft) && inFlight == null &&
            draft.status !in setOf(ReviewDraftStatus.Sending, ReviewDraftStatus.Unconfirmed)

    private fun isActiveAttempt(attempt: Attempt): Boolean =
        inFlight === attempt && owns(attempt.owner) && state.value.status == ReviewDraftStatus.Sending

    private fun finish(attempt: Attempt, outcome: ReviewSubmissionOutcome) {
        if (!isActiveAttempt(attempt)) {
            syncSession()
            return
        }
        val draft = state.value
        val status = when (outcome) {
            ReviewSubmissionOutcome.Stale -> ReviewDraftStatus.Unconfirmed
            ReviewSubmissionOutcome.NotSent -> ReviewDraftStatus.NotSent
            ReviewSubmissionOutcome.Invalid -> ReviewDraftStatus.Invalid
            ReviewSubmissionOutcome.Denied -> ReviewDraftStatus.Denied
            ReviewSubmissionOutcome.Unconfirmed -> ReviewDraftStatus.Unconfirmed
            is ReviewSubmissionOutcome.Confirmed -> if (outcome.owner == attempt.owner &&
                outcome.receipt.rating == attempt.draft.rating && outcome.receipt.reviewId.isNotBlank() &&
                outcome.receipt.createdAt.isNotBlank()
            ) ReviewDraftStatus.Confirmed else ReviewDraftStatus.Unconfirmed
        }
        inFlight = null
        // No subsequent state writes after the atomic snapshot publication.
        _state.value = if (status == ReviewDraftStatus.Confirmed &&
            draft.rating == attempt.draft.rating && draft.comment == attempt.draft.comment
        ) ReviewDraft(owner = attempt.owner, status = status) else draft.copy(status = status)
    }

    private fun currentBorrower(): SessionKey? {
        val auth = sessions.value as? SessionState.Authenticated ?: return null
        return auth.key.takeIf {
            auth.role == BackendRole.BORROWER && auth.uid == it.uid && it.uid.isNotBlank() && it.generation > 0
        }
    }

    private fun syncSession() {
        val current = currentBorrower()
        if (_state.value.owner == current) return
        val old = inFlight
        inFlight = null
        // Publish fresh owner before cancelling the obsolete job; no old data leaks.
        _state.value = ReviewDraft(owner = current)
        old?.job?.cancel()
    }
}
