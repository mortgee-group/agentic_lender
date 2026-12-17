package com.mortgee.al_mobile.data.network

import com.squareup.moshi.JsonClass
import com.squareup.moshi.JsonDataException
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Authenticator
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.ResponseBody
import okio.BufferedSink
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Tag

@JsonClass(generateAdapter = false)
private class ConversationSendRequest(val message: String)

private fun validatedMessage(source: String): String {
    // MessageCreate applies Field bounds before its Python str.strip() validator.
    require(source.codePointCount(0, source.length) in 1..2000)

    return source.trim {
        it in '\u0009'..'\u000D' || it in '\u001C'..' ' || it == '\u0085' ||
            it == '\u00A0' || it == '\u1680' || it in '\u2000'..'\u200A' ||
            it == '\u2028' || it == '\u2029' || it == '\u202F' ||
            it == '\u205F' || it == '\u3000'
    }.also { require(it.isNotEmpty()) }
}

sealed interface ConversationSendResult {
    data class Created(val metadata: ConversationMessageDto) : ConversationSendResult

    /** No confirmation, including on 5xx or an unexpected 2xx. */
    data class Http(val code: Int, val body: String?) : ConversationSendResult
}

fun interface ConversationSendApi {
    /** Supply the full Authorization value. Transport loss propagates and leaves delivery unknown. */
    suspend fun send(bearer: String, conversationId: String, message: String): ConversationSendResult

    companion object {
        fun create(retrofit: Retrofit): ConversationSendApi {
            require(retrofit.baseUrl().isHttps)
            return build(retrofit)
        }

        internal fun createForLoopbackTest(retrofit: Retrofit): ConversationSendApi {
            val base = retrofit.baseUrl()
            require(base.scheme == "http" && base.host in setOf("127.0.0.1", "::1", "localhost"))
            return build(retrofit)
        }

        private fun build(retrofit: Retrofit): ConversationSendApi {
            val base = retrofit.baseUrl()
            val client = retrofit.callFactory() as OkHttpClient
            val dedicated = client.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .authenticator(Authenticator.NONE)
                .proxyAuthenticator(Authenticator.NONE)
                .addInterceptor { chain ->
                    val request = chain.request()
                    val attempt = request.checkedAttempt(base)
                    if (!attempt.started.compareAndSet(false, true)) throw IOException("Repeated send")
                    val body = OneShotBody(checkNotNull(request.body))
                    chain.proceed(request.newBuilder().post(body).build())
                }
                .addNetworkInterceptor { chain ->
                    val request = chain.request()
                    request.checkedAttempt(base)
                    chain.proceed(request)
                }
                .build()
            val service = retrofit.newBuilder().client(dedicated).build()
                .create(ConversationSendService::class.java)
            val decoder = retrofit.responseBodyConverter<ConversationMessageDto>(
                ConversationMessageDto::class.java, emptyArray(),
            )
            return ConversationSendApi { bearer, conversationId, message ->
                val response = service.send(
                    bearer,
                    conversationId,
                    ConversationSendRequest(validatedMessage(message)),
                    SendAttempt(bearer, conversationId),
                )
                val body = response.body() ?: response.errorBody()
                if (response.code() == 201) {
                    val metadata = body?.let { decoder.convert(it) }
                    if (metadata == null || metadata.conversationId != conversationId ||
                        metadata.messageId.isBlank() || metadata.senderId.isBlank()
                    ) {
                        throw JsonDataException("Invalid conversation send confirmation")
                    }
                    ConversationSendResult.Created(metadata)
                } else {
                    ConversationSendResult.Http(response.code(), body?.string())
                }
            }
        }
    }
}

private class SendAttempt(val bearer: String, val conversationId: String) {
    val started = AtomicBoolean()
}

private fun Request.checkedAttempt(base: HttpUrl): SendAttempt {
    val attempt = tag(SendAttempt::class.java) ?: throw IOException("Missing send attempt")
    val expectedPath = base.pathSegments.dropLast(1) +
        listOf("conversations", attempt.conversationId, "messages")
    if (method != "POST" || url.scheme != base.scheme || url.host != base.host ||
        url.port != base.port || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.query != null || url.fragment != null || url.pathSegments != expectedPath ||
        headers.values("Authorization") != listOf(attempt.bearer)
    ) {
        throw IOException("Untrusted conversation send destination or authorization")
    }
    return attempt
}

// OkHttp can follow a 503 with Retry-After: 0 even when connection retries are disabled.
private class OneShotBody(private val delegate: RequestBody) : RequestBody() {
    override fun contentType() = delegate.contentType()
    override fun contentLength() = delegate.contentLength()
    override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)
    override fun isOneShot() = true
}

private interface ConversationSendService {
    @POST("conversations/{conversation_id}/messages")
    suspend fun send(
        @Header("Authorization") bearer: String,
        @Path("conversation_id") conversationId: String,
        @Body request: ConversationSendRequest,
        @Tag attempt: SendAttempt,
    ): Response<ResponseBody>
}
