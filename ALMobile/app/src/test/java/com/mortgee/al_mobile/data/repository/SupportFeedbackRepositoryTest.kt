package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.PrivateTokenException
import com.mortgee.al_mobile.data.network.PrivateTokenSeam
import com.mortgee.al_mobile.data.network.SupportFeedbackApi
import com.mortgee.al_mobile.data.network.SupportFeedbackResult
import com.mortgee.al_mobile.data.network.SupportRequestCreateDto
import com.mortgee.al_mobile.data.network.SupportRequestReceiptDto
import com.mortgee.al_mobile.data.network.mapSupportRequestOutcome
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.di.NetworkModule
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException

class SupportFeedbackRepositoryTest {
    private val key = SessionKey("synthetic", 1)
    private val active = SessionState.Authenticated(key, key.uid, "a@example.invalid", BackendRole.BORROWER)
    private val sessions = MutableStateFlow<SessionState>(active)
    private val request = SupportRequestCreateDto("Help", "Example")
    private val moshi = NetworkModule.provideMoshi()
    private val json = """{"requestId":"req_1","status":"SUBMITTED","createdAt":"2026-12-19T10:00:00Z"}"""
    private var calls = 0
    private var executions = 0
    private var beforeDispatch = {}
    private var afterResponse = {}
    private var failure: Throwable? = null

    private val seam = object : PrivateTokenSeam {
        override suspend fun <T> executePrivate(
            entryKey: SessionKey?, isMutation: Boolean, block: suspend (String) -> T,
        ): Result<T> {
            executions++
            assertEquals(key, entryKey)
            assertTrue(isMutation)
            beforeDispatch()
            return runCatching { block("fixture") }.also {
                failure = it.exceptionOrNull()
                afterResponse()
            }
        }

        override suspend fun getToken(entryKey: SessionKey?, forceRefresh: Boolean): Result<String> =
            error("Unexpected token request")
        override fun isAllowedOrigin(url: HttpUrl) = false
        override fun isAllowedOrigin(urlString: String) = false
    }

    private fun response(code: Int? = 201, body: String? = json) =
        SupportFeedbackResult(code, mapSupportRequestOutcome(moshi, code, body))

    private suspend fun submit(reply: suspend () -> SupportFeedbackResult = { response() }): SupportSubmitResult {
        val api = SupportFeedbackApi { bearer, dto ->
            calls++
            assertEquals("Bearer fixture", bearer)
            assertSame(request, dto)
            reply()
        }
        return SupportFeedbackRepository(api, seam, sessions).submit(key, request)
    }

    @Test
    fun oneMutationReturnsVerifiedReceiptForCapturedOwner() = runTest {
        assertEquals(
            SupportSubmitResult.Submitted(key, SupportRequestReceiptDto("req_1", "SUBMITTED", "2026-12-19T10:00:00Z")),
            submit(),
        )
        assertEquals(1, executions)
        assertEquals(1, calls)
    }

    @Test
    fun unauthorizedReachesSeamAsTyped401AndDoesNotReplayAfterInvalidation() = runTest {
        afterResponse = { sessions.value = SessionState.SignedOut }
        assertEquals(SupportSubmitResult.Denied, submit { response(401) })
        assertEquals(401, (failure as HttpException).code())
        assertEquals(1, calls)
        assertEquals(1, executions)
    }

    @Test
    fun definitiveAndAmbiguousRepliesAreDistinctAndNeverReplayed() = runTest {
        assertEquals(SupportSubmitResult.Invalid, submit { response(422) })
        assertEquals(SupportSubmitResult.Denied, submit { response(403) })
        assertEquals(SupportSubmitResult.Unknown, submit { response(503) })
        assertEquals(SupportSubmitResult.Unknown, submit { response(null, null) })
        assertEquals(SupportSubmitResult.Unknown, submit { response(201, "{}") })
        assertEquals(SupportSubmitResult.Unknown, submit { response().copy(code = 200) })
        assertEquals(SupportSubmitResult.Unknown, submit { throw IOException() })
        assertEquals(7, executions)
        assertEquals(7, calls)
    }

    @Test
    fun rejectsMissingForeignOrInconsistentOwnerBeforeTokenAcquisition() = runTest {
        for (invalid in listOf(
            SessionState.SignedOut, active.copy(role = BackendRole.BROKER),
            active.copy(uid = "different"), active.copy(key = key.copy(generation = 2)),
        )) {
            sessions.value = invalid
            assertEquals(SupportSubmitResult.Stale, submit())
        }
        assertEquals(0, executions)
        assertEquals(0, calls)
    }

    @Test
    fun switchDuringTokenAcquisitionPreventsDispatch() = runTest {
        beforeDispatch = { sessions.value = active.copy(key = key.copy(generation = 2)) }
        assertEquals(SupportSubmitResult.Stale, submit())
        assertEquals(0, calls)
    }

    @Test
    fun lateSuccessOr401CannotPublishOrInvalidateAnotherBorrower() = runTest {
        for (code in listOf(201, 401)) {
            sessions.value = active
            val started = CompletableDeferred<Unit>()
            val reply = CompletableDeferred<SupportFeedbackResult>()
            val pending = async { submit { started.complete(Unit); reply.await() } }
            started.await()
            sessions.value = active.copy(key = SessionKey("other", 2), uid = "other")
            reply.complete(response(code))
            assertEquals(SupportSubmitResult.Stale, pending.await())
            assertEquals(null, failure)
        }
        assertEquals(2, calls)
    }

    @Test
    fun reauthenticationBeforeSeamReturnsDropsVerifiedReceipt() = runTest {
        afterResponse = { sessions.value = active.copy(key = key.copy(generation = 2)) }
        assertEquals(SupportSubmitResult.Stale, submit())
        assertEquals(1, calls)
    }

    @Test
    fun cancellationIsPropagatedEvenWhenReturnedAsFailure() = runTest {
        val cancelled = CancellationException("fixture")
        assertSame(cancelled, runCatching { submit { throw cancelled } }.exceptionOrNull())
        assertSame(cancelled, runCatching {
            submit { throw PrivateTokenException.TokenFetchFailed(cancelled) }
        }.exceptionOrNull())
        val started = CompletableDeferred<Unit>()
        val pending = async { submit { started.complete(Unit); awaitCancellation() } }
        started.await()
        pending.cancel()
        pending.join()
        assertTrue(pending.isCancelled)
        assertEquals(3, calls)
    }
}
