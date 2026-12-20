package com.mortgee.al_mobile.data.network

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit

class AppraisalPaymentApiTest {
    private val id = "synthetic-app_1"
    private val bearer = "Bearer synthetic-token"
    private val quote = """{"applicationId":"$id","appraisalPaymentStatus":"UNPAID","appraisalFeeAmountCents":1375,"currency":"eur","appraisalPaymentId":null,"appraisalPaidAt":null}"""
    private val pending = quote.replace("UNPAID","PENDING").replace("PaymentId\":null","PaymentId\":\"pi_example\"")
    private val paid = pending.replace("PENDING","PAID").replace("PaidAt\":null","PaidAt\":\"2026-12-20T12:00:00Z\"")
    private val payable = pending.dropLast(1) + ""","clientSecret":"pi_example_secret_synthetic","publishableKey":"pk_test_synthetic"}"""
    private fun api(server: MockWebServer) = AppraisalPaymentApi.createForLoopbackTest(
        Retrofit.Builder().baseUrl(server.url("/api/")).client(OkHttpClient()).build()
    )

    @Test fun exactGetAndBodylessPostsUseBearerAndTrustedId() = runBlocking {
        MockWebServer().use { server ->
            val api = api(server)
            val cases = listOf(
                Triple(AppraisalPaymentOperation.STATUS, "GET", quote),
                Triple(AppraisalPaymentOperation.INITIATE, "POST", payable),
                Triple(AppraisalPaymentOperation.VERIFY, "POST", paid),
            )
            for ((operation, method, json) in cases) {
                server.enqueue(MockResponse().setResponseCode(200).setBody(json))
                val result = api.execute(bearer, id, operation) as AppraisalPaymentOutcome.Accepted
                assertEquals(operation == AppraisalPaymentOperation.INITIATE, result.checkout != null)
                assertEquals(operation == AppraisalPaymentOperation.VERIFY, result.snapshot.status == "PAID")
                val request = server.takeRequest(1, TimeUnit.SECONDS)!!
                assertEquals(method, request.method)
                val suffix = if (operation == AppraisalPaymentOperation.VERIFY) "/verify" else ""
                assertEquals("/api/applications/$id/appraisal-payment$suffix", request.path)
                assertEquals(listOf(bearer), request.headers.values("Authorization"))
                assertEquals("no-store", request.getHeader("Cache-Control"))
                assertEquals(0L, request.bodySize)
            }
        }
    }

    @Test fun errorsAndRetryAfterNeverReplayMutation() = runBlocking {
        MockWebServer().use { server ->
            val api = api(server)
            for (code in listOf(401, 403, 404, 409, 422, 502, 503)) {
                server.enqueue(MockResponse().setResponseCode(code).addHeader("Retry-After", "0").setBody(paid))
                assertEquals(AppraisalPaymentOutcome.Http(code),
                    api.execute(bearer, id, AppraisalPaymentOperation.INITIATE))
                assertNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))
            }
        }
    }

    @Test fun redirectNeverDispatchesSecondRequest() = runBlocking {
        MockWebServer().use { server ->
            val api = api(server)
            server.enqueue(MockResponse().setResponseCode(307).addHeader("Location", server.url("/other")))
            assertEquals(AppraisalPaymentOutcome.Http(307), api.execute(bearer, id, AppraisalPaymentOperation.INITIATE))
            assertNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))
        }
    }

    @Test fun invalidIdIsRejectedBeforeNetwork() = runBlocking {
        MockWebServer().use { server ->
            val api = api(server)
            try {
                api.execute(bearer, "../different", AppraisalPaymentOperation.STATUS)
                fail("Expected invalid route")
            } catch (_: IllegalArgumentException) {
                assertEquals(0, server.requestCount)
            }
        }
    }

    @Test fun malformedOrOversizedSuccessNeverConfirms() = runBlocking {
        MockWebServer().use { server ->
            val api = api(server)
            for (json in listOf(paid.replace(id,"different"), paid + " ".repeat(65537), payable)) {
                server.enqueue(MockResponse().setResponseCode(200).setBody(json))
                assertEquals(AppraisalPaymentOutcome.Unconfirmed, api.execute(bearer, id, AppraisalPaymentOperation.VERIFY))
            }
            assertEquals(3, server.requestCount)
        }
    }
}
