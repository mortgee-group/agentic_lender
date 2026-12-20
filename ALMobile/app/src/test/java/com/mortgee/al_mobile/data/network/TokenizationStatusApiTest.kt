package com.mortgee.al_mobile.data.network

import com.mortgee.al_mobile.di.NetworkModule
import com.squareup.moshi.JsonDataException
import java.io.IOException
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class TokenizationStatusApiTest {
    private val bearer = "Bearer synthetic-token"

    private fun api(server: MockWebServer): TokenizationStatusApi =
        TokenizationStatusApi.create(Retrofit.Builder()
            .baseUrl(server.url("/api/"))
            .client(OkHttpClient())
            .addConverterFactory(MoshiConverterFactory.create(NetworkModule.provideMoshi()))
            .build())

    @Test fun exactEncodedGetAndPendingResponse() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200)
                .setBody("""{"applicationId":"app id/child?","status":"PENDING"}"""))
            val response = api(server).get(bearer, "app id/child?")
            assertEquals(200, response.code())
            assertEquals(TokenizationStatusDto("app id/child?", "PENDING"), response.body())
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/api/applications/app%20id%2Fchild%3F/tokenization", request.path)
            assertEquals(listOf(bearer), request.headers.values("Authorization"))
            assertEquals(0L, request.bodySize)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun completedIgnoresHugeTokenIdAndAdditionalMetadata() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200).setBody("""
                {"applicationId":"fixture-app","status":"COMPLETED",
                 "tokenId":99999999999999999999999999999999999999999999999999999999999999999999999999,
                 "transactionHash":"synthetic","contractAddress":"synthetic","chainId":1,
                 "auditHash":"synthetic","createdAt":null,"completedAt":"synthetic",
                 "futureMetadata":{"nested":[true,null,{}]}}
            """.trimIndent()))
            val response = api(server).get(bearer, "fixture-app")
            assertEquals(TokenizationStatusDto("fixture-app", "COMPLETED"), response.body())
        }
    }

    @Test fun rawUnknownStatusIsPreservedForLaterMapping() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200)
                .setBody("""{"applicationId":"fixture-app","status":"FUTURE_STATUS"}"""))
            assertEquals("FUTURE_STATUS", api(server).get(bearer, "fixture-app").body()?.status)
        }
    }

    @Test fun typedHttpErrorsDoNotDecodeBody() = runTest {
        MockWebServer().use { server ->
            val api = api(server)
            for (code in listOf(401, 403, 404, 500, 503)) {
                server.enqueue(MockResponse().setResponseCode(code).setBody("""{"irrelevant":"synthetic"}"""))
                val response = api.get(bearer, "fixture-app")
                assertEquals(code, response.code())
                assertFalse(response.isSuccessful)
                assertNull(response.body())
                assertEquals("", response.errorBody()?.use { it.string() })
            }
            assertEquals(5, server.requestCount)
        }
    }

    @Test fun missingNullNonStringDuplicateOrMalformedRequiredFieldsFailClosed() = runTest {
        MockWebServer().use { server ->
            val api = api(server)
            val malformed = listOf(
                """{"status":"COMPLETED"}""",
                """{"applicationId":"fixture-app"}""",
                """{"applicationId":null,"status":"PENDING"}""",
                """{"applicationId":"fixture-app","status":null}""",
                """{"applicationId":123,"status":"PENDING"}""",
                """{"applicationId":"fixture-app","status":123}""",
                """{"applicationId":"","status":"PENDING"}""",
                """{"applicationId":"fixture-app","status":" "}""",
                """{"applicationId":"fixture-app","status":"PENDING","status":"COMPLETED"}""",
                """{"applicationId":"fixture-app","applicationId":"other","status":"PENDING"}""",
                """{"applicationId":"fixture-app","status":"PENDING"}{}""",
                """{"applicationId":"fixture-app","status":""",
            )
            for (body in malformed) {
                server.enqueue(MockResponse().setResponseCode(200).setBody(body))
                try {
                    api.get(bearer, "fixture-app")
                    fail("Expected malformed response rejection")
                } catch (_: JsonDataException) {
                    // Expected strict required field rejection.
                } catch (_: IOException) {
                    // Expected malformed/truncated JSON rejection.
                }
            }
            assertEquals(malformed.size, server.requestCount)
        }
    }
}
