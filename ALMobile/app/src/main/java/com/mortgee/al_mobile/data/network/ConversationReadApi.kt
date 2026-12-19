package com.mortgee.al_mobile.data.network

import com.squareup.moshi.JsonClass
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Path
import retrofit2.http.Query

@JsonClass(generateAdapter = false)
data class ConversationMetadataDto(
    val conversationId: String,
    val applicationId: String,
    val conversationType: String,
    val participantIds: List<String>,
    val createdAt: String,
    val updatedAt: String,
    val lastMessage: String? = null,
    val lastMessageSenderId: String? = null,
    val lastMessageAt: String? = null,
)

@JsonClass(generateAdapter = false)
data class ConversationMessageDto(
    val messageId: String,
    val conversationId: String,
    val senderId: String,
    val message: String,
    val createdAt: String,
)

@JsonClass(generateAdapter = false)
data class ConversationMessagePageDto(
    val conversationId: String,
    val messages: List<ConversationMessageDto>,
    val nextCursor: String? = null,
)

interface ConversationReadApi {
    @GET("conversations/{conversation_id}")
    suspend fun getConversation(
        @Header("Authorization") bearer: String,
        @Path("conversation_id") conversationId: String,
    ): Response<ConversationMetadataDto>

    @GET("conversations/{conversation_id}/messages")
    suspend fun getMessages(
        @Header("Authorization") bearer: String,
        @Path("conversation_id") conversationId: String,
        @Query("limit") limit: Int? = null,
        @Query("cursor") cursor: String? = null,
    ): Response<ConversationMessagePageDto>
}
