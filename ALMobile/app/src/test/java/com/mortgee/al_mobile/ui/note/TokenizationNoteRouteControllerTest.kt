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
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TokenizationNoteRouteControllerTest {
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

    private fun controller(scope: CoroutineScope): TokenizationNoteRouteController {
        val owner = TokenizationNoteOwner(sessions, scope) { requested, current ->
            assertTrue(current(requested))
            calls += requested
            reply(requested)
        }
        return TokenizationNoteRouteController(owner, sessions, scope)
    }

    @Test fun sameRouteRecreationDoesNotReadAndManualRefreshIsSingle() = runTest {
        val controller = controller(backgroundScope)
        val token = Any()
        controller.enter(first, token, guard); runCurrent()
        val handle = checkNotNull(controller.owner.state.value.selection)
        controller.enter(first, token, guard); runCurrent()
        assertSame(handle, controller.owner.state.value.selection)
        assertEquals(listOf(first), calls)
        reply = { TokenizationReadOutcome.Current(it, MortgageNoteStatus.COMPLETED_STORED) }
        controller.refresh(first, token, handle); controller.refresh(first, token, handle); runCurrent()
        assertEquals(MortgageNoteStatus.COMPLETED_STORED, controller.owner.state.value.status)
        assertEquals(2, calls.size)
    }

    @Test fun ownershipRevokedBeforeQueuedGetAndRestoredDoesNotAutoRead() = runTest {
        val controller = controller(backgroundScope)
        val token = Any()
        controller.enter(first, token, guard)
        authorized = null
        controller.updateAuthorization(first, token, guard); runCurrent()
        assertTrue(calls.isEmpty())
        assertNull(controller.owner.state.value.selection)
        authorized = first
        controller.updateAuthorization(first, token, guard); runCurrent()
        assertTrue(calls.isEmpty())
    }

    @Test fun staleRouteTokenCannotRefreshOrCloseReopenedApplication() = runTest {
        val controller = controller(backgroundScope)
        val old = Any()
        controller.enter(first, old, guard); runCurrent()
        val stale = checkNotNull(controller.owner.state.value.selection)
        controller.leave(first, old)
        val fresh = Any()
        controller.enter(first, fresh, guard); runCurrent()
        val current = checkNotNull(controller.owner.state.value.selection)
        controller.refresh(first, old, stale)
        controller.leave(first, old)
        runCurrent()
        assertTrue(controller.owns(first, fresh, current))
        assertEquals(2, calls.size)
        controller.leave(first, fresh)
        assertNull(controller.owner.state.value.selection)
    }

    @Test fun lateAccountOrApplicationResultCannotPublishAfterNewRoute() = runTest {
        val controller = controller(backgroundScope)
        val gate = CompletableDeferred<Unit>()
        reply = { scope -> withContext(NonCancellable) { gate.await() }; TokenizationReadOutcome.Current(scope, MortgageNoteStatus.COMPLETED_STORED) }
        val old = Any()
        controller.enter(first, old, guard); runCurrent()
        val stale = checkNotNull(controller.owner.state.value.selection)
        authorized = second
        reply = { TokenizationReadOutcome.Current(it, MortgageNoteStatus.NOT_RETURNED) }
        val fresh = Any()
        controller.enter(second, fresh, guard); runCurrent()
        gate.complete(Unit); runCurrent()
        assertFalse(controller.owns(first, old, stale))
        assertEquals(MortgageNoteStatus.NOT_RETURNED, controller.owner.state.value.status)
        sessions.value = auth(key.copy(generation = 2))
        runCurrent()
        assertNull(controller.owner.state.value.selection)
    }

    @Test fun unauthorizedNewRouteClearsOldDataAndRetiredTokenCannotAutoReopen() = runTest {
        val controller = controller(backgroundScope)
        controller.enter(first, Any(), guard); runCurrent()
        assertEquals(MortgageNoteStatus.PENDING, controller.owner.state.value.status)
        val blocked = Any()
        controller.enter(second, blocked, guard); runCurrent()
        assertNull(controller.owner.state.value.selection)
        assertNull(controller.owner.state.value.status)
        authorized = second
        controller.enter(second, blocked, guard); runCurrent()
        assertEquals(listOf(first), calls)
        controller.enter(second, Any(), guard); runCurrent()
        assertEquals(listOf(first, second), calls)
    }

    @Test fun missingAuthorizationStaffOrWrongGenerationNeverRead() = runTest {
        val controller = controller(backgroundScope)
        controller.enter(second, Any(), guard)
        sessions.value = auth(role = BackendRole.BROKER)
        controller.enter(first, Any(), guard)
        sessions.value = auth(key.copy(generation = 2))
        controller.enter(first, Any(), guard)
        runCurrent()
        assertTrue(calls.isEmpty())
        assertNull(controller.owner.state.value.selection)
    }
}
