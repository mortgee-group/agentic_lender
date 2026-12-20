package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.auth.AuthAdapter
import com.mortgee.al_mobile.data.auth.AuthResult
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.AppraisalPaymentApi
import com.mortgee.al_mobile.data.network.AppraisalPaymentOperation
import com.mortgee.al_mobile.data.network.AppraisalPaymentOutcome
import com.mortgee.al_mobile.data.network.AppraisalPaymentSnapshot
import com.mortgee.al_mobile.data.network.DefaultPrivateTokenSeam
import com.mortgee.al_mobile.data.network.SandboxCheckoutDetails
import com.mortgee.al_mobile.data.session.CompletedSessionStorage
import com.mortgee.al_mobile.data.session.DefaultSessionOwner
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AppraisalPaymentRepositoryTest {
    private val id = "synthetic_app"
    private val refreshes = mutableListOf<Boolean>()
    private var token = Result.success("synthetic")
    private val auth = object : AuthAdapter {
        override val currentUid: String? get() = error("Unused identity lookup")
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
    private val quote = AppraisalPaymentSnapshot(id, "UNPAID", 1375L, "eur", null, null)
    private val pending = quote.copy(status = "PENDING", paymentId = "pi_example")
    private val paid = pending.copy(status = "PAID", paidAt = "2026-12-20T12:00:00Z")
    private val details = SandboxCheckoutDetails("pi_example", "pi_example_secret_synthetic", "pk_test_synthetic")
    private var active: AppraisalRequestScope? = null
    private var currentAttempt = true
    private val guard: (AppraisalRequestScope) -> Boolean = { it == active && currentAttempt }
    private val calls = mutableListOf<AppraisalPaymentOperation>()
    private var reply: suspend () -> AppraisalPaymentOutcome = { AppraisalPaymentOutcome.Accepted(quote, null) }
    private val api = AppraisalPaymentApi { bearer, applicationId, operation ->
        assertEquals("Bearer synthetic", bearer)
        assertEquals(id, applicationId)
        calls += operation
        reply()
    }
    private val repository = AppraisalPaymentRepository(api, seam, owner)

    private suspend fun establish(role: BackendRole = BackendRole.BORROWER): AppraisalRequestScope {
        val attempt = checkNotNull(owner.startSignInAttempt())
        check(owner.commitSession(attempt, "fixture", "fixture@example.invalid", role))
        return AppraisalRequestScope(checkNotNull(owner.currentKey), id).also { active = it }
    }

    @Test fun explicitOperationsAreScopedAndOnlyCoreConfirmationShowsPaid() = runTest {
        val scope = establish()
        for ((operation, snapshot, checkout) in listOf(
            Triple(AppraisalPaymentOperation.STATUS, quote, null),
            Triple(AppraisalPaymentOperation.INITIATE, pending, details),
            Triple(AppraisalPaymentOperation.VERIFY, paid, null),
        )) {
            reply = { AppraisalPaymentOutcome.Accepted(snapshot, checkout) }
            val result = repository.execute(scope, operation, guard)
            assertEquals(AppraisalRepositoryOutcome.Accepted(scope, operation, snapshot, checkout), result)
        }
        assertEquals(AppraisalPaymentOperation.entries.toList(), calls)
        assertEquals(listOf(false, false, false), refreshes)
    }

    @Test fun read401RefreshesExactlyOnceButBothPostsNeverReplay() = runTest {
        var scope = establish()
        reply = { if (calls.size == 1) AppraisalPaymentOutcome.Http(401) else AppraisalPaymentOutcome.Accepted(quote, null) }
        assertEquals(AppraisalRepositoryOutcome.Accepted(scope, AppraisalPaymentOperation.STATUS, quote, null),
            repository.execute(scope, AppraisalPaymentOperation.STATUS, guard))
        assertEquals(listOf(false, true), refreshes)
        assertEquals(listOf(AppraisalPaymentOperation.STATUS, AppraisalPaymentOperation.STATUS), calls)
        for (operation in listOf(AppraisalPaymentOperation.INITIATE, AppraisalPaymentOperation.VERIFY)) {
            calls.clear(); refreshes.clear()
            reply = { AppraisalPaymentOutcome.Http(401) }
            assertEquals(AppraisalRepositoryOutcome.Http(401), repository.execute(scope, operation, guard))
            assertEquals(listOf(operation), calls)
            assertEquals(listOf(false), refreshes)
            assertNull(owner.currentKey)
            scope = establish()
        }
    }

    @Test fun noCurrentBorrowerApplicationOrAttemptNeverDispatches() = runTest {
        assertEquals(AppraisalRepositoryOutcome.Stale, repository.execute(null, AppraisalPaymentOperation.STATUS, guard))
        val staff = establish(BackendRole.BROKER)
        assertEquals(AppraisalRepositoryOutcome.Stale, repository.execute(staff, AppraisalPaymentOperation.STATUS, guard))
        owner.invalidateSession()
        val scope = establish()
        assertEquals(AppraisalRepositoryOutcome.Stale, repository.execute(staff, AppraisalPaymentOperation.STATUS, guard))
        assertEquals(AppraisalRepositoryOutcome.Stale, repository.execute(scope.copy(applicationId = "other"), AppraisalPaymentOperation.STATUS, guard))
        currentAttempt = false
        assertEquals(AppraisalRepositoryOutcome.Stale, repository.execute(scope, AppraisalPaymentOperation.INITIATE, guard))
        currentAttempt = true
        val invalid = scope.copy(applicationId = "../other").also { active = it }
        assertEquals(AppraisalRepositoryOutcome.InvalidApplication, repository.execute(invalid, AppraisalPaymentOperation.STATUS, guard))
        assertTrue(calls.isEmpty())
        assertTrue(refreshes.isEmpty())
    }

    @Test fun staleAccountApplicationAndSupersededAttemptCannotPublishLateCheckoutOrPaid() = runTest {
        var scope = establish()
        reply = { active = scope.copy(applicationId = "other"); AppraisalPaymentOutcome.Accepted(pending, details) }
        assertEquals(AppraisalRepositoryOutcome.Stale, repository.execute(scope, AppraisalPaymentOperation.INITIATE, guard))
        active = scope
        reply = { currentAttempt = false; AppraisalPaymentOutcome.Accepted(paid, null) }
        assertEquals(AppraisalRepositoryOutcome.Stale, repository.execute(scope, AppraisalPaymentOperation.VERIFY, guard))
        currentAttempt = true
        val old = scope
        reply = { owner.invalidateSession(); scope = establish(); AppraisalPaymentOutcome.Accepted(paid, null) }
        assertEquals(AppraisalRepositoryOutcome.Stale, repository.execute(old, AppraisalPaymentOperation.STATUS, guard))
        assertNotEquals(old, scope)
    }

    @Test fun typedErrorsNeverReplayOrPromoteStatus() = runTest {
        val scope = establish()
        for (code in listOf(403, 404, 409, 422, 502, 503)) {
            reply = { AppraisalPaymentOutcome.Http(code) }
            assertEquals(AppraisalRepositoryOutcome.Http(code), repository.execute(scope, AppraisalPaymentOperation.INITIATE, guard))
        }
        reply = { AppraisalPaymentOutcome.Unconfirmed }
        assertEquals(AppraisalRepositoryOutcome.Unconfirmed,
            repository.execute(scope, AppraisalPaymentOperation.VERIFY, guard))
        reply = { AppraisalPaymentOutcome.Accepted(paid.copy(applicationId = "other"), null) }
        assertEquals(AppraisalRepositoryOutcome.Unconfirmed,
            repository.execute(scope, AppraisalPaymentOperation.STATUS, guard))
        reply = { AppraisalPaymentOutcome.Accepted(pending, details) }
        assertEquals(AppraisalRepositoryOutcome.Unconfirmed,
            repository.execute(scope, AppraisalPaymentOperation.STATUS, guard))
        assertEquals(9, calls.size)
        assertTrue(refreshes.none { it })
    }

    @Test fun tokenFailureTransportLossAndCancellationAreDistinct() = runTest {
        val scope = establish()
        token = Result.failure(IOException("synthetic"))
        assertEquals(AppraisalRepositoryOutcome.NotSent, repository.execute(scope, AppraisalPaymentOperation.STATUS, guard))
        assertTrue(calls.isEmpty())
        token = Result.success("synthetic")
        reply = { throw IOException("synthetic") }
        assertEquals(AppraisalRepositoryOutcome.Unconfirmed, repository.execute(scope, AppraisalPaymentOperation.INITIATE, guard))
        reply = { throw CancellationException("fixture") }
        try {
            repository.execute(scope, AppraisalPaymentOperation.VERIFY, guard)
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertEquals(2, calls.size)
        }
    }
}
