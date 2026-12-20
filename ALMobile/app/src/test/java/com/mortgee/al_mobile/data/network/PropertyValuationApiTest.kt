package com.mortgee.al_mobile.data.network

import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.di.NetworkModule
import com.squareup.moshi.JsonReader
import com.squareup.moshi.Moshi
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class PropertyValuationApiTest {
    private val sampleRequest = PropertyValuationRequestDto(
        "Kilkenny",
        120.5,
        3,
        2,
        2005,
        "SEMI_DETACHED",
        "B2",
    )

    private val expectedResponse = PropertyValuationResponseDto("rf", 509479.25)

    @Test
    fun estimate_valid200_postsAuthenticatedPropertyPayloadAndParsesEstimate() = runTest {
        val moshi = NetworkModule.provideMoshi()
        val validBodyJson = moshi
            .adapter(PropertyValuationResponseDto::class.java)
            .toJson(expectedResponse)
        val server = MockWebServer()
        server.start(InetAddress.getLoopbackAddress(), 0)
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody(validBodyJson),
            )
            val api = createApi(
                server = server,
                fakeSeam = FakePrivateTokenSeam(allowedOrigin = server.url("/")),
                moshi = moshi,
            )

            val response = api.estimate(TEST_BEARER, sampleRequest)
            try {
                assertTrue(response.isSuccessful)
                assertEquals(200, response.code())
                val rawBody = response.body()
                assertNotNull(rawBody)
                val parsed = rawBody!!.use {
                    PropertyValuationResponseParser.parse(it.string(), moshi)
                }
                assertEquals(expectedResponse, parsed)
            } finally {
                response.errorBody()?.close()
            }

            val recorded = server.takeRequest(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            assertNotNull(recorded)
            assertEquals("POST", recorded!!.method)
            assertEquals("/property-valuations", recorded.path)
            assertEquals(listOf(TEST_BEARER), recorded.headers.values("Authorization"))
            assertEquals(1, server.requestCount)

            val requestJson = recorded.body.readUtf8()
            assertPropertyOnlyRequestJson(requestJson, moshi)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun estimate_malformed200_strictParserReturnsNull() = runTest {
        val moshi = NetworkModule.provideMoshi()
        val server = MockWebServer()
        server.start(InetAddress.getLoopbackAddress(), 0)
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"unexpected":"payload"}"""),
            )
            val api = createApi(
                server = server,
                fakeSeam = FakePrivateTokenSeam(allowedOrigin = server.url("/")),
                moshi = moshi,
            )

            val response = api.estimate(TEST_BEARER, sampleRequest)
            try {
                assertTrue(response.isSuccessful)
                assertEquals(200, response.code())
                val rawBody = response.body()
                assertNotNull(rawBody)
                val parsed = rawBody!!.use {
                    PropertyValuationResponseParser.parse(it.string(), moshi)
                }
                assertNull(parsed)
            } finally {
                response.errorBody()?.close()
            }

            val recorded = server.takeRequest(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            assertNotNull(recorded)
            assertEquals("POST", recorded!!.method)
            assertEquals("/property-valuations", recorded.path)
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun estimate_http403WithEstimateLikeErrorBody_isNotSuccessAndDoesNotRetry() = runTest {
        assertErrorResponseNotTreatedAsSuccess(statusCode = 403)
    }

    @Test
    fun estimate_http503WithEstimateLikeErrorBody_isNotSuccessAndDoesNotRetry() = runTest {
        assertErrorResponseNotTreatedAsSuccess(statusCode = 503)
    }

    @Test
    fun estimate_deniedOrigin_stripsBearerHeader() = runTest {
        val moshi = NetworkModule.provideMoshi()
        val deniedServer = MockWebServer()
        deniedServer.start(InetAddress.getLoopbackAddress(), 0)
        try {
            deniedServer.enqueue(
                MockResponse()
                    .setResponseCode(401)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"detail":"unauthorized"}"""),
            )
            val api = createApi(
                server = deniedServer,
                fakeSeam = FakePrivateTokenSeam(allowedOrigin = null),
                moshi = moshi,
            )

            val response = api.estimate(TEST_BEARER, sampleRequest)
            try {
                assertFalse(response.isSuccessful)
                assertEquals(401, response.code())
                assertNull(response.body())
            } finally {
                response.body()?.close()
                response.errorBody()?.close()
            }

            val recorded = deniedServer.takeRequest(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            assertNotNull(recorded)
            assertEquals("POST", recorded!!.method)
            assertEquals("/property-valuations", recorded.path)
            assertNull(recorded.getHeader("Authorization"))
            assertTrue(recorded.headers.values("Authorization").isEmpty())
            assertEquals(1, deniedServer.requestCount)
        } finally {
            deniedServer.shutdown()
        }
    }

    private suspend fun assertErrorResponseNotTreatedAsSuccess(statusCode: Int) {
        val moshi = NetworkModule.provideMoshi()
        val estimateLikeErrorJson = moshi
            .adapter(PropertyValuationResponseDto::class.java)
            .toJson(expectedResponse)
        val server = MockWebServer()
        server.start(InetAddress.getLoopbackAddress(), 0)
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(statusCode)
                    .addHeader("Content-Type", "application/json")
                    .setBody(estimateLikeErrorJson),
            )
            val api = createApi(
                server = server,
                fakeSeam = FakePrivateTokenSeam(allowedOrigin = server.url("/")),
                moshi = moshi,
            )

            val response = api.estimate(TEST_BEARER, sampleRequest)
            try {
                assertEquals(statusCode, response.code())
                assertFalse(response.isSuccessful)
                assertNull(response.body())
                val errorText = response.errorBody()?.use { it.string() }
                assertEquals(estimateLikeErrorJson, errorText)
            } finally {
                response.body()?.close()
                response.errorBody()?.close()
            }

            val recorded = server.takeRequest(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            assertNotNull(recorded)
            assertEquals("POST", recorded!!.method)
            assertEquals("/property-valuations", recorded.path)
            assertEquals(listOf(TEST_BEARER), recorded.headers.values("Authorization"))
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    private fun createApi(
        server: MockWebServer,
        fakeSeam: PrivateTokenSeam,
        moshi: Moshi,
    ): PropertyValuationApi =
        Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(
                NetworkModule.provideOkHttpClient(
                    NetworkModule.providePrivateRequestInterceptor(fakeSeam),
                ),
            )
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(PropertyValuationApi::class.java)

    private fun assertPropertyOnlyRequestJson(rawJson: String, moshi: Moshi) {
        val decoded = moshi
            .adapter(PropertyValuationRequestDto::class.java)
            .fromJson(rawJson)
        assertEquals(sampleRequest, decoded)

        val seenKeys = mutableSetOf<String>()
        val stringValues = mutableListOf<String>()
        val numericTokens = mutableListOf<String>()
        JsonReader.of(Buffer().writeUtf8(rawJson)).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                val key = reader.nextName()
                assertTrue("Duplicate JSON key: $key", seenKeys.add(key))
                when (val token = reader.peek()) {
                    JsonReader.Token.STRING -> stringValues.add(reader.nextString())
                    JsonReader.Token.NUMBER -> numericTokens.add(reader.nextString())
                    else -> throw AssertionError("Unexpected token $token for key $key")
                }
            }
            reader.endObject()
            assertEquals(JsonReader.Token.END_DOCUMENT, reader.peek())
        }

        assertEquals(setOf("county", "floor_area", "bedrooms", "bathrooms", "year_built", "property_type", "ber_rating"), seenKeys)
        assertEquals(3, stringValues.size)
        assertEquals(setOf("Kilkenny", "SEMI_DETACHED", "B2"), stringValues.toSet())
        assertEquals(4, numericTokens.size)
        assertEquals(setOf("120.5", "3", "2", "2005"), numericTokens.toSet())
        assertFalse(rawJson.contains("\"120.5\""))
        assertFalse(rawJson.contains("\"3\""))
        assertFalse(rawJson.contains("\"2\""))
        assertFalse(rawJson.contains("\"2005\""))
    }

    private class FakePrivateTokenSeam(
        private val allowedOrigin: HttpUrl?,
    ) : PrivateTokenSeam {
        override suspend fun getToken(
            entryKey: SessionKey?,
            forceRefresh: Boolean,
        ): Result<String> = throw UnsupportedOperationException("getToken is unsupported")

        override suspend fun <T> executePrivate(
            entryKey: SessionKey?,
            isMutation: Boolean,
            block: suspend (token: String) -> T,
        ): Result<T> = throw UnsupportedOperationException("executePrivate is unsupported")

        override fun isAllowedOrigin(url: HttpUrl): Boolean =
            allowedOrigin != null &&
                url.scheme == allowedOrigin.scheme &&
                url.host == allowedOrigin.host &&
                url.port == allowedOrigin.port

        override fun isAllowedOrigin(urlString: String): Boolean = false
    }

    private companion object {
        private const val TEST_BEARER = "Bearer synthetic-test-token-price-02a"
        private const val REQUEST_TIMEOUT_SECONDS = 5L
    }
}
