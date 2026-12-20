package com.mortgee.al_mobile.ui.payment

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ApplicationStatusDto
import com.mortgee.al_mobile.data.repository.AppraisalRequestScope
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.loan.ApplicationStatusUiState
import org.junit.Assert.*
import org.junit.Test

class AppraisalStatusSelectionGateTest {
    private val key = SessionKey("borrower", 1)
    private val current = SessionState.Authenticated(key, key.uid, "borrower@example.invalid", BackendRole.BORROWER)
    private val row = ApplicationStatusDto("app_1", "APPLIED", rawBorrowerId = key.uid)
    private val loaded = ApplicationStatusUiState.Loaded(key, listOf(row))
    private fun scope(status: ApplicationStatusUiState = loaded, live: SessionState? = current,
        openOwner: SessionKey? = key, applicationId: String = row.applicationId, host: Boolean = true) =
        eligibleAppraisalScope(key, live, openOwner, status, applicationId, host)

    @Test fun onlyUniqueExplicitlyOwnedAppliedRowIsEligible() {
        assertEquals(AppraisalRequestScope(key, row.applicationId), scope())
        for (invalid in listOf(row.copy(rawBorrowerId = null), row.copy(rawBorrowerId = "other"),
            row.copy(lifecycleStatus = "AI_DELIBERATED"), row.copy(lifecycleStatus = "CLOSED"),
            row.copy(underwriterDecision = "REJECTED"), row.copy(lifecycleStatus = "UNKNOWN"))) {
            assertNull(scope(loaded.copy(rows = listOf(invalid))))
        }
        assertNull(scope(loaded.copy(rows = listOf(row, row))))
        assertNull(scope(applicationId = "../foreign"))
        assertNull(scope(applicationId = "other"))
    }

    @Test fun staleAccountStatusOwnerHostOrStaffCannotSelect() {
        assertNull(scope(live = null))
        assertNull(scope(live = current.copy(role = BackendRole.BROKER)))
        assertNull(scope(live = current.copy(uid = "different")))
        assertNull(scope(live = current.copy(key = key.copy(generation = 2))))
        assertNull(scope(openOwner = key.copy(generation = 2)))
        assertNull(scope(status = loaded.copy(owner = key.copy(generation = 2))))
        assertNull(scope(status = ApplicationStatusUiState.Loading(key)))
        assertNull(scope(host = false))
    }

    @Test fun doubleTapCannotReplaceSelectionAndStaleBackCannotCloseReopenedRow() {
        val gate = AppraisalStatusSelectionGate()
        val valid = checkNotNull(scope())
        assertTrue(gate.open(valid))
        val first = checkNotNull(gate.current.value)
        assertFalse(gate.open(valid))
        assertSame(first, gate.current.value)
        assertTrue(gate.close(first))
        assertTrue(gate.open(valid))
        val second = checkNotNull(gate.current.value)
        assertNotSame(first, second)
        assertFalse(gate.close(first))
        assertSame(second, gate.current.value)
    }
}
