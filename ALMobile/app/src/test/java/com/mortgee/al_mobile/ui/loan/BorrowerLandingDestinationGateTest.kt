package com.mortgee.al_mobile.ui.loan

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BorrowerLandingDestinationGateTest {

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
    fun `idle snapshots from different gates never compare equal or authorize`() {
        val old = BorrowerLandingDestinationGate(borrowerKeyA)
        val replacement = BorrowerLandingDestinationGate(borrowerKeyA)
        assertNotEquals(old.state.value, replacement.state.value)
        assertFalse(replacement.isCurrentIdle(old.currentIdle(), borrowerKeyA))
    }

    private fun BorrowerLandingDestinationGate.currentIdle(): LandingDestinationState.Idle =
        state.value as LandingDestinationState.Idle

    @Test
    fun `tryOpen succeeds for REVIEW and VALUATION only with live SessionOwner matching borrower key`() {
        val auth = borrowerState(borrowerKeyA)

        LandingDestination.values().forEach { destination ->
            val gate = BorrowerLandingDestinationGate(expectedOwner = borrowerKeyA)
            val initialIdle = gate.currentIdle()
            assertEquals(1L, initialIdle.landingToken)

            val opened = gate.tryOpen(
                expectedIdle = initialIdle,
                capturedOwner = borrowerKeyA,
                destination = destination,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            )

            assertNotNull(opened)
            assertEquals(borrowerKeyA, opened!!.owner)
            assertEquals(destination, opened.destination)
            assertEquals(1L, opened.openingToken)
            assertSame(opened, gate.state.value)
        }
    }

    @Test
    fun `tryOpen rejects null SessionOwner even when authenticatedState is borrower`() {
        val gate = BorrowerLandingDestinationGate(expectedOwner = borrowerKeyA)
        val idle = gate.currentIdle()
        val auth = borrowerState(borrowerKeyA)

        LandingDestination.values().forEach { destination ->
            val opened = gate.tryOpen(
                expectedIdle = idle,
                capturedOwner = borrowerKeyA,
                destination = destination,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = false,
                isLoanFormOpen = false,
                isStatusOpen = false,
            )
            assertNull(opened)
            assertSame(idle, gate.state.value)
        }
    }

    @Test
    fun `tryOpen rejects non-borrower role or missing live session`() {
        val gate = BorrowerLandingDestinationGate(expectedOwner = borrowerKeyA)
        val idle = gate.currentIdle()
        val nonBorrower = borrowerState(borrowerKeyA, role = nonBorrowerRole)
        val borrower = borrowerState(borrowerKeyA)

        assertNull(
            gate.tryOpen(
                expectedIdle = idle,
                capturedOwner = borrowerKeyA,
                destination = LandingDestination.REVIEW,
                authenticatedState = nonBorrower,
                liveSessionState = nonBorrower,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertNull(
            gate.tryOpen(
                expectedIdle = idle,
                capturedOwner = borrowerKeyA,
                destination = LandingDestination.VALUATION,
                authenticatedState = borrower,
                liveSessionState = null,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertSame(idle, gate.state.value)
    }

    @Test
    fun `tryOpen rejects mismatched captured key, live account, or session generation`() {
        val gate = BorrowerLandingDestinationGate(expectedOwner = borrowerKeyA)
        val idle = gate.currentIdle()
        val authA = borrowerState(borrowerKeyA)
        val authAGen2 = borrowerState(borrowerKeyAGen2)
        val authB = borrowerState(borrowerKeyB)

        assertNull(
            gate.tryOpen(
                expectedIdle = idle,
                capturedOwner = borrowerKeyB,
                destination = LandingDestination.REVIEW,
                authenticatedState = authA,
                liveSessionState = authA,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertNull(
            gate.tryOpen(
                expectedIdle = idle,
                capturedOwner = borrowerKeyA,
                destination = LandingDestination.VALUATION,
                authenticatedState = authA,
                liveSessionState = authAGen2,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertNull(
            gate.tryOpen(
                expectedIdle = idle,
                capturedOwner = borrowerKeyA,
                destination = LandingDestination.REVIEW,
                authenticatedState = authA,
                liveSessionState = authB,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertSame(idle, gate.state.value)
    }

    @Test
    fun `tryOpen rejects overlap when loan form or status screen is open`() {
        val gate = BorrowerLandingDestinationGate(expectedOwner = borrowerKeyA)
        val idle = gate.currentIdle()
        val auth = borrowerState(borrowerKeyA)

        assertNull(
            gate.tryOpen(
                expectedIdle = idle,
                capturedOwner = borrowerKeyA,
                destination = LandingDestination.REVIEW,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = true,
                isStatusOpen = false,
            ),
        )
        assertNull(
            gate.tryOpen(
                expectedIdle = idle,
                capturedOwner = borrowerKeyA,
                destination = LandingDestination.VALUATION,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = true,
            ),
        )
        assertSame(idle, gate.state.value)
    }

    @Test
    fun `both destination orders succeed and double open for same or opposite destination is rejected`() {
        val auth = borrowerState(borrowerKeyA)
        val orders = listOf(
            LandingDestination.REVIEW to LandingDestination.VALUATION,
            LandingDestination.VALUATION to LandingDestination.REVIEW,
        )

        orders.forEach { (firstDest, secondDest) ->
            val gate = BorrowerLandingDestinationGate(expectedOwner = borrowerKeyA)
            val idle1 = gate.currentIdle()

            val firstOpen = gate.tryOpen(
                expectedIdle = idle1,
                capturedOwner = borrowerKeyA,
                destination = firstDest,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            )
            assertNotNull(firstOpen)
            assertEquals(firstDest, firstOpen!!.destination)
            assertEquals(1L, firstOpen.openingToken)

            // Duplicate open while active (same or opposite destination) is rejected.
            assertNull(
                gate.tryOpen(
                    expectedIdle = idle1,
                    capturedOwner = borrowerKeyA,
                    destination = firstDest,
                    authenticatedState = auth,
                    liveSessionState = auth,
                    hasLiveSessionOwner = true,
                    isLoanFormOpen = false,
                    isStatusOpen = false,
                ),
            )
            assertNull(
                gate.tryOpen(
                    expectedIdle = idle1,
                    capturedOwner = borrowerKeyA,
                    destination = secondDest,
                    authenticatedState = auth,
                    liveSessionState = auth,
                    hasLiveSessionOwner = true,
                    isLoanFormOpen = false,
                    isStatusOpen = false,
                ),
            )
            assertSame(firstOpen, gate.state.value)

            // Close first destination, verify fresh idle, then open second destination.
            assertTrue(gate.close(firstOpen))
            val idle2 = gate.currentIdle()
            assertNotSame(idle1, idle2)
            assertNotEquals(idle1.landingToken, idle2.landingToken)

            val secondOpen = gate.tryOpen(
                expectedIdle = idle2,
                capturedOwner = borrowerKeyA,
                destination = secondDest,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            )
            assertNotNull(secondOpen)
            assertEquals(secondDest, secondOpen!!.destination)
            assertEquals(2L, secondOpen.openingToken)
            assertSame(secondOpen, gate.state.value)

            assertTrue(gate.close(secondOpen))
            val idle3 = gate.currentIdle()
            assertNotSame(idle2, idle3)
            assertNotEquals(idle2.landingToken, idle3.landingToken)
        }
    }

    @Test
    fun `old idle after close and forged idle copy are rejected by tryOpen`() {
        val gate = BorrowerLandingDestinationGate(expectedOwner = borrowerKeyA)
        val auth = borrowerState(borrowerKeyA)
        val idle1 = gate.currentIdle()

        // Forged copy with identical landingToken must be rejected by reference identity.
        val forgedIdle1 = idle1.copy()
        assertNotSame(idle1, forgedIdle1)
        assertNull(
            gate.tryOpen(
                expectedIdle = forgedIdle1,
                capturedOwner = borrowerKeyA,
                destination = LandingDestination.REVIEW,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertSame(idle1, gate.state.value)

        val opened = gate.tryOpen(
            expectedIdle = idle1,
            capturedOwner = borrowerKeyA,
            destination = LandingDestination.REVIEW,
            authenticatedState = auth,
            liveSessionState = auth,
            hasLiveSessionOwner = true,
            isLoanFormOpen = false,
            isStatusOpen = false,
        )
        assertNotNull(opened)
        assertTrue(gate.close(opened!!))

        val idle2 = gate.currentIdle()
        assertNotSame(idle1, idle2)

        // Stale idle captured before close must be rejected.
        assertNull(
            gate.tryOpen(
                expectedIdle = idle1,
                capturedOwner = borrowerKeyA,
                destination = LandingDestination.VALUATION,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertSame(idle2, gate.state.value)
    }

    @Test
    fun `close rejects wrong owner, wrong destination, wrong token, forged copy, and stale back`() {
        val gate = BorrowerLandingDestinationGate(expectedOwner = borrowerKeyA)
        val auth = borrowerState(borrowerKeyA)

        val first = gate.tryOpen(
            expectedIdle = gate.currentIdle(),
            capturedOwner = borrowerKeyA,
            destination = LandingDestination.VALUATION,
            authenticatedState = auth,
            liveSessionState = auth,
            hasLiveSessionOwner = true,
            isLoanFormOpen = false,
            isStatusOpen = false,
        )!!
        assertTrue(gate.close(first))
        // Repeated close on already-closed open is rejected.
        assertFalse(gate.close(first))

        val second = gate.tryOpen(
            expectedIdle = gate.currentIdle(),
            capturedOwner = borrowerKeyA,
            destination = LandingDestination.REVIEW,
            authenticatedState = auth,
            liveSessionState = auth,
            hasLiveSessionOwner = true,
            isLoanFormOpen = false,
            isStatusOpen = false,
        )!!

        // Stale back from first open.
        assertFalse(gate.close(first))
        // Wrong owner.
        assertFalse(gate.close(second.copy(owner = borrowerKeyB)))
        // Wrong destination.
        assertFalse(gate.close(second.copy(destination = LandingDestination.VALUATION)))
        // Wrong opening token.
        assertFalse(gate.close(second.copy(openingToken = first.openingToken)))
        // Forged copy with identical fields.
        assertFalse(gate.close(second.copy()))
        assertSame(second, gate.state.value)

        // Exact current open instance succeeds.
        assertTrue(gate.close(second))
        assertTrue(gate.state.value is LandingDestinationState.Idle)
    }

    @Test
    fun `activeIfEligible checks exact current snapshot identity and rejects stale observed snapshots`() {
        val gate = BorrowerLandingDestinationGate(expectedOwner = borrowerKeyA)
        val auth = borrowerState(borrowerKeyA)
        val idle1 = gate.currentIdle()

        // Idle snapshot is never active.
        assertNull(
            gate.activeIfEligible(
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
                current = idle1,
            ),
        )

        val first = gate.tryOpen(
            expectedIdle = idle1,
            capturedOwner = borrowerKeyA,
            destination = LandingDestination.REVIEW,
            authenticatedState = auth,
            liveSessionState = auth,
            hasLiveSessionOwner = true,
            isLoanFormOpen = false,
            isStatusOpen = false,
        )!!

        assertSame(
            first,
            gate.activeIfEligible(
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
                current = first,
            ),
        )
        // Forged copy with identical fields is rejected.
        assertNull(
            gate.activeIfEligible(
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
                current = first.copy(),
            ),
        )

        assertTrue(gate.close(first))
        val second = gate.tryOpen(
            expectedIdle = gate.currentIdle(),
            capturedOwner = borrowerKeyA,
            destination = LandingDestination.REVIEW,
            authenticatedState = auth,
            liveSessionState = auth,
            hasLiveSessionOwner = true,
            isLoanFormOpen = false,
            isStatusOpen = false,
        )!!

        // Stale observed open from previous session is rejected even when another session is open.
        assertNull(
            gate.activeIfEligible(
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
                current = first,
            ),
        )
        assertSame(
            second,
            gate.activeIfEligible(
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
    }

    @Test
    fun `reconcile and activeIfEligible clear open destination to fresh idle when loan or status opens`() {
        val auth = borrowerState(borrowerKeyA)

        LandingDestination.values().forEach { destination ->
            val gate = BorrowerLandingDestinationGate(expectedOwner = borrowerKeyA)
            val idleBeforeLoan = gate.currentIdle()
            val opened1 = gate.tryOpen(
                expectedIdle = idleBeforeLoan,
                capturedOwner = borrowerKeyA,
                destination = destination,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            )
            assertNotNull(opened1)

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
            val idleAfterLoan = gate.currentIdle()
            assertNotSame(idleBeforeLoan, idleAfterLoan)
            // Reconciling again while idle is a no-op.
            assertFalse(
                gate.reconcile(
                    authenticatedState = auth,
                    liveSessionState = auth,
                    hasLiveSessionOwner = true,
                    isLoanFormOpen = true,
                    isStatusOpen = false,
                ),
            )

            // Reopen with fresh idle and verify status overlap also clears.
            val opened2 = gate.tryOpen(
                expectedIdle = idleAfterLoan,
                capturedOwner = borrowerKeyA,
                destination = destination,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            )
            assertNotNull(opened2)
            assertTrue(
                gate.reconcile(
                    authenticatedState = auth,
                    liveSessionState = auth,
                    hasLiveSessionOwner = true,
                    isLoanFormOpen = false,
                    isStatusOpen = true,
                ),
            )
            val idleAfterStatus = gate.currentIdle()
            assertNotSame(idleAfterLoan, idleAfterStatus)
        }
    }

    @Test
    fun `reconcile clears open destination on owner key, generation, role, or live SessionOwner loss`() {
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
            val gate = BorrowerLandingDestinationGate(expectedOwner = borrowerKeyA)
            val idleBefore = gate.currentIdle()
            assertNotNull(
                gate.tryOpen(
                    expectedIdle = idleBefore,
                    capturedOwner = borrowerKeyA,
                    destination = LandingDestination.VALUATION,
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
            val idleAfter = gate.currentIdle()
            assertNotSame(idleBefore, idleAfter)
            assertNotEquals(idleBefore.landingToken, idleAfter.landingToken)
        }
    }

    @Test
    fun `isCurrentIdle and claimIdleForExistingAction rotate idle, reject queued clicks, and preserve null-session legacy`() {
        val gate = BorrowerLandingDestinationGate(expectedOwner = borrowerKeyA)
        val auth = borrowerState(borrowerKeyA)
        val idle1 = gate.currentIdle()

        // Wrong owner and forged idle copy are rejected without requiring live session state.
        assertFalse(gate.isCurrentIdle(expectedIdle = idle1, capturedOwner = borrowerKeyB))
        assertFalse(gate.isCurrentIdle(expectedIdle = idle1.copy(), capturedOwner = borrowerKeyA))
        assertTrue(gate.isCurrentIdle(expectedIdle = idle1, capturedOwner = borrowerKeyA))

        // Overlap with open loan form or status rejects existing action claim without rotating.
        assertFalse(
            gate.claimIdleForExistingAction(
                expectedIdle = idle1,
                capturedOwner = borrowerKeyA,
                isLoanFormOpen = true,
                isStatusOpen = false,
            ),
        )
        assertFalse(
            gate.claimIdleForExistingAction(
                expectedIdle = idle1,
                capturedOwner = borrowerKeyA,
                isLoanFormOpen = false,
                isStatusOpen = true,
            ),
        )
        assertSame(idle1, gate.state.value)

        // Claiming for existing loan/status action succeeds with no live-session requirement and rotates idle once.
        assertTrue(
            gate.claimIdleForExistingAction(
                expectedIdle = idle1,
                capturedOwner = borrowerKeyA,
            ),
        )
        val idle2 = gate.currentIdle()
        assertNotSame(idle1, idle2)
        assertNotEquals(idle1.landingToken, idle2.landingToken)

        // Queued duplicate loan/status click or queued destination open capturing old idle1 is rejected.
        assertFalse(gate.isCurrentIdle(expectedIdle = idle1, capturedOwner = borrowerKeyA))
        assertFalse(
            gate.claimIdleForExistingAction(
                expectedIdle = idle1,
                capturedOwner = borrowerKeyA,
            ),
        )
        assertNull(
            gate.tryOpen(
                expectedIdle = idle1,
                capturedOwner = borrowerKeyA,
                destination = LandingDestination.VALUATION,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertSame(idle2, gate.state.value)

        // If VM action failed and recomposed with idle2, a subsequent action succeeds.
        assertTrue(gate.isCurrentIdle(expectedIdle = idle2, capturedOwner = borrowerKeyA))
        val opened = gate.tryOpen(
            expectedIdle = idle2,
            capturedOwner = borrowerKeyA,
            destination = LandingDestination.REVIEW,
            authenticatedState = auth,
            liveSessionState = auth,
            hasLiveSessionOwner = true,
            isLoanFormOpen = false,
            isStatusOpen = false,
        )
        assertNotNull(opened)

        // While a destination is open, stale callbacks cannot launch loan/status.
        assertFalse(gate.isCurrentIdle(expectedIdle = idle2, capturedOwner = borrowerKeyA))
        assertFalse(
            gate.claimIdleForExistingAction(
                expectedIdle = idle2,
                capturedOwner = borrowerKeyA,
            ),
        )
        assertSame(opened, gate.state.value)
    }

    @Test
    fun `discarded gate clears state and rejects all stale open, close, reconcile, and idle callbacks`() {
        val gate = BorrowerLandingDestinationGate(expectedOwner = borrowerKeyA)
        val auth = borrowerState(borrowerKeyA)
        val idleBefore = gate.currentIdle()

        val opened = gate.tryOpen(
            expectedIdle = idleBefore,
            capturedOwner = borrowerKeyA,
            destination = LandingDestination.VALUATION,
            authenticatedState = auth,
            liveSessionState = auth,
            hasLiveSessionOwner = true,
            isLoanFormOpen = false,
            isStatusOpen = false,
        )
        assertNotNull(opened)

        gate.discard()
        assertTrue(gate.isDiscarded)
        val idleAfterDiscard = gate.currentIdle()
        assertNotSame(idleBefore, idleAfterDiscard)

        // Calling discard again is idempotent.
        gate.discard()
        assertSame(idleAfterDiscard, gate.state.value)

        // Stale callbacks referencing the discarded gate must be no-ops even with latest idle.
        assertFalse(gate.isCurrentIdle(expectedIdle = idleAfterDiscard, capturedOwner = borrowerKeyA))
        assertFalse(
            gate.claimIdleForExistingAction(
                expectedIdle = idleAfterDiscard,
                capturedOwner = borrowerKeyA,
            ),
        )
        assertNull(
            gate.tryOpen(
                expectedIdle = idleAfterDiscard,
                capturedOwner = borrowerKeyA,
                destination = LandingDestination.REVIEW,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertNull(
            gate.activeIfEligible(
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
                current = opened,
            ),
        )
        assertFalse(gate.close(opened!!))
        assertFalse(
            gate.reconcile(
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertSame(idleAfterDiscard, gate.state.value)
    }

    @Test
    fun `all three destination pairs are mutually exclusive in all orders`() {
        val auth = borrowerState(borrowerKeyA)
        val allDestinations = listOf(
            LandingDestination.REVIEW,
            LandingDestination.VALUATION,
            LandingDestination.SUPPORT,
        )
        val orders = listOf(
            LandingDestination.REVIEW to LandingDestination.VALUATION,
            LandingDestination.VALUATION to LandingDestination.REVIEW,
            LandingDestination.REVIEW to LandingDestination.SUPPORT,
            LandingDestination.SUPPORT to LandingDestination.REVIEW,
            LandingDestination.VALUATION to LandingDestination.SUPPORT,
            LandingDestination.SUPPORT to LandingDestination.VALUATION,
        )

        orders.forEach { (firstDest, secondDest) ->
            val gate = BorrowerLandingDestinationGate(expectedOwner = borrowerKeyA)
            val idle1 = gate.currentIdle()

            val firstOpen = gate.tryOpen(
                expectedIdle = idle1,
                capturedOwner = borrowerKeyA,
                destination = firstDest,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            )
            assertNotNull(firstOpen)
            assertEquals(firstDest, firstOpen!!.destination)
            assertEquals(1L, firstOpen.openingToken)

            // While firstDest is active, opening any destination (same or other two) is rejected.
            allDestinations.forEach { candidate ->
                assertNull(
                    gate.tryOpen(
                        expectedIdle = idle1,
                        capturedOwner = borrowerKeyA,
                        destination = candidate,
                        authenticatedState = auth,
                        liveSessionState = auth,
                        hasLiveSessionOwner = true,
                        isLoanFormOpen = false,
                        isStatusOpen = false,
                    ),
                )
            }
            assertSame(firstOpen, gate.state.value)

            // Close first destination, verify fresh idle, and verify stale idle1 cannot steal route.
            assertTrue(gate.close(firstOpen))
            val idle2 = gate.currentIdle()
            assertNotSame(idle1, idle2)
            assertNotEquals(idle1.landingToken, idle2.landingToken)
            assertNull(
                gate.tryOpen(
                    expectedIdle = idle1,
                    capturedOwner = borrowerKeyA,
                    destination = secondDest,
                    authenticatedState = auth,
                    liveSessionState = auth,
                    hasLiveSessionOwner = true,
                    isLoanFormOpen = false,
                    isStatusOpen = false,
                ),
            )

            // Open second destination with fresh idle2.
            val secondOpen = gate.tryOpen(
                expectedIdle = idle2,
                capturedOwner = borrowerKeyA,
                destination = secondDest,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            )
            assertNotNull(secondOpen)
            assertEquals(secondDest, secondOpen!!.destination)
            assertEquals(2L, secondOpen.openingToken)
            assertSame(secondOpen, gate.state.value)

            // While secondDest is active, stale idle tokens cannot open any destination.
            allDestinations.forEach { candidate ->
                assertNull(
                    gate.tryOpen(
                        expectedIdle = idle2,
                        capturedOwner = borrowerKeyA,
                        destination = candidate,
                        authenticatedState = auth,
                        liveSessionState = auth,
                        hasLiveSessionOwner = true,
                        isLoanFormOpen = false,
                        isStatusOpen = false,
                    ),
                )
            }
            assertSame(secondOpen, gate.state.value)

            assertTrue(gate.close(secondOpen))
            val idle3 = gate.currentIdle()
            assertNotSame(idle2, idle3)
            assertNotEquals(idle2.landingToken, idle3.landingToken)
        }
    }

    @Test
    fun `stale support back after reopen or other destination is rejected and old landing callback cannot steal route`() {
        val gate = BorrowerLandingDestinationGate(expectedOwner = borrowerKeyA)
        val auth = borrowerState(borrowerKeyA)
        val initialIdle = gate.currentIdle()

        val firstSupportOpen = gate.tryOpen(
            expectedIdle = initialIdle,
            capturedOwner = borrowerKeyA,
            destination = LandingDestination.SUPPORT,
            authenticatedState = auth,
            liveSessionState = auth,
            hasLiveSessionOwner = true,
            isLoanFormOpen = false,
            isStatusOpen = false,
        )!!
        assertEquals(LandingDestination.SUPPORT, firstSupportOpen.destination)
        assertTrue(gate.close(firstSupportOpen))
        assertFalse(gate.close(firstSupportOpen))

        val idleAfterFirstSupport = gate.currentIdle()
        // Old landing callback captured before first open cannot steal the route.
        listOf(
            LandingDestination.SUPPORT,
            LandingDestination.REVIEW,
            LandingDestination.VALUATION,
        ).forEach { dest ->
            assertNull(
                gate.tryOpen(
                    expectedIdle = initialIdle,
                    capturedOwner = borrowerKeyA,
                    destination = dest,
                    authenticatedState = auth,
                    liveSessionState = auth,
                    hasLiveSessionOwner = true,
                    isLoanFormOpen = false,
                    isStatusOpen = false,
                ),
            )
        }
        assertSame(idleAfterFirstSupport, gate.state.value)

        // Reopen SUPPORT with fresh idle; stale Back from first SUPPORT open is rejected.
        val reopenedSupport = gate.tryOpen(
            expectedIdle = idleAfterFirstSupport,
            capturedOwner = borrowerKeyA,
            destination = LandingDestination.SUPPORT,
            authenticatedState = auth,
            liveSessionState = auth,
            hasLiveSessionOwner = true,
            isLoanFormOpen = false,
            isStatusOpen = false,
        )!!
        assertFalse(gate.close(firstSupportOpen))
        assertFalse(gate.close(reopenedSupport.copy()))
        assertFalse(gate.close(reopenedSupport.copy(owner = borrowerKeyB)))
        assertFalse(gate.close(reopenedSupport.copy(openingToken = firstSupportOpen.openingToken)))
        assertSame(reopenedSupport, gate.state.value)

        // Old landing callbacks cannot steal route while reopened SUPPORT is active.
        assertNull(
            gate.tryOpen(
                expectedIdle = initialIdle,
                capturedOwner = borrowerKeyA,
                destination = LandingDestination.REVIEW,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertNull(
            gate.tryOpen(
                expectedIdle = idleAfterFirstSupport,
                capturedOwner = borrowerKeyA,
                destination = LandingDestination.VALUATION,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertSame(reopenedSupport, gate.state.value)
        assertTrue(gate.close(reopenedSupport))

        // Open REVIEW; stale SUPPORT Back callbacks and old landing callbacks are rejected.
        val idleAfterReopen = gate.currentIdle()
        val reviewOpen = gate.tryOpen(
            expectedIdle = idleAfterReopen,
            capturedOwner = borrowerKeyA,
            destination = LandingDestination.REVIEW,
            authenticatedState = auth,
            liveSessionState = auth,
            hasLiveSessionOwner = true,
            isLoanFormOpen = false,
            isStatusOpen = false,
        )!!
        assertFalse(gate.close(firstSupportOpen))
        assertFalse(gate.close(reopenedSupport))
        assertNull(
            gate.tryOpen(
                expectedIdle = idleAfterFirstSupport,
                capturedOwner = borrowerKeyA,
                destination = LandingDestination.SUPPORT,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertSame(reviewOpen, gate.state.value)
        assertTrue(gate.close(reviewOpen))

        // Open VALUATION; stale SUPPORT Back and old landing callback remain rejected.
        val idleAfterReview = gate.currentIdle()
        val valuationOpen = gate.tryOpen(
            expectedIdle = idleAfterReview,
            capturedOwner = borrowerKeyA,
            destination = LandingDestination.VALUATION,
            authenticatedState = auth,
            liveSessionState = auth,
            hasLiveSessionOwner = true,
            isLoanFormOpen = false,
            isStatusOpen = false,
        )!!
        assertFalse(gate.close(reopenedSupport))
        assertNull(
            gate.tryOpen(
                expectedIdle = idleAfterReopen,
                capturedOwner = borrowerKeyA,
                destination = LandingDestination.SUPPORT,
                authenticatedState = auth,
                liveSessionState = auth,
                hasLiveSessionOwner = true,
                isLoanFormOpen = false,
                isStatusOpen = false,
            ),
        )
        assertSame(valuationOpen, gate.state.value)
        assertTrue(gate.close(valuationOpen))
    }
}
