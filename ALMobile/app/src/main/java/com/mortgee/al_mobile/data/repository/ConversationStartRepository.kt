package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.network.ConversationStartApi
import com.mortgee.al_mobile.data.network.ConversationStartRequest
import com.mortgee.al_mobile.data.network.ConversationType
import com.mortgee.al_mobile.data.network.PrivateTokenException
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.session.SessionKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.HttpException
import retrofit2.Response

private val conversationIdPattern = Regex("[A-Za-z0-9_-]+")

sealed interface ConversationStartOutcome {
    data class Confirmed(val conversationId: String) : ConversationStartOutcome

    object NoActiveSession : ConversationStartOutcome
    object StaleSession : ConversationStartOutcome
    object InvalidApplicationId : ConversationStartOutcome
    object TokenUnavailable : ConversationStartOutcome
    data class Denied(val code: Int) : ConversationStartOutcome
    data class Rejected(val code: Int) : ConversationStartOutcome

    /** Refresh the conversation list manually before considering another start. */
    object Unconfirmed : ConversationStartOutcome
}

class ConversationStartRepository(
    private val api: ConversationStartApi,
    private val seam: PrivateTokenSeam,
) {
    /** Use the type from a server-authorized contact. Cancellation after dispatch leaves creation unknown. */
    suspend fun start(
        key: SessionKey?,
        applicationId: String,
        conversationType: ConversationType,
    ): ConversationStartOutcome {
        currentCoroutineContext().ensureActive()
        // A null seam key would silently select the latest session.
        if (key == null) return ConversationStartOutcome.NoActiveSession
        if (applicationId.isBlank()) return ConversationStartOutcome.InvalidApplicationId
        val request = ConversationStartRequest(conversationType)
        var dispatched = false
        val attempt: Result<ConversationStartOutcome> = try {
            seam.executePrivate(key, isMutation = true) { token ->
                if (token.isBlank()) return@executePrivate ConversationStartOutcome.TokenUnavailable
                val bearer = "Bearer $token"
                currentCoroutineContext().ensureActive()
                // The API cannot reliably distinguish local validation from a lost response.
                dispatched = true
                val response = try {
                    api.start(bearer, applicationId, request)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Only a returned HTTP response may trigger session invalidation.
                    return@executePrivate ConversationStartOutcome.Unconfirmed
                }
                response.errorBody()?.close()
                when (val code = response.code()) {
                    200 -> {
                        val body = response.body()
                        if (body != null && body.applicationId == applicationId &&
                            body.conversationType == conversationType &&
                            conversationIdPattern.matches(body.conversationId)
                        ) {
                            ConversationStartOutcome.Confirmed(body.conversationId)
                        } else {
                            ConversationStartOutcome.Unconfirmed
                        }
                    }
                    401 -> throw HttpException(Response.error<Unit>(401, "".toResponseBody()))
                    403 -> ConversationStartOutcome.Denied(code)
                    400, 404, 409, 422 -> ConversationStartOutcome.Rejected(code)
                    else -> ConversationStartOutcome.Unconfirmed
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
        currentCoroutineContext().ensureActive()
        return attempt.getOrElse { failure ->
            if (failure is CancellationException) throw failure
            if (failure is PrivateTokenException.TokenFetchFailed) {
                (failure.cause as? CancellationException)?.let { throw it }
            }
            when {
                dispatched && failure is HttpException && failure.code() == 401 -> ConversationStartOutcome.Denied(401)
                dispatched -> ConversationStartOutcome.Unconfirmed
                failure is PrivateTokenException.StaleSession -> ConversationStartOutcome.StaleSession
                failure is PrivateTokenException.NoActiveSession -> ConversationStartOutcome.NoActiveSession
                else -> ConversationStartOutcome.TokenUnavailable
            }
        }
    }
}
