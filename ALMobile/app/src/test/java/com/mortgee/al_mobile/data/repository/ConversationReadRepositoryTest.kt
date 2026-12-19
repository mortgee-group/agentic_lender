package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.auth.AuthAdapter
import com.mortgee.al_mobile.data.auth.AuthResult
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ApiClient
import com.mortgee.al_mobile.data.network.DefaultPrivateTokenSeam
import com.mortgee.al_mobile.data.network.PrivateTokenException
import com.mortgee.al_mobile.data.session.CompletedSessionStorage
import com.mortgee.al_mobile.data.session.DefaultSessionOwner
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.di.NetworkModule
import com.squareup.moshi.JsonDataException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class ConversationReadRepositoryTest {
    private val baseUrl = "https://fixture.invalid/"
    private val metadata = """
        {"conversationId":"C1","applicationId":"A1","conversationType":"BROKER",
         "participantIds":["z","a"],"createdAt":"t1","updatedAt":"t2"}
    """.trimIndent()
    private val emptyPage = """{"conversationId":"C1","messages":[]}"""
    private fun history(lastConversationId: String = "C1") = """
        {"conversationId":"C1","messages":[
          {"messageId":"M2","conversationId":"C1","senderId":"z","message":"  hi  ","createdAt":"t2"},
          {"messageId":"M1","conversationId":"$lastConversationId","senderId":"a","message":"hello","createdAt":"t1"}
        ],"nextCursor":" +/&= "}
    """.trimIndent()

    private val refreshes = mutableListOf<Boolean>()
    private var cancelToken = false
    private val auth = object : AuthAdapter {
        override val currentUid: String? get() = error("Unexpected identity lookup")
        override suspend fun signIn(email: String, password: String): AuthResult = error("Unused")
        override suspend fun createAccount(email: String, password: String): AuthResult = error("Unused")
        override suspend fun signOut() = true
        override suspend fun getToken(uid: String, forceRefresh: Boolean): Result<String> {
            if (cancelToken) throw CancellationException("Cancelled")
            refreshes.add(forceRefresh)
            return Result.success(if (forceRefresh) "fresh" else "initial")
        }
    }
    private val storage = object : CompletedSessionStorage {
        override suspend fun saveCompletedUid(uid: String) = true
        override suspend fun getCompletedUid(): String? = null
        override suspend fun clearCompletedUid() = true
    }
    private val owner = DefaultSessionOwner(storage, auth)
    private val requests = mutableListOf<Request>()
    private val replies = ArrayDeque<Pair<Int, String>>()
    private var beforeResponse: suspend () -> Unit = {}

    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests.add(request)
        runBlocking { beforeResponse() }
        val (status, body) = replies.removeFirstOrNull() ?: throw IOException("Unexpected request")
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(status)
            .message("Fixture")
            .body(body.toResponseBody())
            .build()
    }.build()
    private val retrofit = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(client)
        .addConverterFactory(MoshiConverterFactory.create(NetworkModule.provideMoshi()))
        .build()
    private val repository = ConversationReadRepository(
        ApiClient(retrofit),
        DefaultPrivateTokenSeam(owner, auth, baseUrl),
    )

    private suspend fun establish(uid: String = "fixture"): SessionKey {
        val attempt = checkNotNull(owner.startSignInAttempt())
        check(owner.commitSession(attempt, uid, "fixture@example.invalid", BackendRole.BORROWER))
        return checkNotNull(owner.currentKey)
    }

    private fun assertGet(request: Request, path: String, token: String = "initial") {
        assertEquals("GET", request.method)
        assertEquals(baseUrl + path, request.url.toString())
        assertEquals(listOf("Bearer $token"), request.headers.values("Authorization"))
        assertNull(request.body)
    }

    @Test
    fun metadataDoesNotRequireLocalParticipantMatch() = runTest {
        replies.add(200 to metadata)
        val result = repository.getConversation(establish(), "C1").getOrThrow()
        assertEquals(listOf("z", "a"), result.participantIds)
        assertGet(requests.single(), "conversations/C1")
    }

    @Test
    fun historyPreservesOrderAndOpaqueCursorAcrossOneRefresh() = runTest {
        val key = establish()
        replies.add(200 to history())
        replies.add(401 to "")
        replies.add(200 to emptyPage)

        val page = repository.getMessages(key, "C1").getOrThrow()
        assertEquals(listOf("M2", "M1"), page.messages.map { it.messageId })
        assertEquals("  hi  ", page.messages.first().message)
        assertEquals(" +/&= ", page.nextCursor)
        val older = repository.getMessages(key, "C1", limit = 30, cursor = page.nextCursor).getOrThrow()
        assertTrue(older.messages.isEmpty())
        assertNull(older.nextCursor)
        assertEquals(listOf(false, false, true), refreshes)
        assertEquals(3, requests.size)
        val path = "conversations/C1/messages"
        assertGet(requests[0], path)
        val query = "?limit=30&cursor=%20%2B%2F%26%3D%20"
        assertGet(requests[1], path + query)
        assertGet(requests[2], path + query, "fresh")
    }

    @Test
    fun secondUnauthorizedStopsAndInvalidatesCurrentSession() = runTest {
        repeat(2) { replies.add(401 to "") }
        val failure = repository.getConversation(establish(), "C1").exceptionOrNull()
        assertEquals(401, (failure as HttpException).code())
        assertEquals(listOf(false, true), refreshes)
        assertEquals(2, requests.size)
        assertNull(owner.currentKey)
    }

    @Test
    fun forbiddenDoesNotRetryOrInvalidate() = runTest {
        val key = establish()
        replies.add(403 to "")
        val failure = repository.getMessages(key, "C1").exceptionOrNull()
        assertEquals(403, (failure as HttpException).code())
        assertEquals(listOf(false), refreshes)
        assertEquals(1, requests.size)
        assertEquals(key, owner.currentKey)
    }

    @Test
    fun missingBodiesAndMalformedHistoryFail() = runTest {
        val key = establish()
        repeat(2) { replies.add(204 to "") }
        assertTrue(repository.getConversation(key, "C1").exceptionOrNull() is IOException)
        assertTrue(repository.getMessages(key, "C1").exceptionOrNull() is IOException)
        val malformed = listOf(
            """{"conversationId":"C1"}""",
            """{"conversationId":"C1","messages":null}""",
            """{"conversationId":"C1","messages":[{}]}""",
        )
        for (body in malformed) {
            replies.add(200 to body)
            assertTrue(repository.getMessages(key, "C1").exceptionOrNull() is JsonDataException)
        }
    }

    @Test
    fun rejectsMismatchedMetadataPageOrEmbeddedMessage() = runTest {
        val key = establish()
        replies.add(200 to metadata.replace("C1", "c1"))
        replies.add(200 to emptyPage.replace("C1", "C1 "))
        replies.add(200 to history(lastConversationId = "C2"))
        assertTrue(repository.getConversation(key, "C1").exceptionOrNull() is IOException)
        repeat(2) {
            assertTrue(repository.getMessages(key, "C1").exceptionOrNull() is IOException)
        }
    }

    @Test
    fun staleCallerGenerationNeverDispatches() = runTest {
        val key = establish()
        val stale = key.copy(generation = key.generation - 1)
        val failure = repository.getMessages(stale, "C1").exceptionOrNull()
        assertEquals(PrivateTokenException.StaleSession(stale, key), failure)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun accountSwitchDiscardsLateHistoryAndPreventsRefresh() = runTest {
        for (status in listOf(200, 401)) {
            val key = establish()
            replies.add(status to history())
            beforeResponse = {
                owner.invalidateSession()
                establish("other")
            }
            val failure = repository.getMessages(key, "C1").exceptionOrNull()
            assertEquals("other", owner.currentKey?.uid)
            assertEquals(PrivateTokenException.StaleSession(key, owner.currentKey), failure)
            owner.invalidateSession()
        }
        assertEquals(listOf(false, false), refreshes)
        assertEquals(2, requests.size)
    }

    @Test(expected = CancellationException::class)
    fun cancellationPropagates() = runTest {
        cancelToken = true
        repository.getConversation(establish(), "C1")
    }
}
