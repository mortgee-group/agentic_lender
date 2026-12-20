package com.mortgee.al_mobile.data.network

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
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
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Streaming
import retrofit2.http.Tag

internal fun interface AppraisalPaymentApi {
    /** Caller supplies current trusted application ID and full bearer; no client-supplied payment evidence. */
    suspend fun execute(
        bearer: String,
        applicationId: String,
        operation: AppraisalPaymentOperation,
    ): AppraisalPaymentOutcome

    companion object {
        fun create(retrofit: Retrofit): AppraisalPaymentApi {
            require(retrofit.baseUrl().isHttps)
            return build(retrofit)
        }

        internal fun createForLoopbackTest(retrofit: Retrofit): AppraisalPaymentApi {
            val base = retrofit.baseUrl()
            require(base.scheme == "http" && base.host in setOf("127.0.0.1", "::1", "localhost"))
            return build(retrofit)
        }

        private fun build(retrofit: Retrofit): AppraisalPaymentApi {
            val base = retrofit.baseUrl()
            val original = retrofit.callFactory() as OkHttpClient
            val client = original.newBuilder()
                .cache(null)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .authenticator(Authenticator.NONE)
                .proxyAuthenticator(Authenticator.NONE)
                .addInterceptor { chain ->
                    val request = chain.request()
                    val attempt = request.checkedPaymentAttempt(base)
                    if (!attempt.started.compareAndSet(false, true)) throw IOException("Repeated payment call")
                    val updated = request.newBuilder().header("Cache-Control", "no-store")
                    if (request.method == "POST") {
                        updated.post(PaymentOneShotBody(checkNotNull(request.body)))
                    }
                    chain.proceed(updated.build())
                }
                .addNetworkInterceptor { chain ->
                    val request = chain.request()
                    val attempt = request.checkedPaymentAttempt(base)
                    if (!attempt.dispatched.compareAndSet(false, true)) throw IOException("Repeated payment dispatch")
                    chain.proceed(request)
                }
                .build()
            val service = retrofit.newBuilder().client(client).build().create(AppraisalPaymentService::class.java)
            return AppraisalPaymentApi { bearer, applicationId, operation ->
                require(appraisalApplicationIdPattern.matches(applicationId))
                require(bearer.startsWith("Bearer ") && bearer.removePrefix("Bearer ").isNotBlank())
                currentCoroutineContext().ensureActive()
                try {
                    val attempt = PaymentAttempt(bearer, applicationId, operation)
                    val response = when (operation) {
                        AppraisalPaymentOperation.STATUS -> service.status(bearer, applicationId, attempt)
                        AppraisalPaymentOperation.INITIATE -> service.initiate(bearer, applicationId, attempt)
                        AppraisalPaymentOperation.VERIFY -> service.verify(bearer, applicationId, attempt)
                    }
                    val raw = (response.body() ?: response.errorBody())?.use { body ->
                        if (response.code() == 200 && !body.source().request(65537)) body.string() else null
                    }
                    currentCoroutineContext().ensureActive()
                    classifyAppraisalPayment(applicationId, operation, response.code(), raw)
                } catch (_: IOException) {
                    currentCoroutineContext().ensureActive()
                    AppraisalPaymentOutcome.Unconfirmed
                }
            }
        }
    }
}

private class PaymentAttempt(
    val bearer: String,
    val applicationId: String,
    val operation: AppraisalPaymentOperation,
) {
    val started = AtomicBoolean()
    val dispatched = AtomicBoolean()
}

private fun Request.checkedPaymentAttempt(base: HttpUrl): PaymentAttempt {
    val attempt = tag(PaymentAttempt::class.java) ?: throw IOException("Missing payment attempt")
    val expectedPath = base.pathSegments.dropLast(1) +
        listOf("applications", attempt.applicationId, "appraisal-payment") +
        if (attempt.operation == AppraisalPaymentOperation.VERIFY) listOf("verify") else emptyList()
    val expectedMethod = if (attempt.operation == AppraisalPaymentOperation.STATUS) "GET" else "POST"
    if (method != expectedMethod || url.scheme != base.scheme || url.host != base.host ||
        url.port != base.port || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.query != null || url.fragment != null || url.pathSegments != expectedPath ||
        headers.values("Authorization") != listOf(attempt.bearer) ||
        (method == "POST" && body?.contentLength() != 0L)
    ) throw IOException("Untrusted payment destination, body or authorization")
    return attempt
}

private class PaymentOneShotBody(private val delegate: RequestBody) : RequestBody() {
    override fun contentType() = delegate.contentType()
    override fun contentLength() = delegate.contentLength()
    override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)
    override fun isOneShot() = true
}

private interface AppraisalPaymentService {
    @Streaming
    @GET("applications/{application_id}/appraisal-payment")
    suspend fun status(
        @Header("Authorization") bearer: String,
        @Path("application_id") applicationId: String,
        @Tag attempt: PaymentAttempt,
    ): Response<ResponseBody>

    @Streaming
    @POST("applications/{application_id}/appraisal-payment")
    suspend fun initiate(
        @Header("Authorization") bearer: String,
        @Path("application_id") applicationId: String,
        @Tag attempt: PaymentAttempt,
    ): Response<ResponseBody>

    @Streaming
    @POST("applications/{application_id}/appraisal-payment/verify")
    suspend fun verify(
        @Header("Authorization") bearer: String,
        @Path("application_id") applicationId: String,
        @Tag attempt: PaymentAttempt,
    ): Response<ResponseBody>
}
