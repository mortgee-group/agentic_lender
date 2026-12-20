package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.PrivateTokenException
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.network.SupportFeedbackApi
import com.mortgee.al_mobile.data.network.SupportRequestCreateDto
import com.mortgee.al_mobile.data.network.SupportRequestOutcome
import com.mortgee.al_mobile.data.network.SupportRequestReceiptDto
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.HttpException
import retrofit2.Response

sealed interface SupportSubmitResult {
    data class Submitted(val owner: SessionKey, val receipt: SupportRequestReceiptDto) : SupportSubmitResult
    data object Stale : SupportSubmitResult
    data object Invalid : SupportSubmitResult
    data object Denied : SupportSubmitResult
    data object Unknown : SupportSubmitResult
}

class SupportFeedbackRepository internal constructor(
    private val api: SupportFeedbackApi,
    private val seam: PrivateTokenSeam,
    private val sessions: StateFlow<SessionState>,
) {
    constructor(api: SupportFeedbackApi, seam: PrivateTokenSeam, owner: SessionOwner) :
        this(api, seam, owner.sessionState)

    private fun isCurrent(key: SessionKey): Boolean {
        val session = sessions.value as? SessionState.Authenticated ?: return false
        return session.role == BackendRole.BORROWER && session.key == key &&
            key.uid.isNotBlank() && session.uid == key.uid && key.generation > 0
    }

    /** Caller retains the draft and checks the attempt and session again before publication. */
    suspend fun submit(key: SessionKey, request: SupportRequestCreateDto): SupportSubmitResult {
        currentCoroutineContext().ensureActive()
        if (!isCurrent(key)) return SupportSubmitResult.Stale
        val attempt = try {
            seam.executePrivate(key, isMutation = true) { token ->
                currentCoroutineContext().ensureActive()
                if (!isCurrent(key)) return@executePrivate SupportSubmitResult.Stale
                if (token.isBlank()) return@executePrivate SupportSubmitResult.Denied
                val response = api.submit("Bearer $token", request)
                currentCoroutineContext().ensureActive()
                if (!isCurrent(key)) return@executePrivate SupportSubmitResult.Stale
                when (response.code) {
                    // The seam handles mutation invalidation. Do not retain the HTTP payload.
                    401 -> throw HttpException(Response.error<Unit>(401, "".toResponseBody()))
                    403 -> SupportSubmitResult.Denied
                    422 -> SupportSubmitResult.Invalid
                    201 -> when (val parsed = response.outcome) {
                        is SupportRequestOutcome.Submitted -> SupportSubmitResult.Submitted(key, parsed.receipt)
                        else -> SupportSubmitResult.Unknown
                    }
                    else -> SupportSubmitResult.Unknown
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
        currentCoroutineContext().ensureActive()
        val failure = attempt.exceptionOrNull()
        if (failure is CancellationException) throw failure
        if (failure is PrivateTokenException.TokenFetchFailed && failure.cause is CancellationException) {
            throw failure.cause
        }
        // A current 401 may already have signed this owner out. Never carry it to another account.
        if (failure is HttpException && failure.code() == 401 && sessions.value == SessionState.SignedOut) {
            return SupportSubmitResult.Denied
        }
        if (!isCurrent(key)) return SupportSubmitResult.Stale
        return when (failure) {
            null -> attempt.getOrThrow()
            is PrivateTokenException.NoActiveSession, is PrivateTokenException.StaleSession -> SupportSubmitResult.Stale
            is HttpException -> if (failure.code() in listOf(401, 403)) SupportSubmitResult.Denied else SupportSubmitResult.Unknown
            else -> SupportSubmitResult.Unknown
        }
    }
}
