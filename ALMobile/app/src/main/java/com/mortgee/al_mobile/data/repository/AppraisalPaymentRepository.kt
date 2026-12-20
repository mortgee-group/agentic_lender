package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.AppraisalPaymentApi
import com.mortgee.al_mobile.data.network.AppraisalPaymentOperation
import com.mortgee.al_mobile.data.network.AppraisalPaymentOutcome
import com.mortgee.al_mobile.data.network.AppraisalPaymentSnapshot
import com.mortgee.al_mobile.data.network.PrivateTokenException
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.network.SandboxCheckoutDetails
import com.mortgee.al_mobile.data.network.appraisalApplicationIdPattern
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.HttpException
import retrofit2.Response

internal data class AppraisalRequestScope(val session: SessionKey, val applicationId: String)

internal sealed interface AppraisalRepositoryOutcome {
    /** Consume checkout only within the still-current initiate attempt; never publish it as UI state. */
    data class Accepted(
        val scope: AppraisalRequestScope,
        val operation: AppraisalPaymentOperation,
        val snapshot: AppraisalPaymentSnapshot,
        val checkout: SandboxCheckoutDetails?,
    ) : AppraisalRepositoryOutcome
    data class Http(val code: Int) : AppraisalRepositoryOutcome
    data object Stale : AppraisalRepositoryOutcome
    data object InvalidApplication : AppraisalRepositoryOutcome
    data object NotSent : AppraisalRepositoryOutcome
    data object Unconfirmed : AppraisalRepositoryOutcome
}

/** Caller owns the trusted current application selection and attempt reservation. The
 * guard must be false after supersession, account/application change, or route disposal.
 * Caller must recheck the same guard at publication/checkout consumption. This adapter
 * does not schedule verification, deduplicate explicit calls, or promote provider results. */
internal class AppraisalPaymentRepository(
    private val api: AppraisalPaymentApi,
    private val seam: PrivateTokenSeam,
    private val sessionOwner: SessionOwner,
) {
    private fun isCurrentBorrower(scope: AppraisalRequestScope): Boolean {
        val state = sessionOwner.sessionState.value as? SessionState.Authenticated ?: return false
        return state.key == scope.session && state.uid == scope.session.uid && state.role == BackendRole.BORROWER
    }

    suspend fun execute(
        scope: AppraisalRequestScope?,
        operation: AppraisalPaymentOperation,
        isCurrentAttempt: (AppraisalRequestScope) -> Boolean,
    ): AppraisalRepositoryOutcome {
        currentCoroutineContext().ensureActive()
        if (scope == null || !isCurrentBorrower(scope) || !isCurrentAttempt(scope))
            return AppraisalRepositoryOutcome.Stale
        if (!appraisalApplicationIdPattern.matches(scope.applicationId))
            return AppraisalRepositoryOutcome.InvalidApplication

        val mutation = operation != AppraisalPaymentOperation.STATUS
        fun current() = isCurrentBorrower(scope) && isCurrentAttempt(scope)
        var dispatched = false
        val attempt = try {
            seam.executePrivate(scope.session, isMutation = mutation) { token ->
                currentCoroutineContext().ensureActive()
                if (!current()) return@executePrivate AppraisalRepositoryOutcome.Stale
                if (token.isBlank()) return@executePrivate AppraisalRepositoryOutcome.NotSent
                // Even if a seam implementation changes, never dispatch this POST twice.
                if (mutation && dispatched) return@executePrivate AppraisalRepositoryOutcome.Unconfirmed
                dispatched = true
                val result = api.execute("Bearer $token", scope.applicationId, operation)
                currentCoroutineContext().ensureActive()
                if (!current()) return@executePrivate AppraisalRepositoryOutcome.Stale
                when (result) {
                    is AppraisalPaymentOutcome.Accepted -> {
                        if (result.snapshot.applicationId != scope.applicationId ||
                            (result.checkout != null && (operation != AppraisalPaymentOperation.INITIATE ||
                                result.snapshot.status != "PENDING"))) AppraisalRepositoryOutcome.Unconfirmed
                        else AppraisalRepositoryOutcome.Accepted(scope, operation, result.snapshot, result.checkout)
                    }
                    is AppraisalPaymentOutcome.Http -> {
                        if (result.code == 401) throw HttpException(Response.error<Unit>(401, "".toResponseBody()))
                        AppraisalRepositoryOutcome.Http(result.code)
                    }
                    AppraisalPaymentOutcome.Unconfirmed -> AppraisalRepositoryOutcome.Unconfirmed
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
        currentCoroutineContext().ensureActive()
        return attempt.fold(
            onSuccess = { outcome -> if (current()) outcome else AppraisalRepositoryOutcome.Stale },
            onFailure = { failure ->
                if (failure is CancellationException) throw failure
                if (failure is PrivateTokenException.TokenFetchFailed) {
                    (failure.cause as? CancellationException)?.let { throw it }
                }
                when {
                    failure is PrivateTokenException.StaleSession ||
                        failure is PrivateTokenException.NoActiveSession -> AppraisalRepositoryOutcome.Stale
                    dispatched && failure is HttpException && failure.code() == 401 -> {
                        // A terminal 401 can invalidate this session. Never return it to a new login.
                        if (sessionOwner.currentKey != null && !current()) AppraisalRepositoryOutcome.Stale
                        else if (!isCurrentAttempt(scope)) AppraisalRepositoryOutcome.Stale
                        else AppraisalRepositoryOutcome.Http(401)
                    }
                    !current() -> AppraisalRepositoryOutcome.Stale
                    dispatched -> AppraisalRepositoryOutcome.Unconfirmed
                    else -> AppraisalRepositoryOutcome.NotSent
                }
            },
        )
    }
}
