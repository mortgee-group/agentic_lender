package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.auth.AuthAdapter
import com.mortgee.al_mobile.data.auth.AuthResult
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ConversationStartApi
import com.mortgee.al_mobile.data.network.ConversationStartRequest
import com.mortgee.al_mobile.data.network.ConversationStartResponse
import com.mortgee.al_mobile.data.network.ConversationType
import com.mortgee.al_mobile.data.network.DefaultPrivateTokenSeam
import com.mortgee.al_mobile.data.session.CompletedSessionStorage
import com.mortgee.al_mobile.data.session.DefaultSessionOwner
import com.mortgee.al_mobile.data.session.SessionKey
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

class ConversationStartRepositoryTest {
    private val refreshes = mutableListOf<Boolean>()
    private var token = Result.success("initial")
    private val auth = object : AuthAdapter {
        override val currentUid: String? get() = error("Unexpected identity lookup")
        override suspend fun signIn(email: String, password: String): AuthResult = error("Unused")
        override suspend fun createAccount(email: String, password: String): AuthResult = error("Unused")
        override suspend fun signOut() = true
        override suspend fun getToken(uid: String, forceRefresh: Boolean): Result<String> {
            assertEquals("fixture", uid)
            refreshes.add(forceRefresh)
            return token
        }
    }
    private val storage = object : CompletedSessionStorage {
        override suspend fun saveCompletedUid(uid: String) = true
        override suspend fun getCompletedUid(): String? = null
        override suspend fun clearCompletedUid() = true
    }
    private val owner = DefaultSessionOwner(storage, auth)
    private val seam = DefaultPrivateTokenSeam(owner, auth, "https://fixture.invalid/")
    private val receipt = ConversationStartResponse(
        conversationId = "CONV-001",
        applicationId = "App 01",
        conversationType = ConversationType.BROKER,
        participantIds = listOf("private"),
        createdAt = "time",
        updatedAt = "time",
        lastMessage = "private",
    )
    private var reply: suspend () -> Response<ConversationStartResponse> = { Response.success(receipt) }
    private var requests = 0
    private var expectedType = ConversationType.BROKER
    private val api = ConversationStartApi { bearer, id, request ->
        requests++
        assertEquals("Bearer initial", bearer)
        assertEquals("App 01", id)
        assertEquals(ConversationStartRequest(expectedType), request)
        reply()
    }
    private fun http(code: Int) = Response.error<ConversationStartResponse>(code, "private".toResponseBody())

    private val repository = ConversationStartRepository(api, seam)

    private suspend fun establish(): SessionKey {
        val attempt = checkNotNull(owner.startSignInAttempt())
        check(owner.commitSession(attempt, "fixture", "fixture@example.invalid", BackendRole.BORROWER))
        return checkNotNull(owner.currentKey)
    }

    private suspend fun assertStart(key: SessionKey?, expected: ConversationStartOutcome, calls: Int = 1) {
        val before = requests
        val outcome = repository.start(key, "App 01", expectedType)
        assertEquals(expected, outcome)
        assertEquals(before + calls, requests)
        assertTrue(refreshes.none { it })
        assertTrue(!outcome.toString().contains("private"))
        assertTrue(!outcome.toString().contains("initial"))
    }

    @Test
    fun returnsOnlyServerIdForMatchingContactType() = runTest {
        val key = establish()
        for (type in listOf(ConversationType.BROKER, ConversationType.UNDERWRITER)) {
            expectedType = type
            reply = { Response.success(receipt.copy(conversationType = type)) }
            assertStart(key, ConversationStartOutcome.Confirmed("CONV-001"))
        }
    }

    @Test
    fun typedUnauthorizedInvalidatesWithoutRefreshOrReplay() = runTest {
        reply = { http(401) }
        assertStart(establish(), ConversationStartOutcome.Denied(401))
        assertEquals(listOf(false), refreshes)
        assertNull(owner.currentKey)
    }

    @Test
    fun hardFailuresPreserveSession() = runTest {
        val key = establish()
        reply = { http(403) }
        assertStart(key, ConversationStartOutcome.Denied(403))
        for (code in listOf(400, 404, 409, 422)) {
            reply = { http(code) }
            assertStart(key, ConversationStartOutcome.Rejected(code))
        }
        assertEquals(key, owner.currentKey)
    }

    @Test
    fun unknownStatusOrLossLeavesStartUnconfirmedWithoutReplay() = runTest {
        val key = establish()
        for (code in listOf(503, 408, 429)) {
            reply = { http(code) }
            assertStart(key, ConversationStartOutcome.Unconfirmed)
        }
        reply = { throw IOException("private") }
        assertStart(key, ConversationStartOutcome.Unconfirmed)
        reply = { throw com.squareup.moshi.JsonDataException("private") }
        assertStart(key, ConversationStartOutcome.Unconfirmed)
    }

    @Test
    fun malformedOrMismatchedReceiptCannotConfirm() = runTest {
        val key = establish()
        for (invalid in listOf(
            receipt.copy(applicationId = "app 01"),
            receipt.copy(applicationId = "App 01 "),
            receipt.copy(conversationType = ConversationType.UNDERWRITER),
            receipt.copy(conversationId = " "),
            receipt.copy(conversationId = ""),
            receipt.copy(conversationId = " CONV-001"),
            receipt.copy(conversationId = "CONV-001\t"),
            receipt.copy(conversationId = "CONV 001"),
            receipt.copy(conversationId = ".."),
            receipt.copy(conversationId = "CONV-001/messages"),
            receipt.copy(conversationId = "CONV-001%2Fmessages"),
            receipt.copy(conversationId = "CONV-001?admin=true"),
            receipt.copy(conversationId = "CÖNV-001"),
        )) {
            reply = { Response.success(invalid) }
            assertStart(key, ConversationStartOutcome.Unconfirmed)
        }
        reply = { Response.success<ConversationStartResponse>(null) }
        assertStart(key, ConversationStartOutcome.Unconfirmed)
        reply = { Response.success(201, receipt) }
        assertStart(key, ConversationStartOutcome.Unconfirmed)
    }

    @Test
    fun missingKeyOldGenerationAndTokenFailureNeverDispatch() = runTest {
        val key = establish()
        assertStart(null, ConversationStartOutcome.NoActiveSession, 0)
        assertEquals(ConversationStartOutcome.InvalidApplicationId, repository.start(key, " ", expectedType))
        assertEquals(0, requests)
        assertTrue(refreshes.isEmpty())
        assertStart(key.copy(generation = key.generation - 1), ConversationStartOutcome.StaleSession, 0)
        token = Result.failure(IOException("private"))
        assertStart(key, ConversationStartOutcome.TokenUnavailable, 0)
        token = Result.success(" ")
        assertStart(key, ConversationStartOutcome.TokenUnavailable, 0)
    }

    @Test
    fun sameUidNewGenerationDiscardsLateReceiptAndUnauthorized() = runTest {
        var key = establish()
        for (result in listOf(Response.success(receipt), http(401))) {
            reply = {
                owner.invalidateSession()
                key = establish()
                result
            }
            assertStart(key, ConversationStartOutcome.Unconfirmed)
            assertEquals(key, owner.currentKey)
        }
    }

    @Test
    fun cancellationPropagatesBeforeAndAfterDispatch() = runTest {
        val key = establish()
        val cancelled = CancellationException("cancelled")
        token = Result.failure(cancelled)
        reply = { throw cancelled }
        for (expectedCalls in 0..1) {
            try {
                repository.start(key, "App 01", expectedType)
                error("Expected cancellation")
            } catch (failure: CancellationException) {
                assertEquals(cancelled, failure)
            }
            assertEquals(expectedCalls, requests)
            token = Result.success("initial")
        }
    }
}
