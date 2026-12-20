package com.mortgee.al_mobile.data.network

import com.mortgee.al_mobile.di.NetworkModule
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class ReviewFeedbackApiTest {
    private val server = MockWebServer()
    private val bearer = "Bearer synthetic"
    private val request = ReviewFeedbackRequest.fromDraft(5, "  Great  ")!!
    private val receipt = """{"reviewId":"review_1","rating":5,"createdAt":"2026-12-19T10:00:00Z"}"""
    private lateinit var api: ReviewFeedbackApi

    private fun retrofit(client: OkHttpClient = OkHttpClient(), base: HttpUrl = server.url("/")) =
        Retrofit.Builder().baseUrl(base).client(client)
            .addConverterFactory(MoshiConverterFactory.create(NetworkModule.provideMoshi())).build()

    @Before fun setUp() {
        server.start()
        api = ReviewFeedbackApi.createForLoopbackTest(retrofit())
    }

    @After fun tearDown() = server.shutdown()
    private suspend fun submit() = api.submit(bearer, request)

    @Test fun exactPostAndValidReceipt() = runTest {
        server.enqueue(MockResponse().setResponseCode(201).setBody(receipt))
        assertEquals(ReviewFeedbackApiResult(201, ReviewFeedbackOutcome.Confirmed(
            ReviewFeedbackReceipt("review_1", 5, "2026-12-19T10:00:00Z"))), submit())
        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertEquals("/reviews", sent.path)
        assertEquals(listOf(bearer), sent.headers.values("Authorization"))
        assertTrue(sent.getHeader("Content-Type")!!.startsWith("application/json"))
        assertEquals("""{"rating":5,"comment":"Great"}""", sent.body.readUtf8())
        assertEquals(1, server.requestCount)
    }

    @Test fun optionalCommentOmitted() = runTest {
        server.enqueue(MockResponse().setResponseCode(422))
        api.submit(bearer, ReviewFeedbackRequest.fromDraft(1, " ")!!)
        assertEquals("""{"rating":1}""", server.takeRequest().body.readUtf8())
        assertEquals(1, server.requestCount)
    }

    @Test fun denialsValidationAndRetryAfter503NeverReplay() = runTest {
        var challenges = 0
        val client = OkHttpClient.Builder()
            .authenticator { _, response -> challenges++; response.request }
            .proxyAuthenticator { _, response -> challenges++; response.request }.build()
        api = ReviewFeedbackApi.createForLoopbackTest(retrofit(client))
        val expected = listOf(401 to ReviewFeedbackOutcome.Denied, 403 to ReviewFeedbackOutcome.Denied,
            422 to ReviewFeedbackOutcome.Validation, 503 to ReviewFeedbackOutcome.Unconfirmed,
            200 to ReviewFeedbackOutcome.Unconfirmed)
        expected.forEach { (code, _) -> server.enqueue(
            MockResponse().setResponseCode(code).setHeader("Retry-After", "0")
                .setHeader("WWW-Authenticate", "Bearer").setBody(receipt)) }
        expected.forEachIndexed { index, (code, outcome) ->
            assertEquals(ReviewFeedbackApiResult(code, outcome), submit())
            assertEquals(index + 1, server.requestCount)
        }
        assertEquals(0, challenges)
    }

    @Test fun invalidRaw201AndLostResponseRemainUnconfirmed() = runTest {
        server.enqueue(MockResponse().setResponseCode(201).setBody(receipt.replace("\"rating\":5", "\"rating\":\"5\"")))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setResponseCode(201).setBody(receipt))
        assertEquals(ReviewFeedbackApiResult(201, ReviewFeedbackOutcome.Unconfirmed), submit())
        assertEquals(ReviewFeedbackApiResult(null, ReviewFeedbackOutcome.Unconfirmed), submit())
        assertEquals(2, server.requestCount)
    }

    @Test fun redirectsAndRewrittenOriginNeverSendToOtherHost() = runTest {
        MockWebServer().use { other ->
            other.start()
            other.enqueue(MockResponse().setResponseCode(201).setBody(receipt))
            server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", other.url("/reviews")))
            assertEquals(ReviewFeedbackApiResult(307, ReviewFeedbackOutcome.Unconfirmed), submit())
            assertEquals(0, other.requestCount)
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().url(other.url("/reviews")).build())
            }.build()
            api = ReviewFeedbackApi.createForLoopbackTest(retrofit(client))
            assertEquals(ReviewFeedbackApiResult(null, ReviewFeedbackOutcome.Unconfirmed), submit())
            assertEquals(1, server.requestCount)
            assertEquals(0, other.requestCount)
        }
    }

    @Test fun refusesCleartextProductionAndNonLoopbackFixture() {
        assertThrows(IllegalArgumentException::class.java) { ReviewFeedbackApi.create(retrofit()) }
        val other = server.url("/").newBuilder().host("example.invalid").build()
        assertThrows(IllegalArgumentException::class.java) {
            ReviewFeedbackApi.createForLoopbackTest(retrofit(base = other))
        }
        assertEquals(0, server.requestCount)
    }
}
