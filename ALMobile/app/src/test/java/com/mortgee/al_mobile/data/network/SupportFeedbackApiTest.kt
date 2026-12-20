package com.mortgee.al_mobile.data.network

import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.di.NetworkModule
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class SupportFeedbackApiTest {
    private val server = MockWebServer()
    private val moshi = NetworkModule.provideMoshi()
    private val bearer = "Bearer synthetic"
    private val dto = SupportRequestCreateDto("  Help\u3000", "\nExample question  ")
    private val receipt = """{"requestId":"req_1","status":"SUBMITTED","createdAt":"2026-12-19T10:00:00Z"}"""

    private fun retrofit(client: OkHttpClient = OkHttpClient(), base: HttpUrl = server.url("/")) =
        Retrofit.Builder().baseUrl(base).client(client)
            .addConverterFactory(MoshiConverterFactory.create(moshi)).build()

    private fun api(client: OkHttpClient = OkHttpClient()) =
        SupportFeedbackApi.createForLoopbackTest(retrofit(client), moshi)

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.shutdown()

    @Test
    fun postsOnlyTrimmedFieldsWithOneAuthorizationAndConfirmsReceipt() = runTest {
        server.enqueue(MockResponse().setResponseCode(201).setBody(receipt))
        val result = api().submit(bearer, dto)
        assertEquals(201, result.code)
        assertEquals(
            SupportRequestOutcome.Submitted(SupportRequestReceiptDto("req_1", "SUBMITTED", "2026-12-19T10:00:00Z")),
            result.outcome,
        )
        assertEquals(1, server.requestCount)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/support-requests", request.path)
        assertEquals(listOf(bearer), request.headers.values("Authorization"))
        assertTrue(request.getHeader("Content-Type")!!.startsWith("application/json"))
        assertEquals(
            mapOf("subject" to "Help", "message" to "Example question"),
            moshi.adapter(Map::class.java).fromJson(request.body.readUtf8()),
        )
    }

    @Test
    fun preservesCodesWithoutAuthOrRetryAfterReplay() = runTest {
        var challenges = 0
        val api = api(OkHttpClient.Builder().authenticator { _, response ->
            challenges++
            response.request
        }.build())
        val outcomes = mapOf(
            401 to SupportRequestOutcome.Denied,
            403 to SupportRequestOutcome.Denied,
            422 to SupportRequestOutcome.Invalid,
            503 to SupportRequestOutcome.Unknown,
            408 to SupportRequestOutcome.Unknown,
            200 to SupportRequestOutcome.Unknown,
        )
        for (code in outcomes.keys) {
            server.enqueue(MockResponse().setResponseCode(code).setBody(receipt)
                .setHeader("WWW-Authenticate", "Bearer").setHeader("Retry-After", "0"))
        }
        outcomes.entries.forEachIndexed { index, (code, outcome) ->
            assertEquals(SupportFeedbackResult(code, outcome), api.submit(bearer, dto))
            assertEquals(index + 1, server.requestCount)
        }
        assertEquals(0, challenges)
    }

    @Test
    fun invalidCreatedBodiesNeverConfirmOrReplay() = runTest {
        val api = api()
        val invalid = listOf("{", "{}", receipt.replace("req_1", "a/b"), receipt.replace("\"req_1\"", "123"))
        invalid.forEach { server.enqueue(MockResponse().setResponseCode(201).setBody(it)) }
        invalid.indices.forEach {
            assertEquals(SupportFeedbackResult(201, SupportRequestOutcome.Unknown), api.submit(bearer, dto))
            assertEquals(it + 1, server.requestCount)
        }
    }

    @Test
    fun lostReplyIsUnknownWithoutAnotherPost() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setResponseCode(201).setBody(receipt))
        assertEquals(SupportFeedbackResult(null, SupportRequestOutcome.Unknown), api().submit(bearer, dto))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun redirectsCannotForwardOrRepeatThePost() = runTest {
        MockWebServer().use { other ->
            other.start()
            other.enqueue(MockResponse().setResponseCode(201).setBody(receipt))
            val api = api()
            val redirects = listOf(302 to server, 307 to other, 308 to other)
            redirects.forEach { (code, target) ->
                server.enqueue(MockResponse().setResponseCode(code).setHeader("Location", target.url("/next")))
            }
            redirects.forEachIndexed { index, (code, _) ->
                assertEquals(SupportFeedbackResult(code, SupportRequestOutcome.Unknown), api.submit(bearer, dto))
                assertEquals(index + 1, server.requestCount)
                assertEquals(0, other.requestCount)
            }
        }
    }

    @Test
    fun rejectsRewrittenOriginAndStrippedAuthorizationBeforeDispatch() = runTest {
        MockWebServer().use { other ->
            other.start()
            other.enqueue(MockResponse())
            server.enqueue(MockResponse())
            for (rewriteOrigin in listOf(true, false)) {
                val client = OkHttpClient.Builder().addInterceptor { chain ->
                    val builder = chain.request().newBuilder()
                    if (rewriteOrigin) builder.url(other.url("/support-requests"))
                    else builder.removeHeader("Authorization")
                    chain.proceed(builder.build())
                }.build()
                assertEquals(SupportRequestOutcome.Unknown, api(client).submit(bearer, dto).outcome)
            }
            assertEquals(0, server.requestCount)
            assertEquals(0, other.requestCount)
        }
    }

    @Test
    fun rejectsCleartextProductionDeniedHttpsAndRemoteTestHosts() {
        val deny = object : PrivateTokenSeam {
            override fun isAllowedOrigin(url: HttpUrl) = false
            override fun isAllowedOrigin(urlString: String) = false
            override suspend fun getToken(entryKey: SessionKey?, forceRefresh: Boolean): Result<String> =
                error("Unexpected token request")
            override suspend fun <T> executePrivate(
                entryKey: SessionKey?, isMutation: Boolean, block: suspend (String) -> T,
            ): Result<T> = error("Unexpected auth request")
        }
        val remote = server.url("/").newBuilder().host("example.invalid").build()
        assertThrows(IllegalArgumentException::class.java) { SupportFeedbackApi.create(retrofit(), moshi, deny) }
        assertThrows(IllegalArgumentException::class.java) {
            SupportFeedbackApi.create(retrofit(base = remote.newBuilder().scheme("https").build()), moshi, deny)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SupportFeedbackApi.createForLoopbackTest(retrofit(base = remote), moshi)
        }
        assertEquals(0, server.requestCount)
    }
}
