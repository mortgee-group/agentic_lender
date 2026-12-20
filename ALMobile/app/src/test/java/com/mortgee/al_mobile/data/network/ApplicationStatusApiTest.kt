package com.mortgee.al_mobile.data.network

import com.mortgee.al_mobile.di.NetworkModule
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class ApplicationStatusApiTest {

    @Test
    fun listWire() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val moshi = NetworkModule.provideMoshi()
            val api = Retrofit.Builder()
                .baseUrl(server.url("/"))
                .addConverterFactory(MoshiConverterFactory.create(moshi))
                .build()
                .create(ApplicationStatusApi::class.java)

            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        [
                          {
                            "applicationId": "a1",
                            "lifecycleStatus": "APPLIED",
                            "borrowerId": "fixture-borrower",
                            "sellerAskingPrice": 350000.0,
                            "unrelatedField": {"nested": true}
                          },
                          {
                            "applicationId": "a2",
                            "lifecycleStatus": "AI_DELIBERATED",
                            "underwriterDecision": "REJECTED",
                            "requestedMortgageTerm": 30,
                            "extraList": [1, 2, 3]
                          }
                        ]
                        """.trimIndent(),
                    ),
            )

            val response = api.list("Bearer fixture-token")

            assertEquals(200, response.code())
            assertEquals(
                listOf(
                    ApplicationStatusDto(
                        applicationId = "a1",
                        lifecycleStatus = "APPLIED",
                        underwriterDecision = null,
                        rawBorrowerId = "fixture-borrower",
                    ),
                    ApplicationStatusDto(
                        applicationId = "a2",
                        lifecycleStatus = "AI_DELIBERATED",
                        underwriterDecision = "REJECTED",
                    ),
                ),
                response.body(),
            )
            assertEquals(1, server.requestCount)

            val recorded = server.takeRequest()
            assertEquals("GET", recorded.method)
            assertEquals("/applications", recorded.path)
            assertEquals("Bearer fixture-token", recorded.getHeader("Authorization"))
            assertEquals(1, recorded.headers.values("Authorization").size)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun decodesOptionalRatiosUsingExactWireNames() {
        val adapter = NetworkModule.provideMoshi().adapter(ApplicationStatusDto::class.java)
        fun decode(fields: String): ApplicationStatusDto = requireNotNull(
            adapter.fromJson("""{"applicationId":"a1","lifecycleStatus":"APPLIED"$fields}"""),
        )

        val ratios = decode(""","estimatedLTV":108.8,"DTI":36.5""")
        assertEquals(108.8, ratios.estimatedLtv)
        assertEquals(36.5, ratios.dti)

        val zero = decode(""","estimatedLTV":0,"DTI":0""")
        assertEquals(0.0, zero.estimatedLtv)
        assertEquals(0.0, zero.dti)

        for (fields in listOf("", ""","estimatedLTV":null,"DTI":null""", ""","estimatedLtv":42,"dti":25""")) {
            val row = decode(fields)
            assertNull(row.estimatedLtv)
            assertNull(row.dti)
        }
    }
}
