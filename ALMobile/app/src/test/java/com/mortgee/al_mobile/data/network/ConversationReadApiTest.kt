package com.mortgee.al_mobile.data.network

import com.mortgee.al_mobile.di.NetworkModule
import com.squareup.moshi.JsonDataException
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class ConversationReadApiTest {
    private val server = MockWebServer()
    private val bearer = "Bearer fixture-token"
    private lateinit var api: ConversationReadApi

    @Before
    fun setUp() {
        server.start()
        api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(MoshiConverterFactory.create(NetworkModule.provideMoshi()))
            .build()
            .create(ConversationReadApi::class.java)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun assertGet(path: String) {
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals(path, request.path)
        assertEquals(listOf(bearer), request.headers.values("Authorization"))
        assertEquals(0L, request.bodySize)
    }

    @Test
    fun metadataPreservesParticipantOrderAndNullablePreview() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "conversationId": "C 1",
                  "applicationId": "A1",
                  "conversationType": "BROKER",
                  "participantIds": ["fixture-z", "fixture-a"],
                  "createdAt": "2026-01-01T10:00:00Z",
                  "updatedAt": "2026-01-01T10:00:00Z",
                  "lastMessage": null,
                  "lastMessageSenderId": null,
                  "lastMessageAt": null
                }
                """.trimIndent(),
            ),
        )

        val response = api.getConversation(bearer, "C 1")

        assertEquals(200, response.code())
        assertEquals(
            ConversationMetadataDto(
                conversationId = "C 1",
                applicationId = "A1",
                conversationType = "BROKER",
                participantIds = listOf("fixture-z", "fixture-a"),
                createdAt = "2026-01-01T10:00:00Z",
                updatedAt = "2026-01-01T10:00:00Z",
            ),
            response.body(),
        )
        assertGet("/conversations/C%201")
        assertEquals(1, server.requestCount)
    }

    @Test
    fun historyPreservesWireOrderAndPassesCursorToOlderPage() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "conversationId": "C1",
                  "messages": [
                    {
                      "messageId": "M2",
                      "conversationId": "C1",
                      "senderId": "fixture-a",
                      "message": "  Line one\nLine two  ",
                      "createdAt": "2026-01-01T11:00:00.123456+01:00"
                    },
                    {
                      "messageId": "M+1&x",
                      "conversationId": "C1",
                      "senderId": "fixture-z",
                      "message": "Earlier",
                      "createdAt": "2026-01-01T09:00:00Z"
                    }
                  ],
                  "nextCursor": "M+1&x"
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody("""{"conversationId":"C1","messages":[],"nextCursor":null}"""),
        )

        val page = requireNotNull(api.getMessages(bearer, "C1").body())
        assertEquals("C1", page.conversationId)
        assertEquals(
            listOf(
                ConversationMessageDto(
                    "M2", "C1", "fixture-a", "  Line one\nLine two  ", "2026-01-01T11:00:00.123456+01:00",
                ),
                ConversationMessageDto("M+1&x", "C1", "fixture-z", "Earlier", "2026-01-01T09:00:00Z"),
            ),
            page.messages,
        )
        assertEquals("M+1&x", page.nextCursor)
        assertGet("/conversations/C1/messages")

        val older = api.getMessages(bearer, "C1", limit = 30, cursor = page.nextCursor)
        assertEquals(ConversationMessagePageDto("C1", emptyList(), null), older.body())
        assertGet("/conversations/C1/messages?limit=30&cursor=M%2B1%26x")
        assertEquals(2, server.requestCount)
    }

    @Test
    fun malformedHistoryFailsDecodingInsteadOfReturningEmptyHistory() = runTest {
        val malformed = listOf(
            """{"conversationId":"C1"}""",
            """{"conversationId":"C1","messages":null}""",
            """{"conversationId":"C1","messages":[{"messageId":"M1"}]}""",
        )
        for (body in malformed) {
            server.enqueue(MockResponse().setBody(body))
            try {
                api.getMessages(bearer, "C1")
                fail("Expected a decoding failure")
            } catch (_: JsonDataException) {
                // Missing required fields are distinct from an empty page.
            }
            assertGet("/conversations/C1/messages")
        }
        assertEquals(malformed.size, server.requestCount)
    }

    @Test
    fun invalidCursorReturnsHttpErrorOnce() = runTest {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"detail":"Invalid message cursor"}"""))

        val response = api.getMessages(bearer, "C1", cursor = "unknown")

        assertEquals(400, response.code())
        assertNull(response.body())
        assertGet("/conversations/C1/messages?cursor=unknown")
        assertEquals(1, server.requestCount)
    }
}
