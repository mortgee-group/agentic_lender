package com.mortgee.al_mobile.ui.messaging

import com.mortgee.al_mobile.data.network.ConversationType
import com.mortgee.al_mobile.data.network.ConversationType.BROKER
import com.mortgee.al_mobile.data.network.ConversationType.UNDERWRITER
import com.mortgee.al_mobile.data.repository.ConversationStartOutcome
import com.mortgee.al_mobile.data.session.SessionKey
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationStartViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val key = SessionKey("fixture", 1)
    private val renewed = key.copy(generation = 2)
    private val app = "App_1"

    private class Call(
        val key: SessionKey,
        val appId: String,
        val type: ConversationType,
        val reply: Continuation<ConversationStartOutcome>,
    )

    private val calls = mutableListOf<Call>()
    private val vm by lazy {
        ConversationStartViewModel { session, id, type ->
            // Deliberately non-cooperative so stale results can arrive after cancellation.
            suspendCoroutine { calls += Call(session, id, type, it) }
        }
    }

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun select(
        session: SessionKey = key,
        id: String = app,
        type: ConversationType = BROKER,
    ) = vm.activate(session, id, listOf(type), type)

    private fun routeId() = (vm.state.value.status as StartStatus.Confirmed).routeId

    @Test
    fun requiresExactScopeAndMembershipAndLocksBeforeDispatch() = runTest(dispatcher) {
        select()
        vm.open(key, " ")
        select(id = " ")
        vm.open(key, app)
        select(renewed)
        select(key.copy(uid = "other"))
        select(id = app.lowercase())
        vm.activate(key, app, emptyList(), BROKER)
        vm.activate(key, app, listOf(UNDERWRITER), BROKER)
        runCurrent()
        assertTrue(calls.isEmpty())
        val allowed = mutableListOf(BROKER, UNDERWRITER)
        vm.activate(key, app, allowed, UNDERWRITER)
        allowed.clear()
        assertEquals(StartStatus.Starting, vm.state.value.status)
        select()
        runCurrent()
        vm.open(key, app)
        select(type = UNDERWRITER)
        runCurrent()
        val call = calls.single()
        assertEquals(key, call.key)
        assertEquals(app, call.appId)
        assertEquals(UNDERWRITER, call.type)
        call.reply.resume(ConversationStartOutcome.Denied(403))
        runCurrent()
        assertEquals(StartStatus.Denied(403), vm.state.value.status)
        assertEquals(1, calls.size)
        select()
        runCurrent()
        calls[1].reply.resume(ConversationStartOutcome.Rejected(409))
        runCurrent()
        assertEquals(StartStatus.Rejected(409), vm.state.value.status)
    }

    @Test
    fun invalidApplicationIdHasDistinctInputStatus() = runTest(dispatcher) {
        vm.open(key, app)
        select()
        runCurrent()
        calls.single().reply.resume(ConversationStartOutcome.InvalidApplicationId)
        runCurrent()
        assertEquals(StartStatus.InvalidApplicationId, vm.state.value.status)
    }

    @Test
    fun receiptIsScopedConsumableOnceAndNeverReused() = runTest(dispatcher) {
        vm.open(key, app)
        select()
        runCurrent()
        calls.single().reply.resume(ConversationStartOutcome.Confirmed("receipt_1"))
        runCurrent()
        val first = routeId()
        assertFalse(vm.state.value.toString().contains("receipt_1"))
        select()
        runCurrent()
        assertEquals(1, calls.size)
        assertNull(vm.consumeRoute(renewed, app, BROKER, first))
        assertNull(vm.consumeRoute(key, "other", BROKER, first))
        assertNull(vm.consumeRoute(key, app, UNDERWRITER, first))
        assertNull(vm.consumeRoute(key, app, BROKER, first + 1))
        assertEquals("receipt_1", vm.consumeRoute(key, app, BROKER, first))
        assertNull(vm.consumeRoute(key, app, BROKER, first))
        select()
        runCurrent()
        calls[1].reply.resume(ConversationStartOutcome.Confirmed("discard"))
        runCurrent()
        val second = routeId()
        assertTrue(second > first)
        vm.open(key, null)
        vm.open(key, app)
        assertNull(vm.consumeRoute(key, app, BROKER, second))
        select()
        runCurrent()
        calls[2].reply.resume(ConversationStartOutcome.Confirmed("fresh"))
        runCurrent()
        assertTrue(routeId() > second)
        assertNull(vm.consumeRoute(key, app, BROKER, second))
        assertEquals("fresh", vm.consumeRoute(key, app, BROKER, routeId()))
    }

    @Test
    fun unknownSurvivesCloseAndOtherApplicationsOnlyForThatType() = runTest(dispatcher) {
        vm.open(key, app)
        select()
        runCurrent()
        calls.single().reply.resume(ConversationStartOutcome.Unconfirmed)
        runCurrent()
        vm.open(key, null)
        assertEquals(ConversationStartUiState(), vm.state.value)
        vm.open(key, "other")
        select(id = "other")
        runCurrent()
        calls[1].reply.resume(ConversationStartOutcome.Denied(401))
        runCurrent()
        vm.open(key, app)
        assertEquals(setOf(BROKER), vm.state.value.unresolvedTypes)
        select()
        assertEquals(StartStatus.Unconfirmed, vm.state.value.status)
        select(type = UNDERWRITER)
        runCurrent()
        assertEquals(UNDERWRITER, calls[2].type)
        calls[2].reply.resume(ConversationStartOutcome.Confirmed("bad/id"))
        runCurrent()
        assertEquals(StartStatus.Unconfirmed, vm.state.value.status)
        assertEquals(setOf(BROKER, UNDERWRITER), vm.state.value.unresolvedTypes)
        vm.open(null, null)
        vm.open(renewed, app)
        assertTrue(vm.state.value.unresolvedTypes.isEmpty())
    }

    @Test
    fun lateSuccessAfterCloseCannotUnlockReopenedSelection() = runTest(dispatcher) {
        vm.open(key, app)
        select()
        runCurrent()
        vm.open(key, null)
        vm.open(key, app)
        select()
        calls.single().reply.resume(ConversationStartOutcome.Confirmed("late"))
        runCurrent()
        select()
        runCurrent()
        assertEquals(1, calls.size)
        assertEquals(StartStatus.Unconfirmed, vm.state.value.status)
        assertNull(vm.consumeRoute(key, app, BROKER, 1))
    }

    @Test
    fun oldAccountCannotPublishOrClearNewRequest() = runTest(dispatcher) {
        vm.open(key, app)
        select()
        runCurrent()
        val other = SessionKey("other", 3)
        vm.open(other, app)
        select()
        select(other)
        runCurrent()
        assertEquals(other, calls[1].key)
        calls.first().reply.resume(ConversationStartOutcome.Confirmed("old"))
        runCurrent()
        assertEquals(StartStatus.Starting, vm.state.value.status)
        calls[1].reply.resume(ConversationStartOutcome.StaleSession)
        runCurrent()
        assertEquals(ConversationStartUiState(), vm.state.value)
        assertEquals(2, calls.size)
    }

    @Test
    fun cancellationOrCancelledReturnLeavesUnknownLocked() = runTest(dispatcher) {
        vm.open(key, app)
        select()
        runCurrent()
        calls.single().reply.context[Job]!!.cancel()
        calls.single().reply.resume(ConversationStartOutcome.Confirmed("cancelled"))
        runCurrent()
        assertEquals(StartStatus.Unconfirmed, vm.state.value.status)
        select(type = UNDERWRITER)
        runCurrent()
        calls[1].reply.resumeWithException(CancellationException())
        runCurrent()
        vm.open(key, null)
        vm.open(key, app)
        select()
        select(type = UNDERWRITER)
        runCurrent()
        assertEquals(2, calls.size)
        assertEquals(setOf(BROKER, UNDERWRITER), vm.state.value.unresolvedTypes)
    }
}
