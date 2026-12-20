package com.mortgee.al_mobile.data.network

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
import retrofit2.http.Tag
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

internal data class ReviewFeedbackApiResult(
    val httpCode: Int?,
    val outcome: ReviewFeedbackOutcome,
)

internal fun interface ReviewFeedbackApi {
    /**
     * Caller supplies full bearer value from current PrivateTokenSeam mutation attempt.
     * Raw response is classified once. A later repository must map 401 into the seam's
     * mutation-denial path and must not replay uncertain submission.
     */
    suspend fun submit(bearer: String, request: ReviewFeedbackRequest): ReviewFeedbackApiResult

    companion object {
        fun create(retrofit: Retrofit): ReviewFeedbackApi {
            require(retrofit.baseUrl().isHttps)
            return build(retrofit)
        }

        internal fun createForLoopbackTest(retrofit: Retrofit): ReviewFeedbackApi {
            val base = retrofit.baseUrl()
            require(base.scheme == "http" && base.host in setOf("127.0.0.1", "::1", "localhost"))
            return build(retrofit)
        }

        private fun build(retrofit: Retrofit): ReviewFeedbackApi {
            val base = retrofit.baseUrl()
            val original = retrofit.callFactory() as OkHttpClient
            val client = original.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .authenticator(Authenticator.NONE)
                .proxyAuthenticator(Authenticator.NONE)
                .addInterceptor { chain ->
                    val request = chain.request()
                    val attempt = request.checkedReviewAttempt(base)
                    if (!attempt.started.compareAndSet(false, true)) throw IOException("Repeated review submission")
                    chain.proceed(request.newBuilder().post(ReviewOneShotBody(checkNotNull(request.body))).build())
                }
                .addNetworkInterceptor { chain ->
                    val request = chain.request()
                    val attempt = request.checkedReviewAttempt(base)
                    if (!attempt.dispatched.compareAndSet(false, true)) throw IOException("Repeated review dispatch")
                    chain.proceed(request)
                }
                .build()
            val service = retrofit.newBuilder().client(client).build().create(ReviewFeedbackService::class.java)
            return ReviewFeedbackApi { bearer, request ->
                require(bearer.startsWith("Bearer ") && bearer.removePrefix("Bearer ").isNotBlank())
                currentCoroutineContext().ensureActive()
                try {
                    val response = service.submit(bearer, request, ReviewAttempt(bearer))
                    val raw = (response.body() ?: response.errorBody())?.use { body ->
                        if (response.code() == 201) body.string() else null
                    }
                    currentCoroutineContext().ensureActive()
                    ReviewFeedbackApiResult(response.code(), classifyReviewFeedbackResponse(request, response.code(), raw))
                } catch (_: IOException) {
                    currentCoroutineContext().ensureActive()
                    ReviewFeedbackApiResult(null, ReviewFeedbackOutcome.Unconfirmed)
                }
            }
        }
    }
}

private class ReviewAttempt(val bearer: String) {
    val started = AtomicBoolean()
    val dispatched = AtomicBoolean()
}

private fun Request.checkedReviewAttempt(base: HttpUrl): ReviewAttempt {
    val attempt = tag(ReviewAttempt::class.java) ?: throw IOException("Missing review attempt")
    val expectedPath = base.pathSegments.dropLast(1) + "reviews"
    if (method != "POST" || url.scheme != base.scheme || url.host != base.host ||
        url.port != base.port || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.query != null || url.fragment != null || url.pathSegments != expectedPath ||
        headers.values("Authorization") != listOf(attempt.bearer)
    ) throw IOException("Untrusted review submission destination or authorization")
    return attempt
}

private class ReviewOneShotBody(private val delegate: RequestBody) : RequestBody() {
    override fun contentType() = delegate.contentType()
    override fun contentLength() = delegate.contentLength()
    override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)
    override fun isOneShot() = true
}

private interface ReviewFeedbackService {
    @POST("reviews")
    suspend fun submit(
        @Header("Authorization") bearer: String,
        @Body request: ReviewFeedbackRequest,
        @Tag attempt: ReviewAttempt,
    ): Response<ResponseBody>
}
