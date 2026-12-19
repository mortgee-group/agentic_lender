package com.mortgee.al_mobile.data.network

import com.mortgee.al_mobile.data.network.model.MessagingContactDto
import com.mortgee.al_mobile.data.network.model.MessagingContactsDto
import com.mortgee.al_mobile.di.NetworkModule
import com.squareup.moshi.JsonDataException
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class MessagingApiTest {
    private val server = MockWebServer()
    private val bearer = "Bearer fixture-token"
    private lateinit var api: MessagingApi

    @Before
    fun setUp() {
        server.start()
        api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(MoshiConverterFactory.create(NetworkModule.provideMoshi()))
            .build()
            .create(MessagingApi::class.java)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun contactsEncodesOnePathSegmentAndPreservesOrderedServerValues() = runTest {
        val id = "app /42?x#%"
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "applicationId": "$id",
                  "contacts": [
                    {"uid":"b1","displayName":"Broker","role":"broker","conversationType":"BROKER"},
                    {"uid":"u1","displayName":"Officer","role":"underwriter","conversationType":"UNDERWRITER"},
                    {"uid":"x1","displayName":"Other","role":"future","conversationType":"NEW_TYPE"}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val response = api.contacts(id, bearer)

        assertEquals(200, response.code())
        assertEquals(
            MessagingContactsDto(
                id,
                listOf(
                    MessagingContactDto("b1", "Broker", "broker", "BROKER"),
                    MessagingContactDto("u1", "Officer", "underwriter", "UNDERWRITER"),
                    MessagingContactDto("x1", "Other", "future", "NEW_TYPE"),
                ),
            ),
            response.body(),
        )
        assertEquals(1, server.requestCount)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/applications/app%20%2F42%3Fx%23%25/contacts", request.path)
        assertEquals(listOf(bearer), request.headers.values("Authorization"))
        assertEquals(0L, request.bodySize)
    }

    @Test
    fun explicitEmptyContactsIsValid() = runTest {
        server.enqueue(MockResponse().setBody("""{"applicationId":"app1","contacts":[]}"""))
        val response = api.contacts("app1", bearer)
        assertEquals(200, response.code())
        assertEquals(MessagingContactsDto("app1", emptyList()), response.body())
    }

    @Test
    fun denialIsNotReplayedOrConvertedToEmptySuccess() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"detail":"Denied"}"""))
        server.enqueue(MockResponse().setBody("""{"applicationId":"app1","contacts":[]}"""))

        val response = api.contacts("app1", bearer)

        assertEquals(403, response.code())
        assertFalse(response.isSuccessful)
        assertNull(response.body())
        response.errorBody()?.close()
        assertEquals(1, server.requestCount)
        assertEquals(listOf(bearer), server.takeRequest().headers.values("Authorization"))
    }

    @Test
    fun missingRequiredFieldsFailDecoding() = runTest {
        for (body in listOf(
            """{"applicationId":"app1"}""",
            """{"contacts":[]}""",
            """{"applicationId":"app1","contacts":[{"uid":"b1","displayName":"Broker","role":"broker"}]}""",
        )) {
            server.enqueue(MockResponse().setBody(body))
            try {
                api.contacts("app1", bearer)
                fail("Expected a missing required field to fail decoding")
            } catch (_: JsonDataException) {
                // A malformed response must not be presented as an empty contact list.
            }
        }
    }
}
