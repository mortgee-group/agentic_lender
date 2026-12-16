package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.network.ApiClient
import com.mortgee.al_mobile.data.network.ApplicationStatusDto
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.di.NetworkModule
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class ApplicationStatusRepositoryTest {

    private val moshi = NetworkModule.provideMoshi()
    private val key = SessionKey(uid = "fixture-uid", generation = 7L)

    @Test
    fun listEmptyArray200SucceedsAndForwardsSessionKeyAndBearer() = runTest {
        withMockServer { server, apiClient ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("[]"),
            )

            val seam = RecordingPrivateTokenSeam(token = "fixture-token")
            val repository = ApplicationStatusRepository(apiClient, seam)

            val result = repository.list(key)

            assertTrue(result.isSuccess)
            assertEquals(emptyList<ApplicationStatusDto>(), result.getOrThrow())
            assertEquals(key, seam.recordedKey)
            assertEquals(false, seam.recordedIsMutation)
            assertEquals(1, seam.executeCount)
            assertEquals(1, server.requestCount)

            val recorded = server.takeRequest()
            assertEquals("GET", recorded.method)
            assertEquals("/applications", recorded.path)
            assertEquals("Bearer fixture-token", recorded.getHeader("Authorization"))
            assertEquals(1, recorded.headers.values("Authorization").size)
        }
    }

    @Test
    fun listHttp401ArrivesAtSeamAsHttpException() = runTest {
        withMockServer { server, apiClient ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(401)
                    .setBody("""{"detail":"Unauthorized"}"""),
            )

            val seam = RecordingPrivateTokenSeam(token = "fixture-token")
            val repository = ApplicationStatusRepository(apiClient, seam)

            val result = repository.list(key)

            assertTrue(result.isFailure)
            assertEquals(key, seam.recordedKey)
            assertEquals(false, seam.recordedIsMutation)
            assertEquals(1, seam.executeCount)

            val thrownToSeam = seam.caughtBlockException
            assertNotNull(thrownToSeam)
            assertTrue(thrownToSeam is HttpException)
            assertEquals(401, (thrownToSeam as HttpException).code())
            assertTrue(result.exceptionOrNull() is HttpException)
            assertEquals(401, (result.exceptionOrNull() as HttpException).code())

            val recorded = server.takeRequest()
            assertEquals("GET", recorded.method)
            assertEquals("/applications", recorded.path)
            assertEquals("Bearer fixture-token", recorded.getHeader("Authorization"))
        }
    }

    @Test
    fun listHttpSuccessWithMissingBodyFailsWithIOException() = runTest {
        withMockServer { server, apiClient ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(204),
            )

            val seam = RecordingPrivateTokenSeam(token = "fixture-token")
            val repository = ApplicationStatusRepository(apiClient, seam)

            val result = repository.list(key)

            assertTrue(result.isFailure)
            assertEquals(key, seam.recordedKey)
            assertEquals(false, seam.recordedIsMutation)
            assertTrue(seam.caughtBlockException is IOException)
            assertTrue(result.exceptionOrNull() is IOException)
        }
    }

    private suspend fun withMockServer(block: suspend (MockWebServer, ApiClient) -> Unit) {
        val server = MockWebServer()
        server.start()
        try {
            val retrofit = Retrofit.Builder()
                .baseUrl(server.url("/"))
                .addConverterFactory(MoshiConverterFactory.create(moshi))
                .build()
            block(server, ApiClient(retrofit))
        } finally {
            server.shutdown()
        }
    }

    private class RecordingPrivateTokenSeam(
        private val token: String = "fixture-token",
    ) : PrivateTokenSeam {
        var recordedKey: SessionKey? = null
        var recordedIsMutation: Boolean? = null
        var executeCount: Int = 0
        var caughtBlockException: Throwable? = null

        override suspend fun <T> executePrivate(
            entryKey: SessionKey?,
            isMutation: Boolean,
            block: suspend (token: String) -> T,
        ): Result<T> {
            executeCount++
            recordedKey = entryKey
            recordedIsMutation = isMutation
            return try {
                Result.success(block(token))
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                caughtBlockException = t
                Result.failure(t)
            }
        }

        override suspend fun getToken(entryKey: SessionKey?, forceRefresh: Boolean): Result<String> =
            error("unused")

        override fun isAllowedOrigin(url: HttpUrl): Boolean =
            error("unused")

        override fun isAllowedOrigin(urlString: String): Boolean =
            error("unused")
    }
}
