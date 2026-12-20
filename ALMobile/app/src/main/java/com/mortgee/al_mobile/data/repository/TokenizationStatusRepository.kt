package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.PrivateTokenException
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.network.TokenizationStatusApi
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import retrofit2.HttpException

internal data class TokenizationReadScope(val session: SessionKey, val applicationId: String)

internal enum class MortgageNoteStatus {
    PENDING,
    COMPLETED_STORED, // ALCore record, not independent proof of on-chain verification.
    NOT_RETURNED, // HTTP 404 within a known owned selection, not proof that no token exists.
    DENIED,
    UNAVAILABLE,
}

internal sealed interface TokenizationReadOutcome {
    data class Current(val scope: TokenizationReadScope, val status: MortgageNoteStatus) : TokenizationReadOutcome
    data object Stale : TokenizationReadOutcome
}

/** Read one known application selected from the current borrower's authorized history.
 * Caller owns the current application + attempt guard, and must recheck it at publication.
 * This boundary never initiates tokenization, verifies a chain, polls, or retries. */
internal class TokenizationStatusRepository(
    private val api: TokenizationStatusApi,
    private val seam: PrivateTokenSeam,
    private val sessionOwner: SessionOwner,
) {
    private fun isCurrentBorrower(scope: TokenizationReadScope): Boolean {
        val auth = sessionOwner.sessionState.value as? SessionState.Authenticated ?: return false
        return auth.role == BackendRole.BORROWER && auth.key == scope.session &&
            auth.uid == scope.session.uid && auth.uid.isNotBlank() && scope.session.generation > 0
    }

    suspend fun read(
        scope: TokenizationReadScope?,
        isCurrentAuthorizedSelection: (TokenizationReadScope) -> Boolean,
    ): TokenizationReadOutcome {
        currentCoroutineContext().ensureActive()
        if (scope == null || scope.applicationId.isBlank() || !isCurrentBorrower(scope) ||
            !isCurrentAuthorizedSelection(scope)) return TokenizationReadOutcome.Stale
        fun current() = isCurrentBorrower(scope) && isCurrentAuthorizedSelection(scope)
        fun result(status: MortgageNoteStatus) = TokenizationReadOutcome.Current(scope, status)

        var dispatched = false
        val attempt = try {
            seam.executePrivate(scope.session, isMutation = false) { token ->
                currentCoroutineContext().ensureActive()
                if (!current()) return@executePrivate TokenizationReadOutcome.Stale
                if (token.isBlank() || dispatched) return@executePrivate result(MortgageNoteStatus.UNAVAILABLE)
                dispatched = true
                // Return HTTP denial as a typed result, not a thrown 401: this optional
                // note lookup has a strict single-read budget, even on authorization failure.
                val status = try {
                    val response = api.get("Bearer $token", scope.applicationId)
                    if (!response.isSuccessful) response.errorBody()?.close()
                    when (response.code()) {
                        200 -> {
                            val body = response.body()
                            if (body?.applicationId != scope.applicationId) MortgageNoteStatus.UNAVAILABLE
                            else when (body.status) {
                                "PENDING" -> MortgageNoteStatus.PENDING
                                "COMPLETED" -> MortgageNoteStatus.COMPLETED_STORED
                                else -> MortgageNoteStatus.UNAVAILABLE
                            }
                        }
                        404 -> MortgageNoteStatus.NOT_RETURNED
                        401, 403 -> MortgageNoteStatus.DENIED
                        else -> MortgageNoteStatus.UNAVAILABLE
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (failure is HttpException && failure.code() in listOf(401, 403)) MortgageNoteStatus.DENIED
                    else MortgageNoteStatus.UNAVAILABLE
                }
                currentCoroutineContext().ensureActive()
                if (current()) result(status) else TokenizationReadOutcome.Stale
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
        currentCoroutineContext().ensureActive()
        return attempt.fold(
            onSuccess = { outcome -> if (current()) outcome else TokenizationReadOutcome.Stale },
            onFailure = { failure ->
                if (failure is CancellationException) throw failure
                if (failure is PrivateTokenException.TokenFetchFailed) {
                    (failure.cause as? CancellationException)?.let { throw it }
                }
                when {
                    failure is PrivateTokenException.StaleSession ||
                        failure is PrivateTokenException.NoActiveSession || !current() -> TokenizationReadOutcome.Stale
                    failure is HttpException && failure.code() in listOf(401, 403) -> result(MortgageNoteStatus.DENIED)
                    else -> result(MortgageNoteStatus.UNAVAILABLE)
                }
            },
        )
    }
}
