package com.mortgee.al_mobile.ui.note

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.repository.MortgageNoteStatus
import com.mortgee.al_mobile.data.repository.TokenizationReadOutcome
import com.mortgee.al_mobile.data.repository.TokenizationReadScope
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TokenizationNoteOwnerTest {
    private val key = SessionKey("fixture", 1)
    private val first = TokenizationReadScope(key, "app_one")
    private val second = first.copy(applicationId = "app_two")
    private fun auth(k: SessionKey = key, role: BackendRole = BackendRole.BORROWER) =
        SessionState.Authenticated(k, k.uid, "fixture@example.invalid", role)
    private val sessions = MutableStateFlow<SessionState>(auth())
    private var authorized: TokenizationReadScope? = first
    private val guard: (TokenizationReadScope) -> Boolean = { it == authorized }
    private val calls = mutableListOf<TokenizationReadScope>()
    private var reply: suspend (TokenizationReadScope) -> TokenizationReadOutcome =
        { TokenizationReadOutcome.Current(it, MortgageNoteStatus.PENDING) }

    private fun owner(scope: CoroutineScope) = TokenizationNoteOwner(sessions, scope) { requested, current ->
        assertTrue(current(requested))
        calls += requested
        reply(requested)
    }

    @Test fun oneReadOnEntryExplicitRefreshOnlyAndDuplicateTapBlocked() = runTest {
        val gate = CompletableDeferred<Unit>()
        reply = { gate.await(); TokenizationReadOutcome.Current(it, MortgageNoteStatus.PENDING) }
        val owner = owner(backgroundScope)
        val selection = checkNotNull(owner.open(first, guard))
        assertTrue(owner.state.value.loading)
        assertSame(selection, owner.open(first, guard))
        owner.refresh(selection)
        runCurrent()
        assertEquals(listOf(first), calls)
        gate.complete(Unit); runCurrent()
        assertEquals(MortgageNoteStatus.PENDING, owner.state.value.status)
        advanceTimeBy(60_000); runCurrent()
        assertEquals(1, calls.size)
        reply = { TokenizationReadOutcome.Current(it, MortgageNoteStatus.COMPLETED_STORED) }
        owner.refresh(selection); owner.refresh(selection); runCurrent()
        assertEquals(MortgageNoteStatus.COMPLETED_STORED, owner.state.value.status)
        assertEquals(2, calls.size)
    }

    @Test fun everyReadResultRemainsDistinctAndNoAutomaticRetry() = runTest {
        val owner = owner(backgroundScope)
        val selection = checkNotNull(owner.open(first, guard))
        runCurrent()
        for (status in MortgageNoteStatus.entries) {
            reply = { TokenizationReadOutcome.Current(it, status) }
            owner.refresh(selection); runCurrent()
            assertEquals(status, owner.state.value.status)
        }
        reply = { TokenizationReadOutcome.Current(second, MortgageNoteStatus.COMPLETED_STORED) }
        owner.refresh(selection); runCurrent()
        assertEquals(MortgageNoteStatus.UNAVAILABLE, owner.state.value.status)
        reply = { throw IllegalStateException("synthetic") }
        owner.refresh(selection); runCurrent()
        assertEquals(MortgageNoteStatus.UNAVAILABLE, owner.state.value.status)
        assertEquals(8, calls.size)
    }

    @Test fun staleApplicationResultCannotPublishAfterSelectionChange() = runTest {
        val gate = CompletableDeferred<Unit>()
        reply = { scope -> withContext(NonCancellable) { gate.await() }; TokenizationReadOutcome.Current(scope, MortgageNoteStatus.COMPLETED_STORED) }
        val owner = owner(backgroundScope)
        val old = checkNotNull(owner.open(first, guard)); runCurrent()
        authorized = second
        val fresh = checkNotNull(owner.open(second, guard))
        reply = { TokenizationReadOutcome.Current(it, MortgageNoteStatus.NOT_RETURNED) }
        runCurrent()
        gate.complete(Unit); runCurrent()
        assertFalse(owner.owns(old))
        assertTrue(owner.owns(fresh))
        assertEquals(MortgageNoteStatus.NOT_RETURNED, owner.state.value.status)
    }

    @Test fun sessionGenerationOrAuthorizationLossClearsStateAndLateResult() = runTest {
        val gate = CompletableDeferred<Unit>()
        reply = { scope -> withContext(NonCancellable) { gate.await() }; TokenizationReadOutcome.Current(scope, MortgageNoteStatus.COMPLETED_STORED) }
        val owner = owner(backgroundScope)
        val old = checkNotNull(owner.open(first, guard)); runCurrent()
        sessions.value = auth(key.copy(generation = 2))
        runCurrent()
        gate.complete(Unit); runCurrent()
        assertFalse(owner.owns(old))
        assertNull(owner.state.value.selection)
        assertNull(owner.state.value.status)
        sessions.value = auth()
        reply = { TokenizationReadOutcome.Current(it, MortgageNoteStatus.PENDING) }
        val active = checkNotNull(owner.open(first, guard)); runCurrent()
        authorized = second
        owner.recheckSelection()
        assertFalse(owner.owns(active))
        assertNull(owner.state.value.selection)
    }

    @Test fun staffOrUnownedSelectionCannotReadAndStaleBackCannotCloseNewSelection() = runTest {
        val owner = owner(backgroundScope)
        sessions.value = auth(role = BackendRole.BROKER)
        assertNull(owner.open(first, guard))
        sessions.value = auth()
        assertNull(owner.open(second, guard))
        assertTrue(calls.isEmpty())
        val old = checkNotNull(owner.open(first, guard)); runCurrent()
        owner.close(old)
        val fresh = checkNotNull(owner.open(first, guard)); runCurrent()
        assertNotSame(old, fresh)
        owner.close(old)
        assertTrue(owner.owns(fresh))
        assertEquals(2, calls.size)
    }

    @Test fun synchronousLoadingObserverClosingBeforeDispatchStopsTheRead() = runTest {
        val owner = owner(backgroundScope)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            owner.state.collect { snapshot ->
                if (snapshot.loading) snapshot.selection?.let(owner::close)
            }
        }
        assertNull(owner.open(first, guard))
        runCurrent()
        assertTrue(calls.isEmpty())
        assertNull(owner.state.value.selection)
    }
}
