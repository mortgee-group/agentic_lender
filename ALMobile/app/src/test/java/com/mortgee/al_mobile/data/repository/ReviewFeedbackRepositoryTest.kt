package com.mortgee.al_mobile.data.repository

import com.mortgee.al_mobile.data.auth.AuthAdapter
import com.mortgee.al_mobile.data.auth.AuthResult
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.DefaultPrivateTokenSeam
import com.mortgee.al_mobile.data.network.ReviewFeedbackApi
import com.mortgee.al_mobile.data.network.ReviewFeedbackApiResult
import com.mortgee.al_mobile.data.network.ReviewFeedbackOutcome
import com.mortgee.al_mobile.data.network.ReviewFeedbackReceipt
import com.mortgee.al_mobile.data.network.ReviewFeedbackRequest
import com.mortgee.al_mobile.data.session.CompletedSessionStorage
import com.mortgee.al_mobile.data.session.DefaultSessionOwner
import com.mortgee.al_mobile.data.session.SessionKey
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ReviewFeedbackRepositoryTest {
    private val refreshes = mutableListOf<Boolean>()
    private var token = Result.success("synthetic")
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
    private val request = ReviewFeedbackRequest.fromDraft(5, "  Great  ")!!
    private val receipt = ReviewFeedbackReceipt("review_1", 5, "2026-12-19T10:00:00Z")
    private var reply: suspend () -> ReviewFeedbackApiResult = {
        ReviewFeedbackApiResult(201, ReviewFeedbackOutcome.Confirmed(receipt))
    }
    private var calls = 0
    private val api = ReviewFeedbackApi { bearer, body ->
        calls++
        assertEquals("Bearer synthetic", bearer)
        assertEquals(request, body)
        reply()
    }
    private val repository = ReviewFeedbackRepository(api, seam, owner)

    private suspend fun establish(role: BackendRole = BackendRole.BORROWER): SessionKey {
        val attempt = checkNotNull(owner.startSignInAttempt())
        check(owner.commitSession(attempt, "fixture", "fixture@example.invalid", role))
        return checkNotNull(owner.currentKey)
    }

    private suspend fun assertSubmit(key: SessionKey?, outcome: ReviewSubmissionOutcome, requests: Int = 1) {
        val before = calls
        assertEquals(outcome, repository.submit(key, request))
        assertEquals(before + requests, calls)
        assertTrue(refreshes.none { it })
    }

    @Test fun matchingCurrentBorrowerReceivesScopedConfirmedReceipt() = runTest {
        val key = establish()
        assertSubmit(key, ReviewSubmissionOutcome.Confirmed(key, receipt))
    }

    @Test fun missingStaleAndStaffScopeNeverDispatch() = runTest {
        assertSubmit(null, ReviewSubmissionOutcome.Stale, 0)
        val staff = establish(BackendRole.BROKER)
        assertSubmit(staff, ReviewSubmissionOutcome.Stale, 0)
        owner.invalidateSession()
        val key = establish()
        assertSubmit(staff, ReviewSubmissionOutcome.Stale, 0)
        assertSubmit(key.copy(uid = "different"), ReviewSubmissionOutcome.Stale, 0)
        assertTrue(refreshes.isEmpty())
    }

    @Test fun unauthorizedNeverRefreshesOrReplaysAndInvalidatesOnlyOwnSession() = runTest {
        val key = establish()
        reply = { ReviewFeedbackApiResult(401, ReviewFeedbackOutcome.Denied) }
        assertSubmit(key, ReviewSubmissionOutcome.Denied)
        assertNull(owner.currentKey)
        assertEquals(listOf(false), refreshes)
    }

    @Test fun forbiddenValidationAndUnknownPreserveOwnerAndNeverReplay() = runTest {
        val key = establish()
        val results = listOf(
            (403 to ReviewFeedbackOutcome.Denied) to ReviewSubmissionOutcome.Denied,
            (422 to ReviewFeedbackOutcome.Validation) to ReviewSubmissionOutcome.Invalid,
            (503 to ReviewFeedbackOutcome.Unconfirmed) to ReviewSubmissionOutcome.Unconfirmed,
            (null to ReviewFeedbackOutcome.Unconfirmed) to ReviewSubmissionOutcome.Unconfirmed,
            (201 to ReviewFeedbackOutcome.Unconfirmed) to ReviewSubmissionOutcome.Unconfirmed,
            (200 to ReviewFeedbackOutcome.Confirmed(receipt)) to ReviewSubmissionOutcome.Unconfirmed,
            (201 to ReviewFeedbackOutcome.Confirmed(receipt.copy(rating = 4))) to ReviewSubmissionOutcome.Unconfirmed,
        )
        for ((response, outcome) in results) {
            reply = { ReviewFeedbackApiResult(response.first, response.second) }
            assertSubmit(key, outcome)
        }
        reply = { throw IOException("synthetic") }
        assertSubmit(key, ReviewSubmissionOutcome.Unconfirmed)
        assertEquals(key, owner.currentKey)
    }

    @Test fun sameUidNewGenerationDiscardsLateConfirmationAndUnauthorized() = runTest {
        var key = establish()
        val results = listOf(ReviewFeedbackApiResult(201, ReviewFeedbackOutcome.Confirmed(receipt)),
            ReviewFeedbackApiResult(401, ReviewFeedbackOutcome.Denied))
        for (result in results) {
            val old = key
            reply = {
                owner.invalidateSession()
                key = establish()
                result
            }
            assertSubmit(old, ReviewSubmissionOutcome.Stale)
            assertNotEquals(old, key)
            assertEquals(key, owner.currentKey)
        }
    }

    @Test fun tokenFailureAndCancellationBeforeOrAfterDispatch() = runTest {
        val key = establish()
        token = Result.failure(IOException("synthetic"))
        assertSubmit(key, ReviewSubmissionOutcome.NotSent, 0)
        token = Result.failure(CancellationException("fixture"))
        try {
            repository.submit(key, request)
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertEquals(0, calls)
        }
        token = Result.success("synthetic")
        reply = { throw CancellationException("fixture") }
        try {
            repository.submit(key, request)
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertEquals(1, calls)
        }
    }
}
