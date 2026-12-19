package com.mortgee.al_mobile.ui.messaging

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ConversationMessageDto
import com.mortgee.al_mobile.data.network.ConversationMessagePageDto
import com.mortgee.al_mobile.data.network.PrivateTokenException
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.messaging.ConversationHistoryUiState.*
import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationHistoryViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val key = SessionKey("user", 1)
    private val owner = HistoryOwner(key, "thread")
    private val newest = ConversationMessageDto("b", "thread", "peer", " raw ", "2026-01-01T10:00:00Z")
    private val middle = newest.copy(messageId = "z", senderId = "user", message = "second")
    private val oldest = newest.copy(messageId = "a", createdAt = "2026-01-01T09:00:00Z")
    private val page = ConversationMessagePageDto("thread", listOf(newest, middle, oldest), "opaque+/=")

    private data class Call(
        val owner: HistoryOwner,
        val limit: Int?,
        val cursor: String?,
        val reply: Continuation<Result<ConversationMessagePageDto>>,
    )

    private val calls = mutableListOf<Call>()
    // Deliberately ignores cancellation so a superseded request can still return.
    private val vm by lazy {
        ConversationHistoryViewModel { session, id, limit, cursor ->
            suspendCoroutine { calls += Call(HistoryOwner(session, id), limit, cursor, it) }
        }
    }

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun initialAndRefreshUseExactFirstPageArgumentsAndKeepServerOrder() = runTest(dispatcher) {
        assertEquals(Initial, vm.state.value)
        vm.open(key, "thread")
        vm.refresh()
        runCurrent()
        vm.open(key, "thread")
        vm.refresh()
        runCurrent()
        assertEquals(Loading(owner, null), vm.state.value)
        calls.single().reply.resume(Result.success(page))
        runCurrent()
        assertEquals(Loaded(owner, page), vm.state.value)

        vm.refresh()
        vm.refresh()
        runCurrent()
        assertEquals(Loading(owner, page), vm.state.value)
        assertEquals(listOf(owner, owner), calls.map { it.owner })
        assertTrue(calls.all { it.limit == null && it.cursor == null })
        val updated = page.copy(messages = listOf(middle, newest), nextCursor = null)
        calls.last().reply.resume(Result.success(updated.copy(messages = updated.messages + middle)))
        runCurrent()
        assertEquals(Loaded(owner, updated), vm.state.value)
    }

    @Test
    fun failureRetryAndEmptyAreDistinct() = runTest(dispatcher) {
        vm.open(key, "thread")
        runCurrent()
        calls.single().reply.resume(Result.failure(IOException()))
        runCurrent()
        assertEquals(Failed(owner, null), vm.state.value)
        vm.refresh()
        runCurrent()
        calls.last().reply.resume(Result.success(page.copy(messages = emptyList())))
        runCurrent()
        assertEquals(Empty(owner, page.nextCursor), vm.state.value)
    }

    @Test
    fun failedRefreshRetainsPageUntilStaleSessionClearsIt() = runTest(dispatcher) {
        vm.open(key, "thread")
        runCurrent()
        calls.single().reply.resume(Result.success(page))
        runCurrent()
        vm.refresh()
        runCurrent()
        calls.last().reply.resume(Result.failure(IOException()))
        runCurrent()
        assertEquals(Failed(owner, page), vm.state.value)
        vm.refresh()
        runCurrent()
        calls.last().reply.resume(Result.failure(PrivateTokenException.StaleSession(key, null)))
        runCurrent()
        assertEquals(Initial, vm.state.value)
        vm.refresh()
        runCurrent()
        assertEquals(3, calls.size)
    }

    @Test
    fun signOutClearsHistoryAndLateRefreshCannotOverwriteReopenedThread() = runTest(dispatcher) {
        vm.open(key, "thread")
        runCurrent()
        calls.single().reply.resume(Result.success(page))
        runCurrent()
        vm.refresh()
        runCurrent()
        val late = calls.last().reply
        vm.open(null, "thread")
        assertEquals(Initial, vm.state.value)
        assertTrue(late.context[Job]!!.isCancelled)
        vm.refresh()
        runCurrent()
        assertEquals(2, calls.size)
        vm.open(key, "thread")
        runCurrent()
        assertEquals(Loading(owner, null), vm.state.value)
        calls.last().reply.resume(Result.success(page.copy(messages = emptyList(), nextCursor = null)))
        runCurrent()
        late.resume(Result.success(page))
        runCurrent()
        assertEquals(Empty(owner, null), vm.state.value)
    }

    @Test
    fun generationAccountAndConversationSwitchDiscardHistoryAndIgnoreLateResults() = runTest(dispatcher) {
        vm.open(key, "thread")
        runCurrent()
        calls.single().reply.resume(Result.success(page))
        runCurrent()
        val renewed = key.copy(generation = 2)
        val other = renewed.copy(uid = "other")
        for (next in listOf(HistoryOwner(renewed, "thread"), HistoryOwner(other, "thread"), HistoryOwner(other, "new"))) {
            vm.refresh()
            runCurrent()
            val late = calls.last().reply
            vm.open(next.key, next.conversationId)
            assertEquals(Loading(next, null), vm.state.value)
            assertTrue(late.context[Job]!!.isCancelled)
            runCurrent()
            assertEquals(next, calls.last().owner)
            val current = page.copy(conversationId = next.conversationId, messages = listOf(
                newest.copy(conversationId = next.conversationId, message = next.key.toString()),
            ))
            calls.last().reply.resume(Result.success(current))
            runCurrent()
            late.resume(Result.success(page))
            runCurrent()
            assertEquals(Loaded(next, current), vm.state.value)
        }
    }

    private fun authenticated(
        sessionKey: SessionKey,
        role: BackendRole = BackendRole.BORROWER,
        uid: String = sessionKey.uid,
        displayName: String? = null,
    ): SessionState.Authenticated = SessionState.Authenticated(
        key = sessionKey,
        uid = uid,
        email = "${sessionKey.uid}@example.com",
        role = role,
        displayName = displayName,
    )

    private fun observedVm(sessions: MutableStateFlow<SessionState>): ConversationHistoryViewModel =
        ConversationHistoryViewModel(sessions) { session, id, limit, cursor ->
            suspendCoroutine { calls += Call(HistoryOwner(session, id), limit, cursor, it) }
        }

    @Test
    fun sessionObserverClearsUnmountedHistoryOnSignOutRoleChangeAndAccountSwitch() = runTest(dispatcher) {
        val sessions = MutableStateFlow<SessionState>(authenticated(key))
        val observed = observedVm(sessions)
        observed.open(key, "thread")
        runCurrent()
        calls.single().reply.resume(Result.success(page))
        runCurrent()
        assertEquals(Loaded(owner, page), observed.state.value)
        assertTrue(observed.owns(owner))

        observed.refresh()
        runCurrent()
        val lateSignOut = calls.last().reply
        sessions.value = SessionState.SignedOut
        assertFalse(observed.owns(owner))
        runCurrent()
        assertEquals(Initial, observed.state.value)
        assertTrue(lateSignOut.context[Job]!!.isCancelled)
        lateSignOut.resume(Result.success(page))
        runCurrent()
        assertEquals(Initial, observed.state.value)

        val keyGen2 = key.copy(generation = 2)
        val ownerGen2 = HistoryOwner(keyGen2, "thread")
        sessions.value = authenticated(keyGen2)
        runCurrent()
        observed.open(keyGen2, "thread")
        runCurrent()
        calls.last().reply.resume(Result.success(page))
        runCurrent()
        assertTrue(observed.owns(ownerGen2))
        sessions.value = authenticated(keyGen2, role = BackendRole.BROKER)
        assertFalse(observed.owns(ownerGen2))
        runCurrent()
        assertEquals(Initial, observed.state.value)

        val keyA = SessionKey("userA", 3)
        val keyB = SessionKey("userB", 4)
        val ownerA = HistoryOwner(keyA, "thread")
        val ownerB = HistoryOwner(keyB, "thread")
        sessions.value = authenticated(keyA)
        runCurrent()
        observed.open(keyA, "thread")
        runCurrent()
        calls.last().reply.resume(Result.success(page))
        runCurrent()
        assertTrue(observed.owns(ownerA))
        sessions.value = authenticated(keyB)
        assertFalse(observed.owns(ownerA))
        assertFalse(observed.owns(ownerB))
        runCurrent()
        assertEquals(Initial, observed.state.value)
    }

    @Test
    fun imperativeChecksBlockStaleActionsAndLateACallbackCannotClearActiveB() = runTest(dispatcher) {
        val keyA = SessionKey("userA", 1)
        val keyB = SessionKey("userB", 2)
        val ownerA = HistoryOwner(keyA, "thread")
        val ownerB = HistoryOwner(keyB, "thread")
        val sessions = MutableStateFlow<SessionState>(authenticated(keyA))
        val observed = observedVm(sessions)
        observed.open(keyA, "thread")
        runCurrent()
        val lateA = calls.single().reply

        sessions.value = authenticated(keyB)
        assertFalse(observed.owns(ownerA))
        observed.open(keyA, "other")
        assertEquals(Initial, observed.state.value)
        assertTrue(lateA.context[Job]!!.isCancelled)
        assertEquals(1, calls.size)

        observed.open(keyB, "thread")
        runCurrent()
        assertEquals(Loading(ownerB, null), observed.state.value)
        assertEquals(2, calls.size)
        assertEquals(ownerB, calls.last().owner)
        assertTrue(observed.owns(ownerB))

        observed.open(keyA, "thread")
        runCurrent()
        assertEquals(Loading(ownerB, null), observed.state.value)
        assertFalse(calls.last().reply.context[Job]!!.isCancelled)

        lateA.resume(Result.failure(PrivateTokenException.StaleSession(keyA, keyB)))
        runCurrent()
        assertEquals(Loading(ownerB, null), observed.state.value)
        assertFalse(calls.last().reply.context[Job]!!.isCancelled)

        val pageB = page.copy(messages = listOf(newest.copy(message = "forB")))
        calls.last().reply.resume(Result.success(pageB))
        runCurrent()
        assertEquals(Loaded(ownerB, pageB), observed.state.value)
        assertTrue(observed.owns(ownerB))

        observed.refresh()
        runCurrent()
        val inFlightB = calls.last().reply
        sessions.value = SessionState.SignedOut
        inFlightB.resume(Result.success(page))
        runCurrent()
        assertEquals(Initial, observed.state.value)
        assertFalse(observed.owns(ownerB))
    }

    @Test
    fun sameActiveKeyPreservesLoadedStateAndInFlightRequest() = runTest(dispatcher) {
        val sessions = MutableStateFlow<SessionState>(authenticated(key))
        val observed = observedVm(sessions)
        observed.open(key, "thread")
        runCurrent()
        val firstCall = calls.single().reply

        sessions.value = authenticated(key, displayName = "Updated Name")
        runCurrent()
        assertEquals(Loading(owner, null), observed.state.value)
        assertFalse(firstCall.context[Job]!!.isCancelled)

        firstCall.resume(Result.success(page))
        runCurrent()
        assertEquals(Loaded(owner, page), observed.state.value)
        assertTrue(observed.owns(owner))

        sessions.value = authenticated(key, displayName = "Again")
        runCurrent()
        assertEquals(Loaded(owner, page), observed.state.value)
        assertTrue(observed.owns(owner))
        observed.open(key, "thread")
        runCurrent()
        assertEquals(1, calls.size)
    }
}
