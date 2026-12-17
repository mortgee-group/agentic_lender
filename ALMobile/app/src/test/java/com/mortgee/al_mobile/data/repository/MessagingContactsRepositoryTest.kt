package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.auth.AuthAdapter
import com.mortgee.al_mobile.data.auth.AuthResult
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.DefaultPrivateTokenSeam
import com.mortgee.al_mobile.data.network.MessagingApi
import com.mortgee.al_mobile.data.network.model.MessagingContactDto
import com.mortgee.al_mobile.data.network.model.MessagingContactsDto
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
import org.junit.Assert.fail
import org.junit.Test
import retrofit2.Response

class MessagingContactsRepositoryTest {
    private val id = "app-1"
    private val contacts = MessagingContactsDto(
        id,
        listOf(
            MessagingContactDto("staff-2", "Second", "future", "NEW_TYPE"),
            MessagingContactDto("staff-1", "First", "broker", "BROKER"),
        ),
    )
    private val tokens = mutableListOf<Pair<String, Boolean>>()
    private val calls = mutableListOf<Pair<String, String>>()
    private var onRefresh: suspend () -> Unit = {}
    private val auth = object : AuthAdapter {
        override val currentUid: String? = null
        override suspend fun signIn(email: String, password: String): AuthResult = error("Unused")
        override suspend fun createAccount(email: String, password: String): AuthResult = error("Unused")
        override suspend fun signOut() = true
        override suspend fun getToken(uid: String, forceRefresh: Boolean): Result<String> {
            tokens.add(uid to forceRefresh)
            if (forceRefresh) onRefresh()
            return Result.success(if (forceRefresh) "fresh" else "initial")
        }
    }
    private val storage = object : CompletedSessionStorage {
        override suspend fun saveCompletedUid(uid: String) = true
        override suspend fun getCompletedUid(): String? = null
        override suspend fun clearCompletedUid() = true
    }
    private val owner = DefaultSessionOwner(storage, auth)
    private val seam = DefaultPrivateTokenSeam(owner, auth, "https://example.test/")

    private suspend fun signIn(uid: String = "a"): SessionKey {
        val attempt = checkNotNull(owner.startSignInAttempt())
        check(owner.commitSession(attempt, uid, "fixture@example.test", BackendRole.BORROWER))
        return checkNotNull(owner.currentKey)
    }

    private fun repository(reply: suspend () -> Response<MessagingContactsDto>): MessagingContactsRepository {
        val api = object : MessagingApi {
            override suspend fun contacts(applicationId: String, bearer: String): Response<MessagingContactsDto> {
                calls.add(applicationId to bearer)
                return reply()
            }
        }
        return ApiMessagingContactsRepository(api, seam, owner)
    }

    private fun httpError(code: Int) = Response.error<MessagingContactsDto>(code, "ignored".toResponseBody())

    @Test
    fun unauthorizedReadRefreshesOnceAndPreservesOrderedRawContacts() = runTest {
        val key = signIn()
        val repo = repository { if (calls.size == 1) httpError(401) else Response.success(contacts) }
        assertEquals(MessagingContactsResult.Loaded(contacts), repo.contacts(key, id))
        assertEquals(listOf("a" to false, "a" to true), tokens)
        assertEquals(listOf(id to "Bearer initial", id to "Bearer fresh"), calls)
    }

    @Test
    fun secondUnauthorizedRequiresSignInAndStops() = runTest {
        val key = signIn()
        val repo = repository { httpError(401) }
        assertEquals(MessagingContactsResult.SignInRequired, repo.contacts(key, id))
        assertNull(owner.currentKey)
        assertEquals(MessagingContactsResult.SignInRequired, repo.contacts(key, id))
        assertEquals(listOf("a" to false, "a" to true), tokens)
        assertEquals(2, calls.size)
    }

    @Test
    fun forbiddenIsUnavailableWithoutRefreshOrInvalidation() = runTest {
        val key = signIn()
        val repo = repository { httpError(403) }
        assertEquals(MessagingContactsResult.Unavailable, repo.contacts(key, id))
        assertEquals(key, owner.currentKey)
        assertEquals(1, calls.size)
        assertEquals(listOf("a" to false), tokens)
    }

    @Test
    fun sameAccountNewGenerationRejectsLateSuccessAndOldKey() = runTest {
        val key = signIn()
        val repo = repository {
            owner.signOut()
            signIn()
            Response.success(contacts)
        }
        assertEquals(MessagingContactsResult.Stale, repo.contacts(key, id))
        assertEquals(MessagingContactsResult.Stale, repo.contacts(key, id))
        assertEquals(1, calls.size)
        assertEquals(listOf("a" to false), tokens)
    }

    @Test
    fun accountSwitchBeforeUnauthorizedPreventsRefresh() = runTest {
        val key = signIn()
        val repo = repository {
            owner.signOut()
            signIn("b")
            httpError(401)
        }
        assertEquals(MessagingContactsResult.Stale, repo.contacts(key, id))
        assertEquals(listOf("a" to false), tokens)
        assertEquals(1, calls.size)
        assertEquals("b", owner.currentKey?.uid)
    }

    @Test
    fun accountSwitchDuringRefreshPreventsReplay() = runTest {
        val key = signIn()
        onRefresh = {
            owner.signOut()
            signIn("b")
        }
        val repo = repository { httpError(401) }
        assertEquals(MessagingContactsResult.Stale, repo.contacts(key, id))
        assertEquals(listOf("a" to false, "a" to true), tokens)
        assertEquals(1, calls.size)
        assertEquals("b", owner.currentKey?.uid)
    }

    @Test
    fun explicitEmptyResponseIsSuccessful() = runTest {
        val empty = MessagingContactsDto(id, emptyList())
        val repo = repository { Response.success(empty) }
        assertEquals(MessagingContactsResult.Loaded(empty), repo.contacts(signIn(), id))
    }

    @Test
    fun missingBodyAndWrongApplicationNeverReturnContacts() = runTest {
        val key = signIn()
        val missing = repository { Response.success<MessagingContactsDto>(null) }
        val wrong = repository { Response.success(contacts.copy(applicationId = "other")) }
        assertEquals(MessagingContactsResult.Unavailable, missing.contacts(key, id))
        assertEquals(MessagingContactsResult.Unavailable, wrong.contacts(key, id))
    }

    @Test
    fun transientFailuresDoNotExposeDiagnosticsOrRetry() = runTest {
        val key = signIn()
        val offline = repository { throw IOException("internal detail") }
        val busy = repository { httpError(503) }
        assertEquals(MessagingContactsResult.TransientFailure, offline.contacts(key, id))
        assertEquals(MessagingContactsResult.TransientFailure, busy.contacts(key, id))
        assertEquals(2, calls.size)
        assertTrue(tokens.none { it.second })
    }

    @Test
    fun cancellationPropagatesWithoutReplay() = runTest {
        val cancelled = CancellationException()
        val repo = repository { throw cancelled }
        try {
            repo.contacts(signIn(), id)
            fail("Expected cancellation")
        } catch (caught: CancellationException) {
            assertEquals(cancelled, caught)
        }
        assertEquals(1, calls.size)
    }
}
