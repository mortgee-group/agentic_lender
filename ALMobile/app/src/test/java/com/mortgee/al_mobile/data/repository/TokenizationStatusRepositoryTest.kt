package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.auth.AuthAdapter
import com.mortgee.al_mobile.data.auth.AuthResult
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.DefaultPrivateTokenSeam
import com.mortgee.al_mobile.data.network.TokenizationStatusApi
import com.mortgee.al_mobile.data.network.TokenizationStatusDto
import com.mortgee.al_mobile.data.session.CompletedSessionStorage
import com.mortgee.al_mobile.data.session.DefaultSessionOwner
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class TokenizationStatusRepositoryTest {
    private val id = "fixture_app"
    private val refreshes = mutableListOf<Boolean>()
    private var token = Result.success("synthetic")
    private var beforeToken: () -> Unit = {}
    private val auth = object : AuthAdapter {
        override val currentUid: String? get() = error("Unused identity lookup")
        override suspend fun signIn(email: String, password: String): AuthResult = error("Unused")
        override suspend fun createAccount(email: String, password: String): AuthResult = error("Unused")
        override suspend fun signOut() = true
        override suspend fun getToken(uid: String, forceRefresh: Boolean): Result<String> {
            assertEquals("fixture", uid)
            refreshes += forceRefresh
            beforeToken()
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
    private var active: TokenizationReadScope? = null
    private var activeAttempt = true
    private val guard: (TokenizationReadScope) -> Boolean = { it == active && activeAttempt }
    private var calls = 0
    private var reply: suspend () -> Response<TokenizationStatusDto> =
        { Response.success(TokenizationStatusDto(id, "PENDING")) }
    private val api = TokenizationStatusApi { bearer, applicationId ->
        assertEquals("Bearer synthetic", bearer)
        assertEquals(id, applicationId)
        calls++
        reply()
    }
    private val repository = TokenizationStatusRepository(api, seam, owner)

    private suspend fun establish(role: BackendRole = BackendRole.BORROWER): TokenizationReadScope {
        val attempt = checkNotNull(owner.startSignInAttempt())
        check(owner.commitSession(attempt, "fixture", "fixture@example.invalid", role))
        return TokenizationReadScope(checkNotNull(owner.currentKey), id).also { active = it }
    }

    private fun error(code: Int): Response<TokenizationStatusDto> =
        Response.error(code, "".toResponseBody())

    private suspend fun expect(scope: TokenizationReadScope, status: MortgageNoteStatus) {
        val before = calls
        assertEquals(TokenizationReadOutcome.Current(scope, status), repository.read(scope, guard))
        assertEquals(before + 1, calls)
        assertTrue(refreshes.none { it })
    }

    @Test fun exactPendingAndStoredCompletedDistinctFromUnknownOrWrongApplication() = runTest {
        val scope = establish()
        for ((dto, status) in listOf(
            TokenizationStatusDto(id, "PENDING") to MortgageNoteStatus.PENDING,
            TokenizationStatusDto(id, "COMPLETED") to MortgageNoteStatus.COMPLETED_STORED,
            TokenizationStatusDto(id, "pending") to MortgageNoteStatus.UNAVAILABLE,
            TokenizationStatusDto(id, "COMPLETED ") to MortgageNoteStatus.UNAVAILABLE,
            TokenizationStatusDto(id, "FUTURE") to MortgageNoteStatus.UNAVAILABLE,
            TokenizationStatusDto("other", "COMPLETED") to MortgageNoteStatus.UNAVAILABLE,
        )) {
            reply = { Response.success(dto) }
            expect(scope, status)
        }
        reply = { Response.success(null) }
        expect(scope, MortgageNoteStatus.UNAVAILABLE)
        reply = { Response.success(201, TokenizationStatusDto(id, "COMPLETED")) }
        expect(scope, MortgageNoteStatus.UNAVAILABLE)
    }

    @Test fun missingNoteDeniedAndServiceErrorsAreDistinctAndNeverReplayed() = runTest {
        val scope = establish()
        for ((code, status) in listOf(
            404 to MortgageNoteStatus.NOT_RETURNED,
            401 to MortgageNoteStatus.DENIED,
            403 to MortgageNoteStatus.DENIED,
            500 to MortgageNoteStatus.UNAVAILABLE,
            503 to MortgageNoteStatus.UNAVAILABLE,
        )) {
            reply = { error(code) }
            expect(scope, status)
        }
        reply = { throw HttpException(error(401)) }
        expect(scope, MortgageNoteStatus.DENIED)
        reply = { throw IOException("synthetic transport loss") }
        expect(scope, MortgageNoteStatus.UNAVAILABLE)
        assertEquals(7, calls)
        assertEquals(List(7) { false }, refreshes)
        assertEquals(scope.session, owner.currentKey)
    }

    @Test fun staffStaleKeyWrongSelectionAndMissingScopeNeverDispatch() = runTest {
        assertEquals(TokenizationReadOutcome.Stale, repository.read(null, guard))
        val staff = establish(BackendRole.BROKER)
        assertEquals(TokenizationReadOutcome.Stale, repository.read(staff, guard))
        owner.invalidateSession()
        val scope = establish()
        assertEquals(TokenizationReadOutcome.Stale, repository.read(staff, guard))
        assertEquals(TokenizationReadOutcome.Stale, repository.read(scope.copy(applicationId = "other"), guard))
        activeAttempt = false
        assertEquals(TokenizationReadOutcome.Stale, repository.read(scope, guard))
        assertEquals(0, calls)
        assertTrue(refreshes.isEmpty())
    }

    @Test fun selectionOrAttemptRetiredBeforeTokenOrLateResultCannotPublish() = runTest {
        val scope = establish()
        beforeToken = { activeAttempt = false }
        assertEquals(TokenizationReadOutcome.Stale, repository.read(scope, guard))
        assertEquals(0, calls)
        beforeToken = {}
        activeAttempt = true
        reply = { active = scope.copy(applicationId = "other"); error(404) }
        assertEquals(TokenizationReadOutcome.Stale, repository.read(scope, guard))
        active = scope
        reply = { activeAttempt = false; Response.success(TokenizationStatusDto(id, "COMPLETED")) }
        assertEquals(TokenizationReadOutcome.Stale, repository.read(scope, guard))
        assertEquals(2, calls)
    }

    @Test fun changedSessionGenerationDiscardsLateStatusAndDenial() = runTest {
        var scope = establish()
        for (result in listOf(Response.success(TokenizationStatusDto(id, "COMPLETED")), error(401))) {
            val old = scope
            reply = {
                owner.invalidateSession()
                scope = establish()
                result
            }
            assertEquals(TokenizationReadOutcome.Stale, repository.read(old, guard))
            assertNotEquals(old, scope)
            assertEquals(scope.session, owner.currentKey)
        }
        assertEquals(2, calls)
        assertTrue(refreshes.none { it })
    }

    @Test fun tokenFailureIsUnavailableAndCancellationPropagatesWithoutReplay() = runTest {
        val scope = establish()
        token = Result.failure(IOException("synthetic"))
        assertEquals(TokenizationReadOutcome.Current(scope, MortgageNoteStatus.UNAVAILABLE), repository.read(scope, guard))
        assertEquals(0, calls)
        token = Result.failure(CancellationException("fixture"))
        try {
            repository.read(scope, guard)
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertEquals(0, calls)
        }
        token = Result.success("synthetic")
        reply = { throw CancellationException("fixture") }
        try {
            repository.read(scope, guard)
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertEquals(1, calls)
        }
        assertTrue(refreshes.none { it })
    }
}
