package com.mortgee.al_mobile.data.network

import com.mortgee.al_mobile.di.NetworkModule
import com.squareup.moshi.JsonDataException
import java.io.IOException
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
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

class ConversationSendApiTest {
    private val server = MockWebServer()
    private val bearer = "Bearer synthetic"
    private val metadata = """
        {"messageId":"m1","conversationId":"c 1","senderId":"s1",
         "message":"Hello","createdAt":"2026-01-01T00:00:00Z"}
    """.trimIndent()
    private lateinit var api: ConversationSendApi

    private fun retrofit(client: OkHttpClient = OkHttpClient(), base: HttpUrl = server.url("/")) =
        Retrofit.Builder()
            .baseUrl(base)
            .client(client)
            .addConverterFactory(MoshiConverterFactory.create(NetworkModule.provideMoshi()))
            .build()

    @Before
    fun setUp() {
        server.start()
        api = ConversationSendApi.createForLoopbackTest(retrofit())
    }

    @After
    fun tearDown() = server.shutdown()

    private suspend fun send(message: String = "Hello") = api.send(bearer, "c 1", message)

    @Test
    fun sendsOnlyStrippedMessageAndReturnsServerMetadata() = runTest {
        server.enqueue(MockResponse().setResponseCode(201).setBody(metadata))
        assertEquals(
            ConversationSendResult.Created(
                ConversationMessageDto("m1", "c 1", "s1", "Hello", "2026-01-01T00:00:00Z"),
            ),
            send("\u0085\u001c Hello \u3000"),
        )
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/conversations/c%201/messages", request.path)
        assertEquals(listOf(bearer), request.headers.values("Authorization"))
        assertTrue(request.getHeader("Content-Type")!!.startsWith("application/json"))
        assertEquals("""{"message":"Hello"}""", request.body.readUtf8())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun countsSourceCodePointsBeforeStripping() = runTest {
        val maximum = "😀".repeat(2000)
        for (invalid in listOf("", " \t\u0085\u00a0", "x".repeat(2001), " $maximum")) {
            assertTrue(runCatching { send(invalid) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertEquals(0, server.requestCount)
        for (valid in listOf("x", maximum)) {
            server.enqueue(MockResponse().setResponseCode(422))
            send(valid)
            assertEquals("""{"message":"$valid"}""", server.takeRequest().body.readUtf8())
        }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun preservesDenialsAndAmbiguousStatusesWithoutFollowUps() = runTest {
        var challenges = 0
        val client = OkHttpClient.Builder()
            .authenticator { _, response -> challenges++; response.request }
            .proxyAuthenticator { _, response -> challenges++; response.request }
            .build()
        api = ConversationSendApi.createForLoopbackTest(retrofit(client))
        val codes = listOf(401, 403, 404, 409, 422, 500, 503, 408, 200)
        for (code in codes) {
            val body = if (code == 200) metadata else """{"detail":"fixture"}"""
            server.enqueue(
                MockResponse().setResponseCode(code).setBody(body)
                    .setHeader("Retry-After", "0").setHeader("WWW-Authenticate", "Bearer"),
            )
        }
        for ((index, code) in codes.withIndex()) {
            val body = if (code == 200) metadata else """{"detail":"fixture"}"""
            assertEquals(ConversationSendResult.Http(code, body), send())
            assertEquals(index + 1, server.requestCount)
        }
        assertEquals(0, challenges)
    }

    @Test
    fun malformedCreatedIsNotConfirmation() = runTest {
        server.enqueue(MockResponse().setResponseCode(201).setBody("{}"))
        assertTrue(runCatching { send() }.exceptionOrNull() is JsonDataException)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun mismatchedConversationOrBlankServerIdsNeverConfirmOrReplay() = runTest {
        val invalid = listOf(
            metadata.replace("c 1", "c 2"),
            metadata.replace("m1", "   "),
            metadata.replace("s1", ""),
        )
        for (body in invalid) {
            server.enqueue(MockResponse().setResponseCode(201).setBody(body))
        }
        server.enqueue(MockResponse().setResponseCode(201).setBody(metadata))
        for (index in invalid.indices) {
            assertTrue(runCatching { send() }.exceptionOrNull() is JsonDataException)
            assertEquals(index + 1, server.requestCount)
        }
    }

    @Test
    fun droppedReplyPropagatesWithoutReplay() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setResponseCode(201).setBody(metadata))
        assertTrue(runCatching { send() }.exceptionOrNull() is IOException)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun refusesCleartextProductionAndNonLoopbackFixture() {
        assertThrows(IllegalArgumentException::class.java) { ConversationSendApi.create(retrofit()) }
        val other = server.url("/").newBuilder().host("example.invalid").build()
        assertThrows(IllegalArgumentException::class.java) {
            ConversationSendApi.createForLoopbackTest(retrofit(base = other))
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun rejectsRewrittenOriginBeforeDispatch() = runTest {
        MockWebServer().use { other ->
            other.start()
            other.enqueue(MockResponse())
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().url(other.url("/")).build())
            }.build()
            api = ConversationSendApi.createForLoopbackTest(retrofit(client))
            assertTrue(runCatching { send() }.exceptionOrNull() is IOException)
            assertEquals(0, server.requestCount)
            assertEquals(0, other.requestCount)
        }
    }

    @Test
    fun rejectsSameOriginRewritesBeforeDispatch() = runTest {
        val base = server.url("/api/v1/")
        val rewrites = listOf<(Request) -> Request.Builder>(
            { it.newBuilder().url(server.url("/api/v1/conversations/other/messages")) },
            { it.newBuilder().url(server.url("/conversations/c%201/messages")) },
            { it.newBuilder().url(it.url.newBuilder().query("extra=1").build()) },
            { it.newBuilder().url(it.url.newBuilder().username("other").build()) },
            { it.newBuilder().put(checkNotNull(it.body)) },
        )
        server.enqueue(MockResponse().setResponseCode(201).setBody(metadata))
        for (rewrite in rewrites) {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                chain.proceed(rewrite(chain.request()).build())
            }.build()
            api = ConversationSendApi.createForLoopbackTest(retrofit(client, base))
            assertTrue(runCatching { send() }.exceptionOrNull() is IOException)
            assertEquals(0, server.requestCount)
        }

        api = ConversationSendApi.createForLoopbackTest(retrofit(base = base))
        assertTrue(send() is ConversationSendResult.Created)
        assertEquals("/api/v1/conversations/c%201/messages", server.takeRequest().path)
    }

    @Test
    fun neverFollowsSameOrCrossOriginRedirects() = runTest {
        MockWebServer().use { other ->
            other.start()
            other.enqueue(MockResponse())
            val redirects = listOf(302 to server, 307 to other, 308 to other)
            for ((code, target) in redirects) {
                server.enqueue(
                    MockResponse().setResponseCode(code).setHeader("Location", target.url("/next")),
                )
            }
            for ((code, _) in redirects) {
                assertEquals(code, (send() as ConversationSendResult.Http).code)
            }
            assertEquals(3, server.requestCount)
            assertEquals(0, other.requestCount)
        }
    }
}
