package com.mortgee.al_mobile.data.network

import com.mortgee.al_mobile.di.NetworkModule
import java.net.InetAddress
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
        server.start(InetAddress.getLoopbackAddress(), 0)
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
                            "approvalLikelihood": "High",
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
                        rawApprovalLikelihood = "High",
                    ),
                    ApplicationStatusDto(
                        applicationId = "a2",
                        lifecycleStatus = "AI_DELIBERATED",
                        underwriterDecision = "REJECTED",
                    ),
                ),
                response.body(),
            )
            assertEquals(ApprovalLikelihood.HIGH, response.body()?.first()?.approvalLikelihood)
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

    @Test
    fun decodesOptionalApprovalLikelihoodUsingExactWireValues() {
        val adapter = NetworkModule.provideMoshi().adapter(ApplicationStatusDto::class.java)
        fun decode(fields: String): ApplicationStatusDto = requireNotNull(
            adapter.fromJson(
                """{"applicationId":"a1","lifecycleStatus":"AI_DELIBERATED","underwriterDecision":"APPROVED","estimatedLTV":80.5,"DTI":31.2$fields}""",
            ),
        )

        val supported = listOf(
            "High" to ApprovalLikelihood.HIGH,
            "Medium" to ApprovalLikelihood.MEDIUM,
            "Low" to ApprovalLikelihood.LOW,
        )
        for ((wireValue, expected) in supported) {
            val row = decode(",\"approvalLikelihood\":\"$wireValue\"")
            assertEquals(expected, row.approvalLikelihood)
            assertEquals("a1", row.applicationId)
            assertEquals("AI_DELIBERATED", row.lifecycleStatus)
            assertEquals("APPROVED", row.underwriterDecision)
            assertEquals(80.5, row.estimatedLtv)
            assertEquals(31.2, row.dti)
        }

        val unavailableCases = listOf(
            "",
            ",\"approvalLikelihood\":null",
            ",\"approval_likelihood\":\"High\"",
            ",\"ApprovalLikelihood\":\"High\"",
            ",\"approvalLikelihood\":\"high\"",
            ",\"approvalLikelihood\":\"HIGH\"",
            ",\"approvalLikelihood\":\"medium\"",
            ",\"approvalLikelihood\":\"low\"",
            ",\"approvalLikelihood\":\" High \"",
            ",\"approvalLikelihood\":\"High \"",
            ",\"approvalLikelihood\":\" High\"",
            ",\"approvalLikelihood\":\"\"",
            ",\"approvalLikelihood\":\"Unknown\"",
            ",\"approvalLikelihood\":true",
            ",\"approvalLikelihood\":false",
            ",\"approvalLikelihood\":1",
            ",\"approvalLikelihood\":0.85",
            ",\"approvalLikelihood\":[\"High\"]",
            ",\"approvalLikelihood\":[]",
            ",\"approvalLikelihood\":{\"value\":\"High\"}",
            ",\"approvalLikelihood\":{}",
        )
        for (fields in unavailableCases) {
            val row = decode(fields)
            assertNull(row.approvalLikelihood)
            assertEquals("a1", row.applicationId)
            assertEquals("AI_DELIBERATED", row.lifecycleStatus)
            assertEquals("APPROVED", row.underwriterDecision)
            assertEquals(80.5, row.estimatedLtv)
            assertEquals(31.2, row.dti)
        }
    }

    @Test
    fun listWireDecodesApprovalLikelihoodAndPreservesRowsOnMalformedValues() = runTest {
        val server = MockWebServer()
        server.start(InetAddress.getLoopbackAddress(), 0)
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
                            "lifecycleStatus": "AI_DELIBERATED",
                            "underwriterDecision": "APPROVED",
                            "estimatedLTV": 82.5,
                            "DTI": 34.0,
                            "approvalLikelihood": "High"
                          },
                          {
                            "applicationId": "a2",
                            "lifecycleStatus": "UNDER_REVIEW",
                            "estimatedLTV": 91.0,
                            "DTI": 41.5,
                            "approvalLikelihood": "Medium"
                          },
                          {
                            "applicationId": "a3",
                            "lifecycleStatus": "AI_DELIBERATED",
                            "underwriterDecision": "REJECTED",
                            "estimatedLTV": 108.8,
                            "DTI": 48.2,
                            "approvalLikelihood": "Low"
                          },
                          {
                            "applicationId": "a4",
                            "lifecycleStatus": "APPLIED",
                            "estimatedLTV": 75.0,
                            "DTI": 29.0
                          },
                          {
                            "applicationId": "a5",
                            "lifecycleStatus": "APPLIED",
                            "estimatedLTV": 78.0,
                            "DTI": 30.5,
                            "approvalLikelihood": null
                          },
                          {
                            "applicationId": "a6",
                            "lifecycleStatus": "APPLIED",
                            "estimatedLTV": 80.0,
                            "DTI": 32.0,
                            "approvalLikelihood": "high"
                          },
                          {
                            "applicationId": "a7",
                            "lifecycleStatus": "APPLIED",
                            "estimatedLTV": 81.0,
                            "DTI": 33.0,
                            "approvalLikelihood": " Medium "
                          },
                          {
                            "applicationId": "a8",
                            "lifecycleStatus": "APPLIED",
                            "estimatedLTV": 83.0,
                            "DTI": 35.0,
                            "approvalLikelihood": true
                          },
                          {
                            "applicationId": "a9",
                            "lifecycleStatus": "APPLIED",
                            "estimatedLTV": 84.0,
                            "DTI": 36.0,
                            "approvalLikelihood": 0.9
                          },
                          {
                            "applicationId": "a10",
                            "lifecycleStatus": "APPLIED",
                            "estimatedLTV": 85.0,
                            "DTI": 37.0,
                            "approvalLikelihood": ["High"]
                          },
                          {
                            "applicationId": "a11",
                            "lifecycleStatus": "APPLIED",
                            "estimatedLTV": 86.0,
                            "DTI": 38.0,
                            "approvalLikelihood": {"tier": "High"}
                          }
                        ]
                        """.trimIndent(),
                    ),
            )

            val response = api.list("Bearer fixture-token")

            assertEquals(200, response.code())
            val rows = requireNotNull(response.body())
            assertEquals(11, rows.size)

            assertEquals("a1", rows[0].applicationId)
            assertEquals("AI_DELIBERATED", rows[0].lifecycleStatus)
            assertEquals("APPROVED", rows[0].underwriterDecision)
            assertEquals(82.5, rows[0].estimatedLtv)
            assertEquals(34.0, rows[0].dti)
            assertEquals(ApprovalLikelihood.HIGH, rows[0].approvalLikelihood)

            assertEquals("a2", rows[1].applicationId)
            assertEquals("UNDER_REVIEW", rows[1].lifecycleStatus)
            assertNull(rows[1].underwriterDecision)
            assertEquals(91.0, rows[1].estimatedLtv)
            assertEquals(41.5, rows[1].dti)
            assertEquals(ApprovalLikelihood.MEDIUM, rows[1].approvalLikelihood)

            assertEquals("a3", rows[2].applicationId)
            assertEquals("AI_DELIBERATED", rows[2].lifecycleStatus)
            assertEquals("REJECTED", rows[2].underwriterDecision)
            assertEquals(108.8, rows[2].estimatedLtv)
            assertEquals(48.2, rows[2].dti)
            assertEquals(ApprovalLikelihood.LOW, rows[2].approvalLikelihood)

            val expectedUnavailable = listOf(
                Triple("a4", 75.0, 29.0),
                Triple("a5", 78.0, 30.5),
                Triple("a6", 80.0, 32.0),
                Triple("a7", 81.0, 33.0),
                Triple("a8", 83.0, 35.0),
                Triple("a9", 84.0, 36.0),
                Triple("a10", 85.0, 37.0),
                Triple("a11", 86.0, 38.0),
            )
            for ((offset, expected) in expectedUnavailable.withIndex()) {
                val row = rows[offset + 3]
                assertEquals(expected.first, row.applicationId)
                assertEquals("APPLIED", row.lifecycleStatus)
                assertNull(row.underwriterDecision)
                assertEquals(expected.second, row.estimatedLtv)
                assertEquals(expected.third, row.dti)
                assertNull(row.approvalLikelihood)
            }

            assertEquals(1, server.requestCount)
            val recorded = server.takeRequest()
            assertEquals("GET", recorded.method)
            assertEquals("/applications", recorded.path)
            assertEquals("Bearer fixture-token", recorded.getHeader("Authorization"))
        } finally {
            server.shutdown()
        }
    }
}
