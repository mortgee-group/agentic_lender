package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.network.ConversationSendApi
import com.mortgee.al_mobile.data.network.ConversationSendResult
import com.mortgee.al_mobile.data.network.PrivateTokenException
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.session.SessionKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.HttpException
import retrofit2.Response

sealed interface ConversationSendOutcome {
    data class Confirmed(
        val conversationId: String,
        val messageId: String,
        val senderId: String,
    ) : ConversationSendOutcome

    object NoActiveSession : ConversationSendOutcome
    object StaleSession : ConversationSendOutcome
    object TokenUnavailable : ConversationSendOutcome
    data class Denied(val code: Int) : ConversationSendOutcome
    data class Rejected(val code: Int) : ConversationSendOutcome

    /** Delivery is unknown. Keep the draft and refresh history before considering another send. */
    object Unconfirmed : ConversationSendOutcome
}

class ConversationSendRepository(
    private val api: ConversationSendApi,
    private val seam: PrivateTokenSeam,
) {
    /** The caller owns the draft. Cancellation after dispatch also leaves delivery unknown. */
    suspend fun send(key: SessionKey?, conversationId: String, message: String): ConversationSendOutcome {
        currentCoroutineContext().ensureActive()
        // A null seam key would silently select the latest session.
        if (key == null) return ConversationSendOutcome.NoActiveSession
        var dispatched = false
        val attempt: Result<ConversationSendOutcome> = try {
            seam.executePrivate(key, isMutation = true) { token ->
                if (token.isBlank()) return@executePrivate ConversationSendOutcome.TokenUnavailable
                val bearer = "Bearer $token"
                currentCoroutineContext().ensureActive()
                // The API cannot reliably distinguish local validation from a lost response.
                dispatched = true
                when (val result = api.send(bearer, conversationId, message)) {
                    is ConversationSendResult.Created -> {
                        val receipt = result.metadata
                        if (receipt.conversationId.isBlank() || receipt.conversationId != conversationId ||
                            receipt.senderId.isBlank() || receipt.senderId != key.uid || receipt.messageId.isBlank()
                        ) {
                            ConversationSendOutcome.Unconfirmed
                        } else {
                            ConversationSendOutcome.Confirmed(receipt.conversationId, receipt.messageId, receipt.senderId)
                        }
                    }
                    is ConversationSendResult.Http -> when (result.code) {
                        401 -> throw HttpException(Response.error<Unit>(401, "".toResponseBody()))
                        403 -> ConversationSendOutcome.Denied(result.code)
                        400, 404, 409, 422 -> ConversationSendOutcome.Rejected(result.code)
                        else -> ConversationSendOutcome.Unconfirmed
                    }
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
                dispatched && failure is HttpException && failure.code() == 401 -> ConversationSendOutcome.Denied(401)
                dispatched -> ConversationSendOutcome.Unconfirmed
                failure is PrivateTokenException.StaleSession -> ConversationSendOutcome.StaleSession
                failure is PrivateTokenException.NoActiveSession -> ConversationSendOutcome.NoActiveSession
                else -> ConversationSendOutcome.TokenUnavailable
            }
        }
    }
}
