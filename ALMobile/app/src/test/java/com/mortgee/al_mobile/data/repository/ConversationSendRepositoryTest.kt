package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.auth.AuthAdapter
import com.mortgee.al_mobile.data.auth.AuthResult
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ConversationMessageDto
import com.mortgee.al_mobile.data.network.ConversationSendApi
import com.mortgee.al_mobile.data.network.ConversationSendResult
import com.mortgee.al_mobile.data.network.DefaultPrivateTokenSeam
import com.mortgee.al_mobile.data.session.CompletedSessionStorage
import com.mortgee.al_mobile.data.session.DefaultSessionOwner
import com.mortgee.al_mobile.data.session.SessionKey
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationSendRepositoryTest {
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
    private val receipt = ConversationMessageDto("M1", "C 1", "fixture", "private", "time")
    private var reply: suspend () -> ConversationSendResult = { ConversationSendResult.Created(receipt) }
    private var requests = 0
    private val api = ConversationSendApi { bearer, id, message ->
        requests++
        assertEquals("Bearer initial", bearer)
        assertEquals("C 1", id)
        assertEquals("  private  ", message)
        reply()
    }
    private val repository = ConversationSendRepository(api, seam)

    private suspend fun establish(): SessionKey {
        val attempt = checkNotNull(owner.startSignInAttempt())
        check(owner.commitSession(attempt, "fixture", "fixture@example.invalid", BackendRole.BORROWER))
        return checkNotNull(owner.currentKey)
    }

    private suspend fun assertSend(key: SessionKey?, expected: ConversationSendOutcome, calls: Int = 1) {
        val before = requests
        val draft = "  private  "
        val outcome = repository.send(key, "C 1", draft)
        assertEquals(expected, outcome)
        assertEquals(before + calls, requests)
        assertTrue(refreshes.none { it })
        assertTrue(!outcome.toString().contains("private"))
    }

    @Test
    fun returnsOnlyVerifiedServerIds() = runTest {
        assertSend(establish(), ConversationSendOutcome.Confirmed("C 1", "M1", "fixture"))
    }

    @Test
    fun typedUnauthorizedInvalidatesWithoutRefreshOrReplay() = runTest {
        reply = { ConversationSendResult.Http(401, "private") }
        assertSend(establish(), ConversationSendOutcome.Denied(401))
        assertEquals(listOf(false), refreshes)
        assertNull(owner.currentKey)
    }

    @Test
    fun hardFailuresPreserveSession() = runTest {
        val key = establish()
        reply = { ConversationSendResult.Http(403, "private") }
        assertSend(key, ConversationSendOutcome.Denied(403))
        for (code in listOf(400, 404, 409, 422)) {
            reply = { ConversationSendResult.Http(code, "private") }
            assertSend(key, ConversationSendOutcome.Rejected(code))
        }
        assertEquals(key, owner.currentKey)
    }

    @Test
    fun unknownStatusOrLossLeavesDeliveryUnconfirmedWithoutReplay() = runTest {
        val key = establish()
        for (code in listOf(503, 200, 408, 429)) {
            reply = { ConversationSendResult.Http(code, "private") }
            assertSend(key, ConversationSendOutcome.Unconfirmed)
        }
        reply = { throw IOException("private") }
        assertSend(key, ConversationSendOutcome.Unconfirmed)
        reply = { throw IllegalArgumentException("private") }
        assertSend(key, ConversationSendOutcome.Unconfirmed)
    }

    @Test
    fun malformedOrMismatchedReceiptCannotConfirm() = runTest {
        val key = establish()
        for (invalid in listOf(
            receipt.copy(messageId = " "),
            receipt.copy(senderId = ""),
            receipt.copy(senderId = "Fixture"),
            receipt.copy(conversationId = "C 1 "),
            receipt.copy(conversationId = ""),
        )) {
            reply = { ConversationSendResult.Created(invalid) }
            assertSend(key, ConversationSendOutcome.Unconfirmed)
        }
    }

    @Test
    fun missingKeyOldGenerationAndTokenFailureNeverDispatch() = runTest {
        val key = establish()
        assertSend(null, ConversationSendOutcome.NoActiveSession, 0)
        assertTrue(refreshes.isEmpty())
        assertSend(key.copy(generation = key.generation - 1), ConversationSendOutcome.StaleSession, 0)
        token = Result.failure(IOException("private"))
        assertSend(key, ConversationSendOutcome.TokenUnavailable, 0)
        token = Result.success(" ")
        assertSend(key, ConversationSendOutcome.TokenUnavailable, 0)
    }

    @Test
    fun sameUidNewGenerationDiscardsLateReceiptAndUnauthorized() = runTest {
        var key = establish()
        for (result in listOf(ConversationSendResult.Created(receipt), ConversationSendResult.Http(401, "private"))) {
            reply = {
                owner.invalidateSession()
                key = establish()
                result
            }
            assertSend(key, ConversationSendOutcome.Unconfirmed)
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
                repository.send(key, "C 1", "  private  ")
                error("Expected cancellation")
            } catch (failure: CancellationException) {
                assertEquals(cancelled, failure)
            }
            assertEquals(expectedCalls, requests)
            token = Result.success("initial")
        }
    }
}
