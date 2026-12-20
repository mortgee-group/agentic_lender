package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.PrivateTokenException
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.network.ReviewFeedbackApi
import com.mortgee.al_mobile.data.network.ReviewFeedbackOutcome
import com.mortgee.al_mobile.data.network.ReviewFeedbackReceipt
import com.mortgee.al_mobile.data.network.ReviewFeedbackRequest
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.HttpException
import retrofit2.Response

internal sealed interface ReviewSubmissionOutcome {
    data class Confirmed(val owner: SessionKey, val receipt: ReviewFeedbackReceipt) : ReviewSubmissionOutcome
    data object Stale : ReviewSubmissionOutcome
    data object NotSent : ReviewSubmissionOutcome
    data object Invalid : ReviewSubmissionOutcome
    data object Denied : ReviewSubmissionOutcome
    data object Unconfirmed : ReviewSubmissionOutcome
}

/** One submission attempt; caller owns draft, operation lock, and final session recheck
 * at publication. This repository does not deduplicate explicit separate submissions. */
internal class ReviewFeedbackRepository(
    private val api: ReviewFeedbackApi,
    private val seam: PrivateTokenSeam,
    private val sessionOwner: SessionOwner,
) {
    private fun isCurrentBorrower(key: SessionKey): Boolean {
        val state = sessionOwner.sessionState.value as? SessionState.Authenticated ?: return false
        return state.key == key && state.uid == key.uid && state.role == BackendRole.BORROWER
    }

    suspend fun submit(key: SessionKey?, request: ReviewFeedbackRequest): ReviewSubmissionOutcome {
        currentCoroutineContext().ensureActive()
        if (key == null || !isCurrentBorrower(key)) return ReviewSubmissionOutcome.Stale

        var dispatched = false
        val attempt = try {
            seam.executePrivate(key, isMutation = true) { token ->
                currentCoroutineContext().ensureActive()
                if (!isCurrentBorrower(key)) return@executePrivate ReviewSubmissionOutcome.Stale
                if (token.isBlank()) return@executePrivate ReviewSubmissionOutcome.NotSent
                dispatched = true
                val result = api.submit("Bearer $token", request)
                currentCoroutineContext().ensureActive()
                if (!isCurrentBorrower(key)) return@executePrivate ReviewSubmissionOutcome.Stale
                when (result.httpCode) {
                    // The seam handles mutation 401 by invalidating only the captured session.
                    401 -> throw HttpException(Response.error<Unit>(401, "".toResponseBody()))
                    403 -> ReviewSubmissionOutcome.Denied
                    422 -> ReviewSubmissionOutcome.Invalid
                    201 -> {
                        val receipt = (result.outcome as? ReviewFeedbackOutcome.Confirmed)?.receipt
                        // API's strict raw JSON parser owns timestamp and ID validation.
                        if (receipt == null || receipt.rating != request.rating) ReviewSubmissionOutcome.Unconfirmed
                        else ReviewSubmissionOutcome.Confirmed(key, receipt)
                    }
                    else -> ReviewSubmissionOutcome.Unconfirmed
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
        currentCoroutineContext().ensureActive()
        return attempt.fold(
            onSuccess = { outcome ->
                if (isCurrentBorrower(key)) outcome else ReviewSubmissionOutcome.Stale
            },
            onFailure = { failure ->
                if (failure is CancellationException) throw failure
                if (failure is PrivateTokenException.TokenFetchFailed) {
                    (failure.cause as? CancellationException)?.let { throw it }
                }
                when {
                    failure is PrivateTokenException.StaleSession ||
                        failure is PrivateTokenException.NoActiveSession -> ReviewSubmissionOutcome.Stale
                    dispatched && failure is HttpException && failure.code() == 401 -> {
                        // A current 401 invalidates to null. A new login must not see the old outcome.
                        if (sessionOwner.currentKey != null && !isCurrentBorrower(key)) ReviewSubmissionOutcome.Stale
                        else ReviewSubmissionOutcome.Denied
                    }
                    !isCurrentBorrower(key) -> ReviewSubmissionOutcome.Stale
                    dispatched -> ReviewSubmissionOutcome.Unconfirmed
                    else -> ReviewSubmissionOutcome.NotSent
                }
            },
        )
    }
}
