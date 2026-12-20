package com.mortgee.al_mobile.ui.loan

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PropertyValuationHostGateTest {

    private val borrowerKeyA = SessionKey("a", 1L)
    private val borrowerKeyAGen2 = SessionKey("a", 2L)
    private val borrowerKeyB = SessionKey("b", 1L)
    private val nonBorrowerRole: BackendRole =
        BackendRole.values().first { it != BackendRole.BORROWER }

    private fun borrowerState(
        key: SessionKey = borrowerKeyA,
        uid: String = key.uid,
        role: BackendRole = BackendRole.BORROWER,
    ) = SessionState.Authenticated(
        key = key,
        uid = uid,
        email = "$uid@example.test",
        role = role,
    )

    @Test
    fun `tryOpen succeeds only with live SessionOwner matching borrower key`() {
        val gate = PropertyValuationHostGate(expectedOwner = borrowerKeyA)
        val auth = borrowerState(borrowerKeyA)

        val opened = gate.tryOpen(
            capturedOwner = borrowerKeyA,
            authenticatedState = auth,
            liveSessionState = auth,
            hasLiveSessionOwner = true,
            isLoanFormOpen = false,
            isStatusOpen = false,
        )

        assertEquals(ActivePropertyValuation(owner = borrowerKeyA, token = 1L), opened)
        assertEquals(opened, gate.activeSession.value)
    }

    @Test
    fun `tryOpen rejects null SessionOwner even when authenticatedState is borrower`() {
        val gate = PropertyValuationHostGate(expectedOwner = borrowerKeyA)
        val auth = borrowerState(borrowerKeyA)

        val opened = gate.tryOpen(
            capturedOwner = borrowerKeyA,
            authenticatedState = auth,
            liveSessionState = auth,
            hasLiveSessionOwner = false,
            isLoanFormOpen = false,
            isStatusOpen = false,
        )

        assertNull(opened)
        assertNull(gate.activeSession.value)
    }

    @Test
    fun `tryOpen rejects non-borrower role or missing live session`() {
        val gate = PropertyValuationHostGate(expectedOwner = borrowerKeyA)
        val nonBorrower = borrowerState(borrowerKeyA, role = nonBorrowerRole)
        val borrower = borrowerState(borrowerKeyA)

        assertNull(
            gate.tryOpen(
                capturedOwner = borrowerKeyA,
                authenticatedState = nonBorrower,
                liveSessionState = nonBorrower,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertNull(
            gate.tryOpen(
                capturedOwner = borrowerKeyA,
                authenticatedState = borrower,
                liveSessionState = null,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertNull(gate.activeSession.value)
    }

    @Test
    fun `tryOpen rejects mismatched captured key, live account, or session generation`() {
        val gate = PropertyValuationHostGate(expectedOwner = borrowerKeyA)
        val authA = borrowerState(borrowerKeyA)
        val authAGen2 = borrowerState(borrowerKeyAGen2)
        val authB = borrowerState(borrowerKeyB)

        assertNull(
            gate.tryOpen(
                capturedOwner = borrowerKeyB,
                authenticatedState = authA,
                liveSessionState = authA,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertNull(
            gate.tryOpen(
                capturedOwner = borrowerKeyA,
                authenticatedState = authA,
                liveSessionState = authAGen2,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertNull(
            gate.tryOpen(
                capturedOwner = borrowerKeyA,
                authenticatedState = authA,
                liveSessionState = authB,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertNull(gate.activeSession.value)
    }

    @Test
    fun `tryOpen rejects overlap when loan form or status screen is open`() {
        val gate = PropertyValuationHostGate(expectedOwner = borrowerKeyA)
        val auth = borrowerState(borrowerKeyA)

        assertNull(
            gate.tryOpen(
                capturedOwner = borrowerKeyA,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = true,
                isStatusOpen = false,
            ),
        )
        assertNull(
            gate.tryOpen(
                capturedOwner = borrowerKeyA,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = true,
            ),
        )
        assertNull(gate.activeSession.value)
    }

    @Test
    fun `double open is ignored and stale onBack token from previous open cannot close reopened session`() {
        val gate = PropertyValuationHostGate(expectedOwner = borrowerKeyA)
        val auth = borrowerState(borrowerKeyA)

        val first = gate.tryOpen(
            capturedOwner = borrowerKeyA,
            authenticatedState = auth,
            liveSessionState = auth,
            hasLiveSessionOwner = true,
            isLoanFormOpen = false,
            isStatusOpen = false,
        )
        assertNotNull(first)
        assertEquals(1L, first!!.token)

        // Duplicate open while already active is a no-op.
        assertNull(
            gate.tryOpen(
                capturedOwner = borrowerKeyA,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertEquals(first, gate.activeSession.value)

        // Close first session, then reopen.
        assertTrue(gate.close(owner = borrowerKeyA, token = first.token))
        assertNull(gate.activeSession.value)

        val second = gate.tryOpen(
            capturedOwner = borrowerKeyA,
            authenticatedState = auth,
            liveSessionState = auth,
            hasLiveSessionOwner = true,
            isLoanFormOpen = false,
            isStatusOpen = false,
        )
        assertEquals(ActivePropertyValuation(owner = borrowerKeyA, token = 2L), second)

        // Stale close from first session or wrong owner must not close second session.
        assertFalse(gate.close(owner = borrowerKeyA, token = first.token))
        assertFalse(gate.close(owner = borrowerKeyB, token = second!!.token))
        assertEquals(second, gate.activeSession.value)

        assertTrue(gate.close(owner = borrowerKeyA, token = second.token))
        assertNull(gate.activeSession.value)
    }

    @Test
    fun `reconcile and activeIfEligible clear open valuation when loan or status opens`() {
        val gate = PropertyValuationHostGate(expectedOwner = borrowerKeyA)
        val auth = borrowerState(borrowerKeyA)

        val opened = gate.tryOpen(
            capturedOwner = borrowerKeyA,
            authenticatedState = auth,
            liveSessionState = auth,
            hasLiveSessionOwner = true,
            isLoanFormOpen = false,
            isStatusOpen = false,
        )
        assertNotNull(opened)

        assertNull(
            gate.activeIfEligible(
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = true,
                isStatusOpen = false,
            ),
        )
        assertTrue(
            gate.reconcile(
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = true,
                isStatusOpen = false,
            ),
        )
        assertNull(gate.activeSession.value)

        // Reopen and verify status overlap also clears.
        assertNotNull(
            gate.tryOpen(
                capturedOwner = borrowerKeyA,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertTrue(
            gate.reconcile(
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = true,
            ),
        )
        assertNull(gate.activeSession.value)
    }

    @Test
    fun `reconcile clears open valuation on owner key, generation, role, or live SessionOwner loss`() {
        val authA = borrowerState(borrowerKeyA)
        val invalidatingCases = listOf(
            Triple(authA, borrowerState(borrowerKeyAGen2), true),
            Triple(authA, borrowerState(borrowerKeyB), true),
            Triple(authA, borrowerState(borrowerKeyA, role = nonBorrowerRole), true),
            Triple(authA, null, true),
            Triple(authA, authA, false),
            Triple(borrowerState(borrowerKeyA, role = nonBorrowerRole), authA, true),
        )

        invalidatingCases.forEach { (auth, live, hasOwner) ->
            val gate = PropertyValuationHostGate(expectedOwner = borrowerKeyA)
            assertNotNull(
                gate.tryOpen(
                    capturedOwner = borrowerKeyA,
                    authenticatedState = authA,
                    liveSessionState = authA,
                    hasLiveSessionOwner = true,
                    isLoanFormOpen = false,
                    isStatusOpen = false,
                ),
            )
            assertTrue(
                gate.reconcile(
                    authenticatedState = auth,
                    liveSessionState = live,
                    hasLiveSessionOwner = hasOwner,
                    isLoanFormOpen = false,
                    isStatusOpen = false,
                ),
            )
            assertNull(gate.activeSession.value)
        }
    }

    @Test
    fun `discarded gate clears state and rejects all stale open, close, and reconcile callbacks`() {
        val gate = PropertyValuationHostGate(expectedOwner = borrowerKeyA)
        val auth = borrowerState(borrowerKeyA)

        val opened = gate.tryOpen(
            capturedOwner = borrowerKeyA,
            authenticatedState = auth,
            liveSessionState = auth,
            hasLiveSessionOwner = true,
            isLoanFormOpen = false,
            isStatusOpen = false,
        )
        assertNotNull(opened)

        gate.discard()
        assertTrue(gate.isDiscarded)
        assertNull(gate.activeSession.value)

        // Stale callbacks referencing the discarded gate must be no-ops.
        assertNull(
            gate.tryOpen(
                capturedOwner = borrowerKeyA,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertFalse(gate.close(owner = borrowerKeyA, token = opened!!.token))
        assertFalse(
            gate.reconcile(
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertNull(gate.activeSession.value)
    }
}
