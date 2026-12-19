package com.mortgee.al_mobile.data.network

import com.mortgee.al_mobile.di.NetworkModule
import com.squareup.moshi.JsonDataException
import java.io.IOException
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class ConversationStartApiTest {
    private val server = MockWebServer()
    private val bearer = "Bearer fixture-token"
    private lateinit var api: ConversationStartApi

    @Before
    fun setUp() {
        server.start()
        val retrofit = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(MoshiConverterFactory.create(NetworkModule.provideMoshi()))
            .build()
        api = ConversationStartApi.create(retrofit, OkHttpClient())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private suspend fun start(type: ConversationType = ConversationType.BROKER) =
        api.start(bearer, "app 01", ConversationStartRequest(type))

    private fun metadata(type: String, preview: String = "null") = MockResponse().setBody(
        """
        {
          "conversationId":"conv-1","applicationId":"app 01","conversationType":"$type",
          "participantIds":["borrower-1","staff-1"],
          "createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-02T00:00:00Z",
          "lastMessage":$preview,"lastMessageSenderId":null,"lastMessageAt":null
        }
        """.trimIndent(),
    )

    @Test
    fun sendsOnlyContactConversationTypeAndReturnsMetadata() = runTest {
        for ((type, wire) in listOf(
            ConversationType.BROKER to "BROKER",
            ConversationType.UNDERWRITER to "UNDERWRITER",
        )) {
            server.enqueue(metadata(wire))
            val response = start(type)
            assertEquals(200, response.code())
            assertEquals(
                ConversationStartResponse(
                    conversationId = "conv-1",
                    applicationId = "app 01",
                    conversationType = type,
                    participantIds = listOf("borrower-1", "staff-1"),
                    createdAt = "2026-01-01T00:00:00Z",
                    updatedAt = "2026-01-02T00:00:00Z",
                ),
                response.body(),
            )
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/applications/app%2001/conversations", request.path)
            assertEquals(listOf(bearer), request.headers.values("Authorization"))
            assertTrue(request.getHeader("Content-Type")!!.startsWith("application/json"))
            assertEquals("""{"conversationType":"$wire"}""", request.body.readUtf8())
        }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun existingConversationPreservesPreview() = runTest {
        server.enqueue(metadata("BROKER", "\"Hello\""))
        assertEquals("Hello", start().body()?.lastMessage)
    }

    @Test
    fun preservesHttpErrorsWithoutDecodingAsMetadata() = runTest {
        for (code in listOf(401, 403, 409, 422, 500)) {
            server.enqueue(MockResponse().setResponseCode(code).setBody("""{"detail":"fixture"}"""))
            val response = start()
            assertEquals(code, response.code())
            assertNull(response.body())
            assertEquals("""{"detail":"fixture"}""", response.errorBody()?.string())
        }
        assertEquals(5, server.requestCount)
    }

    @Test
    fun rejectsMalformedSuccessAndUnknownType() = runTest {
        for (response in listOf(MockResponse().setBody("{}"), metadata("UNKNOWN"))) {
            server.enqueue(response)
            try {
                start()
                fail("Expected invalid metadata to fail decoding")
            } catch (_: JsonDataException) {
                // Required metadata and supported wire types are enforced by Moshi.
            }
        }
        assertEquals(2, server.requestCount)
    }

    private suspend fun assertNoFollowUp(response: MockResponse, code: Int) {
        server.enqueue(response.setResponseCode(code))
        server.enqueue(metadata("BROKER"))
        assertEquals(code, start().code())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun doesNotFollowRedirectEvenAsGet() = runTest {
        assertNoFollowUp(MockResponse().addHeader("Location", server.url("/redirect")), 302)
    }

    @Test
    fun doesNotReplayOnImmediateRetryAfter() = runTest {
        assertNoFollowUp(MockResponse().addHeader("Retry-After", "0"), 503)
    }

    @Test
    fun doesNotReplayAfterDisconnect() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(metadata("BROKER"))
        try {
            start()
            fail("Expected connection failure")
        } catch (_: IOException) {
            assertEquals(1, server.requestCount)
        }
    }
}
