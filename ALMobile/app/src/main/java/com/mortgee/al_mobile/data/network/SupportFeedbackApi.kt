package com.mortgee.al_mobile.data.network

import com.squareup.moshi.Moshi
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
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Tag

/** The mutation caller needs the original 401 for PrivateTokenSeam. Null means no response. */
data class SupportFeedbackResult(val code: Int?, val outcome: SupportRequestOutcome)

fun interface SupportFeedbackApi {
    suspend fun submit(bearer: String, request: SupportRequestCreateDto): SupportFeedbackResult

    companion object {
        fun create(retrofit: Retrofit, moshi: Moshi, seam: PrivateTokenSeam): SupportFeedbackApi {
            val base = retrofit.baseUrl()
            require(base.isHttps && seam.isAllowedOrigin(base))
            return build(retrofit, moshi)
        }

        internal fun createForLoopbackTest(retrofit: Retrofit, moshi: Moshi): SupportFeedbackApi {
            val base = retrofit.baseUrl()
            require(base.scheme == "http" && base.host in setOf("localhost", "127.0.0.1", "::1"))
            return build(retrofit, moshi)
        }

        private fun build(retrofit: Retrofit, moshi: Moshi): SupportFeedbackApi {
            val base = retrofit.baseUrl()
            require(base.username.isEmpty() && base.password.isEmpty() && base.query == null && base.fragment == null)
            val endpoint = checkNotNull(base.resolve("support-requests"))
            val client = (retrofit.callFactory() as OkHttpClient).newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .authenticator(Authenticator.NONE)
                .proxyAuthenticator(Authenticator.NONE)
                .addInterceptor { chain ->
                    val request = chain.request()
                    val attempt = request.checkSupportAttempt(endpoint)
                    if (!attempt.started.compareAndSet(false, true)) throw IOException("Repeated support request")
                    val body = SupportBody(checkNotNull(request.body))
                    chain.proceed(request.newBuilder().post(body).build())
                }
                .addNetworkInterceptor { chain ->
                    val request = chain.request()
                    val attempt = request.checkSupportAttempt(endpoint)
                    if (request.body !is SupportBody || !attempt.dispatched.compareAndSet(false, true)) {
                        throw IOException("Invalid support dispatch")
                    }
                    chain.proceed(request)
                }
                .build()
            val service = retrofit.newBuilder().client(client).build().create(SupportService::class.java)
            return SupportFeedbackApi { bearer, request ->
                require(bearer.startsWith("Bearer ") && bearer.length > 7 && bearer.drop(7).all { it in '!'..'~' })
                val response = try {
                    service.submit(bearer, request, SupportAttempt(bearer))
                } catch (_: IOException) {
                    currentCoroutineContext().ensureActive()
                    return@SupportFeedbackApi SupportFeedbackResult(null, SupportRequestOutcome.Unknown)
                }
                val code = response.code()
                val raw = (response.body() ?: response.errorBody())?.use {
                    if (code == 201) it.string() else null
                }
                SupportFeedbackResult(code, mapSupportRequestOutcome(moshi, code, raw))
            }
        }
    }
}

private class SupportAttempt(val bearer: String) {
    val started = AtomicBoolean()
    val dispatched = AtomicBoolean()
}

private fun Request.checkSupportAttempt(endpoint: HttpUrl): SupportAttempt {
    val attempt = tag(SupportAttempt::class.java) ?: throw IOException("Missing support attempt")
    if (method != "POST" || url != endpoint || headers.values("Authorization") != listOf(attempt.bearer)) {
        throw IOException("Untrusted support request")
    }
    return attempt
}

// Also block OkHttp's Retry-After: 0 follow-up for a 503.
private class SupportBody(private val delegate: RequestBody) : RequestBody() {
    override fun contentType() = delegate.contentType()
    override fun contentLength() = delegate.contentLength()
    override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)
    override fun isOneShot() = true
}

private interface SupportService {
    @POST("support-requests")
    suspend fun submit(
        @Header("Authorization") bearer: String,
        @Body request: SupportRequestCreateDto,
        @Tag attempt: SupportAttempt,
    ): Response<ResponseBody>
}
