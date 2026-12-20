package com.mortgee.al_mobile.di

import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.session.SessionKey
import java.net.InetAddress
import okhttp3.HttpUrl
import com.mortgee.al_mobile.data.network.PrivateRequestInterceptor
import com.mortgee.al_mobile.data.network.PropertyValuationApi
import com.mortgee.al_mobile.data.network.PropertyValuationRequestDto
import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class PropertyValuationModuleTest {

    private val sampleRequest = PropertyValuationRequestDto(
        "Kilkenny",
        120.5,
        3,
        2,
        2005,
        "SEMI_DETACHED",
        "B2",
    )

    @Test
    fun estimate_doesNotReplayOn503WithRetryAfterZero() = runBlocking {
        val server = MockWebServer()
        server.start(InetAddress.getLoopbackAddress(), 0)
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(503)
                    .addHeader("Retry-After", "0")
                    .setBody("""{"error":"service_unavailable"}"""),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"model":"rf","prediction":350000}"""),
            )

            val api = createLoopbackApi(server)
            val response = api.estimate("Bearer test-token", sampleRequest)
            response.body()?.close()
            response.errorBody()?.close()

            assertEquals(503, response.code())
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun estimate_doesNotFollow307RedirectToSecondServer() = runBlocking {
        val primaryServer = MockWebServer()
        val redirectServer = MockWebServer()
        primaryServer.start(InetAddress.getLoopbackAddress(), 0)
        redirectServer.start(InetAddress.getLoopbackAddress(), 0)
        try {
            redirectServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"model":"rf","prediction":999999}"""),
            )
            primaryServer.enqueue(
                MockResponse()
                    .setResponseCode(307)
                    .addHeader(
                        "Location",
                        redirectServer.url("/property-valuations").toString(),
                    ),
            )

            val api = createLoopbackApi(primaryServer)
            val response = api.estimate("Bearer test-token", sampleRequest)
            response.body()?.close()
            response.errorBody()?.close()

            assertEquals(307, response.code())
            assertEquals(1, primaryServer.requestCount)
            assertEquals(0, redirectServer.requestCount)
        } finally {
            primaryServer.shutdown()
            redirectServer.shutdown()
        }
    }

    @Test
    fun valuationHttpClient_enforcesNoRedirectsNoRetriesAndScopedTimeouts() {
        val baseClient = NetworkModule.provideOkHttpClient(
            PrivateRequestInterceptor(FakePrivateTokenSeam(null)),
        )
        val scopedClient = valuationHttpClient(baseClient)

        assertFalse(scopedClient.followRedirects)
        assertFalse(scopedClient.followSslRedirects)
        assertFalse(scopedClient.retryOnConnectionFailure)
        assertSame(Authenticator.NONE, scopedClient.authenticator)
        assertSame(Authenticator.NONE, scopedClient.proxyAuthenticator)
        assertEquals(45_000, scopedClient.readTimeoutMillis)
        assertEquals(60_000, scopedClient.callTimeoutMillis)
        assertTrue(scopedClient.interceptors.size >= baseClient.interceptors.size + 1)
    }

    private fun createLoopbackApi(server: MockWebServer): PropertyValuationApi {
        val baseClient = NetworkModule.provideOkHttpClient(
            PrivateRequestInterceptor(FakePrivateTokenSeam(server.url("/"))),
        )
        val scopedClient = valuationHttpClient(baseClient)
        val retrofit = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(scopedClient)
            .addConverterFactory(MoshiConverterFactory.create(NetworkModule.provideMoshi()))
            .build()
        return retrofit.create(PropertyValuationApi::class.java)
    }
    private class FakePrivateTokenSeam(private val allowedOrigin: HttpUrl?) : PrivateTokenSeam {
        override suspend fun getToken(entryKey: SessionKey?, forceRefresh: Boolean): Result<String> =
            error("Unused synthetic seam")
        override suspend fun <T> executePrivate(
            entryKey: SessionKey?, isMutation: Boolean, block: suspend (token: String) -> T,
        ): Result<T> = error("Unused synthetic seam")
        override fun isAllowedOrigin(url: HttpUrl): Boolean =
            allowedOrigin != null && url.scheme == allowedOrigin.scheme &&
                url.host == allowedOrigin.host && url.port == allowedOrigin.port
        override fun isAllowedOrigin(urlString: String): Boolean = false
    }
}
