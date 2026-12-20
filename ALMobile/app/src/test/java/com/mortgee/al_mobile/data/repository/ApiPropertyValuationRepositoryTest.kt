package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.network.PrivateTokenException.NoActiveSession
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.network.PropertyValuationApi
import com.mortgee.al_mobile.data.network.PropertyValuationRequestDto
import com.mortgee.al_mobile.data.network.PrivateTokenException.StaleSession
import com.mortgee.al_mobile.data.network.PrivateTokenException.TokenFetchFailed
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.session.SessionAttempt
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.di.NetworkModule
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class ApiPropertyValuationRepositoryTest {
    private val moshi = NetworkModule.provideMoshi()
    private val key = SessionKey(uid = "uid-1", generation = 1L)
    private val request = sampleRequest()

    @Test
    fun success_passesBearerAndRequest_closesBody_andReturnsOwnerAndEstimate() = runTest {
        val owner = FakeSessionOwner(authState(key))
        val seam = FakePrivateTokenSeam(token = "tok-123")
        val body = TrackingResponseBody("""{"model":"rf","prediction":325000.5}""")
        var capturedBearer: String? = null
        var capturedRequest: PropertyValuationRequestDto? = null
        var apiCalls = 0
        val repo = ApiPropertyValuationRepository(
            api = PropertyValuationApi { bearer, req ->
                apiCalls += 1
                capturedBearer = bearer
                capturedRequest = req
                Response.success<ResponseBody>(body)
            },
            seam = seam,
            sessionOwner = owner,
            moshi = moshi,
        )

        val result = repo.estimate(key, request)

        assertEquals(PropertyValuationResult.Success(key, 325000.5), result)
        assertEquals("Bearer tok-123", capturedBearer)
        assertSame(request, capturedRequest)
        assertEquals(1, seam.executeCalls)
        assertEquals(key, seam.lastEntryKey)
        assertEquals(true, seam.lastIsMutation)
        assertEquals(1, apiCalls)
        assertTrue(body.closed)
    }

    @Test
    fun http401_propagatesHttpExceptionToSeam_closesErrorBody_noReplay_mapsUnauthenticatedEvenIfInvalidated() = runTest {
        val owner = FakeSessionOwner(authState(key))
        val seam = FakePrivateTokenSeam(onException = { err ->
            if (err is HttpException && err.code() == 401) {
                owner.mutableState.value = SessionState.SignedOut
            }
        })
        val errBody = TrackingResponseBody("""{"detail":"unauthorized"}""")
        var apiCalls = 0
        val repo = ApiPropertyValuationRepository(
            api = PropertyValuationApi { _, _ ->
                apiCalls += 1
                Response.error(401, errBody)
            },
            seam = seam,
            sessionOwner = owner,
            moshi = moshi,
        )

        val result = repo.estimate(key, request)

        assertEquals(PropertyValuationResult.Unauthenticated, result)
        assertEquals(1, seam.executeCalls)
        assertEquals(1, apiCalls)
        assertEquals(1, seam.caughtExceptions.size)
        assertEquals(401, (seam.caughtExceptions.single() as HttpException).code())
        assertTrue(errBody.closed)
    }

    @Test
    fun httpErrorCodes_andUnexpected2xx_andMalformed200_mapCorrectly() = runTest {
        val cases = listOf(
            Response.error<ResponseBody>(403, "{}".toResponseBody()) to PropertyValuationResult.Denied,
            Response.error<ResponseBody>(422, "{}".toResponseBody()) to PropertyValuationResult.Invalid,
            Response.error<ResponseBody>(502, "{}".toResponseBody()) to PropertyValuationResult.Retryable,
            Response.error<ResponseBody>(503, "{}".toResponseBody()) to PropertyValuationResult.Retryable,
            Response.error<ResponseBody>(500, "{}".toResponseBody()) to PropertyValuationResult.Unavailable,
            Response.success<ResponseBody>(201, """{"model":"rf","prediction":100.0}""".toResponseBody()) to PropertyValuationResult.Unavailable,
            Response.success<ResponseBody>("""{"model":"other","prediction":-5.0}""".toResponseBody()) to PropertyValuationResult.Unavailable,
            Response.success<ResponseBody>("not-json".toResponseBody()) to PropertyValuationResult.Unavailable,
        )
        for ((response, expected) in cases) {
            val repo = ApiPropertyValuationRepository(
                api = PropertyValuationApi { _, _ -> response },
                seam = FakePrivateTokenSeam(),
                sessionOwner = FakeSessionOwner(authState(key)),
                moshi = moshi,
            )
            assertEquals(expected, repo.estimate(key, request))
        }
    }

    @Test
    fun ioException_andTokenSeamFailures_mapCorrectly() = runTest {
        val ioRepo = ApiPropertyValuationRepository(
            api = PropertyValuationApi { _, _ -> throw IOException("net") },
            seam = FakePrivateTokenSeam(),
            sessionOwner = FakeSessionOwner(authState(key)),
            moshi = moshi,
        )
        assertEquals(PropertyValuationResult.Retryable, ioRepo.estimate(key, request))

        val seamCases = listOf(
            TokenFetchFailed(IOException("offline")) to PropertyValuationResult.Retryable,
            TokenFetchFailed(IllegalStateException("bad")) to PropertyValuationResult.Unauthenticated,
            NoActiveSession() to PropertyValuationResult.Unauthenticated,
            StaleSession(key, key.copy(generation = 2L)) to PropertyValuationResult.Stale,
        )
        for ((err, expected) in seamCases) {
            val repo = ApiPropertyValuationRepository(
                api = PropertyValuationApi { _, _ -> throw AssertionError("should not call api") },
                seam = FakePrivateTokenSeam(forcedFailure = err),
                sessionOwner = FakeSessionOwner(authState(key)),
                moshi = moshi,
            )
            assertEquals(expected, repo.estimate(key, request))
        }
    }

    @Test
    fun entryGuards_blockDispatchWhenSignedOut_wrongKey_orNonBorrower() = runTest {
        val nonBorrower = BackendRole.entries.first { it != BackendRole.BORROWER }
        val cases = listOf(
            SessionState.SignedOut to PropertyValuationResult.Unauthenticated,
            authState(key.copy(generation = 2L)) to PropertyValuationResult.Stale,
            authState(key, role = nonBorrower) to PropertyValuationResult.Denied,
        )
        for ((state, expected) in cases) {
            val seam = FakePrivateTokenSeam()
            var apiCalls = 0
            val repo = ApiPropertyValuationRepository(
                api = PropertyValuationApi { _, _ ->
                    apiCalls += 1
                    Response.success("""{"model":"rf","prediction":100.0}""".toResponseBody())
                },
                seam = seam,
                sessionOwner = FakeSessionOwner(state),
                moshi = moshi,
            )
            assertEquals(expected, repo.estimate(key, request))
            assertEquals(0, seam.executeCalls)
            assertEquals(0, apiCalls)
        }
    }

    @Test
    fun staleBeforeDispatch_skipsApi_andInFlightGenerationChange_returnsStaleWithoutEstimate() = runTest {
        val owner1 = FakeSessionOwner(authState(key))
        var apiCalls1 = 0
        val seam1 = FakePrivateTokenSeam(beforeBlock = {
            owner1.mutableState.value = authState(key.copy(generation = 2L))
        })
        val repo1 = ApiPropertyValuationRepository(
            api = PropertyValuationApi { _, _ ->
                apiCalls1 += 1
                Response.success("""{"model":"rf","prediction":100.0}""".toResponseBody())
            },
            seam = seam1,
            sessionOwner = owner1,
            moshi = moshi,
        )
        assertEquals(PropertyValuationResult.Stale, repo1.estimate(key, request))
        assertEquals(1, seam1.executeCalls)
        assertEquals(0, apiCalls1)

        val owner2 = FakeSessionOwner(authState(key))
        var apiCalls2 = 0
        val repo2 = ApiPropertyValuationRepository(
            api = PropertyValuationApi { _, _ ->
                apiCalls2 += 1
                owner2.mutableState.value = authState(key.copy(generation = 2L))
                Response.success("""{"model":"rf","prediction":250000.0}""".toResponseBody())
            },
            seam = FakePrivateTokenSeam(),
            sessionOwner = owner2,
            moshi = moshi,
        )
        assertEquals(PropertyValuationResult.Stale, repo2.estimate(key, request))
        assertEquals(1, apiCalls2)
    }

    @Test
    fun cancellationWrappedBySeam_isRethrown() = runTest {
        val repo = ApiPropertyValuationRepository(
            api = PropertyValuationApi { _, _ -> throw CancellationException("cancelled") },
            seam = FakePrivateTokenSeam(),
            sessionOwner = FakeSessionOwner(authState(key)),
            moshi = moshi,
        )
        try {
            repo.estimate(key, request)
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // expected
        }
    }

    @Test
    fun signedOutDuringResponse_retiresEstimateAndClosesBody() = runTest {
        val owner = FakeSessionOwner(authState(key))
        val body = TrackingResponseBody("""{"model":"rf","prediction":250000.0}""")
        val repo = ApiPropertyValuationRepository(
            api = PropertyValuationApi { _, _ ->
                owner.mutableState.value = SessionState.SignedOut
                Response.success<ResponseBody>(body)
            },
            seam = FakePrivateTokenSeam(),
            sessionOwner = owner,
            moshi = moshi,
        )
        assertEquals(PropertyValuationResult.Stale, repo.estimate(key, request))
        assertTrue(body.closed)
    }

    private fun authState(k: SessionKey, role: BackendRole = BackendRole.BORROWER) =
        SessionState.Authenticated(key = k, uid = k.uid, email = "u@test.com", role = role)

    private fun sampleRequest() = PropertyValuationRequestDto(
        county = "Kilkenny", floorArea = 120.5, bedrooms = 3, bathrooms = 2,
        yearBuilt = 2005, propertyType = "SEMI_DETACHED", berRating = "B2",
    )

    private class TrackingResponseBody(payload: String) : ResponseBody() {
        var closed = false
            private set
        private val bytes = payload.toByteArray()
        override fun contentType(): MediaType = "application/json".toMediaType()
        override fun contentLength(): Long = bytes.size.toLong()
        override fun source(): BufferedSource = Buffer().write(bytes)
        override fun close() {
            closed = true
            super.close()
        }
    }

    private class FakeSessionOwner(initial: SessionState) : SessionOwner {
        val mutableState = MutableStateFlow(initial)
        override val sessionState: StateFlow<SessionState> = mutableState
        override suspend fun startSignInAttempt(): SessionAttempt? = null
        override suspend fun startRestoreAttempt(): SessionAttempt? = null
        override suspend fun commitSession(
            attempt: SessionAttempt,
            uid: String,
            email: String,
            role: BackendRole,
            displayName: String?,
            firstName: String?,
            lastName: String?,
            phoneNumber: String?,
            createdAt: String?,
            updatedAt: String?,
        ): Boolean = false
        override suspend fun invalidateSession(): Boolean {
            mutableState.value = SessionState.SignedOut
            return true
        }
        override suspend fun signOut(): Boolean {
            mutableState.value = SessionState.SignedOut
            return true
        }
        override suspend fun isAttemptCurrent(attempt: SessionAttempt): Boolean = false
        override suspend fun cancelAttempt(attempt: SessionAttempt) = Unit
    }

    private class FakePrivateTokenSeam(
        var token: String = "token-1",
        var forcedFailure: Throwable? = null,
        var beforeBlock: (() -> Unit)? = null,
        var onException: ((Throwable) -> Unit)? = null,
    ) : PrivateTokenSeam {
        var executeCalls = 0
        var lastEntryKey: SessionKey? = null
        var lastIsMutation: Boolean? = null
        val caughtExceptions = mutableListOf<Throwable>()

        override suspend fun getToken(entryKey: SessionKey?, forceRefresh: Boolean): Result<String> =
            forcedFailure?.let { Result.failure(it) } ?: Result.success(token)

        override suspend fun <T> executePrivate(
            entryKey: SessionKey?,
            isMutation: Boolean,
            block: suspend (token: String) -> T,
        ): Result<T> {
            executeCalls += 1
            lastEntryKey = entryKey
            lastIsMutation = isMutation
            forcedFailure?.let { return Result.failure(it) }
            beforeBlock?.invoke()
            return try {
                Result.success(block(token))
            } catch (t: Throwable) {
                caughtExceptions += t
                onException?.invoke(t)
                Result.failure(t)
            }
        }

        override fun isAllowedOrigin(url: HttpUrl): Boolean = true
        override fun isAllowedOrigin(url: String): Boolean = true
    }
}
