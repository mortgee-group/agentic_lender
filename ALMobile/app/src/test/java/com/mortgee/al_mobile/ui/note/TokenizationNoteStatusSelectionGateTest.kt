package com.mortgee.al_mobile.ui.note

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ApplicationStatusDto
import com.mortgee.al_mobile.data.repository.TokenizationReadScope
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.di.NetworkModule
import com.mortgee.al_mobile.ui.loan.ApplicationStatusUiState
import org.junit.Assert.*
import org.junit.Test

class TokenizationNoteStatusSelectionGateTest {
    private val key = SessionKey("fixture", 1)
    private val auth = SessionState.Authenticated(key, key.uid, "fixture@example.invalid", BackendRole.BORROWER)
    private val row = ApplicationStatusDto("mine", "APPLIED", rawBorrowerId = key.uid)
    private val loaded = ApplicationStatusUiState.Loaded(key, listOf(row))

    private fun scope(status: ApplicationStatusUiState = loaded, live: SessionState? = auth,
        openOwner: SessionKey? = key, id: String = row.applicationId, host: Boolean = true) =
        eligibleTokenizationScope(key, live, openOwner, status, id, host)

    @Test fun ownUniqueRowIsEligibleRegardlessOfMortgageDecisionOrLifecycle() {
        for (status in listOf("APPLIED", "AI_DELIBERATED", "UNDERWRITER_APPROVED", "FUNDED", "CLOSED")) {
            assertEquals(TokenizationReadScope(key, row.applicationId),
                scope(loaded.copy(rows = listOf(row.copy(lifecycleStatus = status)))))
        }
        assertEquals(TokenizationReadScope(key, row.applicationId),
            scope(loaded.copy(rows = listOf(row.copy(lifecycleStatus = "CLOSED", underwriterDecision = "REJECTED")))))
        for (invalid in listOf(row.copy(rawBorrowerId = null), row.copy(rawBorrowerId = "other"),
            row.copy(rawBorrowerId = 123), row.copy(rawBorrowerId = listOf(key.uid)))) {
            assertNull(scope(loaded.copy(rows = listOf(invalid))))
        }
        assertNull(scope(loaded.copy(rows = listOf(row, row))))
        assertNull(scope(id = "foreign"))
        assertNull(scope(id = ""))
    }

    @Test fun strictOwnerValueDoesNotCoerceNumericJsonToUid() {
        val adapter = NetworkModule.provideMoshi().adapter(ApplicationStatusDto::class.java)
        val numericOwner = SessionKey("123", 1)
        val exact = requireNotNull(adapter.fromJson("""{"applicationId":"app","lifecycleStatus":"APPLIED","borrowerId":"123"}"""))
        val wrongType = requireNotNull(adapter.fromJson("""{"applicationId":"app","lifecycleStatus":"APPLIED","borrowerId":123}"""))
        assertTrue(eligibleNoteRow(numericOwner, listOf(exact), "app"))
        assertFalse(eligibleNoteRow(numericOwner, listOf(wrongType), "app"))
    }

    @Test fun staleRoleOwnerStatusAndHostCannotSelectApplication() {
        assertNull(scope(live = null))
        assertNull(scope(live = auth.copy(role = BackendRole.BROKER)))
        assertNull(scope(live = auth.copy(uid = "different")))
        assertNull(scope(live = auth.copy(key = key.copy(generation = 2))))
        assertNull(scope(openOwner = key.copy(generation = 2)))
        assertNull(scope(status = loaded.copy(owner = key.copy(generation = 2))))
        assertNull(scope(status = ApplicationStatusUiState.Loading(key)))
        assertNull(scope(host = false))
    }

    @Test fun duplicateTapAndStaleBackCannotReplaceOrCloseNewSelection() {
        val gate = TokenizationNoteStatusSelectionGate()
        val valid = checkNotNull(scope())
        assertTrue(gate.open(valid))
        val old = checkNotNull(gate.current.value)
        assertFalse(gate.open(valid))
        assertSame(old, gate.current.value)
        assertTrue(gate.close(old))
        assertTrue(gate.open(valid))
        val fresh = checkNotNull(gate.current.value)
        assertNotSame(old, fresh)
        assertFalse(gate.close(old))
        assertSame(fresh, gate.current.value)
    }
}
