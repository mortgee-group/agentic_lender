package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.network.ApiClient
import com.mortgee.al_mobile.data.network.ConversationMessagePageDto
import com.mortgee.al_mobile.data.network.ConversationMetadataDto
import com.mortgee.al_mobile.data.network.ConversationReadApi
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.session.SessionKey
import java.io.IOException
import retrofit2.HttpException
import retrofit2.Response

class ConversationReadRepository(
    apiClient: ApiClient,
    private val seam: PrivateTokenSeam,
) {
    private val api = apiClient.createService<ConversationReadApi>()

    suspend fun getConversation(
        key: SessionKey,
        conversationId: String,
    ): Result<ConversationMetadataDto> =
        seam.executePrivate(key, isMutation = false) { token ->
            val metadata = api.getConversation("Bearer $token", conversationId).requiredBody()
            if (metadata.conversationId != conversationId) {
                throw IOException("Unexpected conversation in metadata")
            }
            metadata
        }

    suspend fun getMessages(
        key: SessionKey,
        conversationId: String,
        limit: Int? = null,
        cursor: String? = null,
    ): Result<ConversationMessagePageDto> =
        seam.executePrivate(key, isMutation = false) { token ->
            val page = api.getMessages("Bearer $token", conversationId, limit, cursor).requiredBody()
            if (page.conversationId != conversationId || page.messages.any { it.conversationId != conversationId }) {
                throw IOException("Unexpected conversation in message history")
            }
            page
        }

    private fun <T : Any> Response<T>.requiredBody(): T {
        if (!isSuccessful) throw HttpException(this)
        return body() ?: throw IOException("Missing conversation response body")
    }
}
