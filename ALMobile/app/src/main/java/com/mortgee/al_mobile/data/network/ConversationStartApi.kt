package com.mortgee.al_mobile.data.network

import com.squareup.moshi.JsonClass
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okio.BufferedSink
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path

enum class ConversationType {
    BROKER,
    UNDERWRITER,
}

@JsonClass(generateAdapter = false)
data class ConversationStartRequest(
    val conversationType: ConversationType,
)

@JsonClass(generateAdapter = false)
data class ConversationStartResponse(
    val conversationId: String,
    val applicationId: String,
    val conversationType: ConversationType,
    val participantIds: List<String>,
    val createdAt: String,
    val updatedAt: String,
    val lastMessage: String? = null,
    val lastMessageSenderId: String? = null,
    val lastMessageAt: String? = null,
)

fun interface ConversationStartApi {
    suspend fun start(
        bearer: String,
        applicationId: String,
        request: ConversationStartRequest,
    ): Response<ConversationStartResponse>

    companion object {
        /** Supply the trusted ALCore client with origin checks and no replaying interceptors. */
        fun create(retrofit: Retrofit, client: OkHttpClient): ConversationStartApi {
            val dedicated = client.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .addInterceptor { chain ->
                    val request = chain.request()
                    val body = checkNotNull(request.body)
                    // Retry-After: 0 can trigger a follow-up even with connection retries off.
                    val oneShot = object : RequestBody() {
                        override fun contentType() = body.contentType()
                        override fun contentLength() = body.contentLength()
                        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
                        override fun isOneShot() = true
                    }
                    chain.proceed(request.newBuilder().post(oneShot).build())
                }
                .build()

            val service = retrofit.newBuilder()
                .client(dedicated)
                .build()
                .create(ConversationStartService::class.java)
            return ConversationStartApi(service::start)
        }
    }
}

private interface ConversationStartService {
    @POST("applications/{application_id}/conversations")
    suspend fun start(
        @Header("Authorization") bearer: String,
        @Path("application_id") applicationId: String,
        @Body request: ConversationStartRequest,
    ): Response<ConversationStartResponse>
}
