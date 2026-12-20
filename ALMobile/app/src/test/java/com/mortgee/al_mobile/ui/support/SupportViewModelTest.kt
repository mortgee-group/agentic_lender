package com.mortgee.al_mobile.ui.support

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.SupportRequestReceiptDto
import com.mortgee.al_mobile.data.repository.SupportSubmitResult
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SupportViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val key = SessionKey("synthetic", 1)
    private val next = key.copy(generation = 2)
    private val session = SessionState.Authenticated(key, key.uid, "a@example.invalid", BackendRole.BORROWER)
    private val sessions = MutableStateFlow<SessionState>(session)
    private val reply = CompletableDeferred<SupportSubmitResult>()
    private val calls = mutableListOf<SessionKey>()
    private val receipt = SupportRequestReceiptDto("sample", "SUBMITTED", "2026-12-19T10:00:00Z")

    @Before
    fun setup() = Dispatchers.setMain(dispatcher)

    @After
    fun reset() = Dispatchers.resetMain()

    private fun form() = SupportViewModel(sessions) { owner, _ ->
        calls.add(owner)
        withContext(NonCancellable) { reply.await() }
    }

    private fun SupportViewModel.fill(): SupportDraft {
        edit(key, state.value, "Help", "  Question  ")
        return state.value
    }

    @Test
    fun dirtyBackAndDiscardAreBoundToOneSnapshot() = runTest(dispatcher) {
        val vm = form()
        assertEquals(SupportBack.Leave, vm.back(key, vm.state.value))
        val first = vm.fill()
        assertEquals(SupportBack.ConfirmDiscard, vm.back(key, first))
        vm.edit(key, first, "Changed", first.message)
        assertFalse(vm.discard(key, first))
        assertEquals("Changed", vm.state.value.subject)
        assertTrue(vm.discard(key, vm.state.value))
        assertFalse(vm.state.value.dirty)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun wrongRouteAndStaleCallbacksCannotDispatchEvenBeforeSessionCollectorRuns() = runTest(dispatcher) {
        val vm = form()
        val snapshot = vm.fill()
        vm.submit(next, snapshot)
        assertSame(snapshot, vm.state.value)
        sessions.value = session.copy(key = next)
        vm.submit(key, snapshot)
        assertFalse(vm.discard(key, snapshot))
        assertFalse(vm.owns(key, snapshot))
        runCurrent()
        vm.edit(key, snapshot, "Old", "Old")
        assertTrue(vm.owns(next, vm.state.value))
        assertFalse(vm.state.value.dirty)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun roleLossBeforeQueuedSendClearsOwnerAndBlocksDispatch() = runTest(dispatcher) {
        val vm = form()
        vm.submit(key, vm.fill())
        sessions.value = session.copy(role = BackendRole.BROKER)
        runCurrent()
        assertNull(vm.state.value.owner)
        assertFalse(vm.state.value.dirty)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun sendingBlocksExitAndUnknownSurvivesBackWithoutRetry() = runTest(dispatcher) {
        val vm = form()
        val original = vm.fill()
        vm.submit(key, original)
        vm.submit(key, original)
        assertEquals(SupportBack.Stay, vm.back(key, vm.state.value))
        runCurrent()
        reply.complete(SupportSubmitResult.Unknown)
        runCurrent()
        val locked = vm.state.value
        assertSame(SupportStatus.Unknown, locked.status)
        assertEquals(SupportBack.Leave, vm.back(key, locked))
        assertFalse(vm.discard(key, locked))
        vm.edit(key, locked, "Changed", "Changed")
        vm.submit(key, locked)
        runCurrent()
        assertSame(locked, vm.state.value)
        assertEquals("  Question  ", locked.message)
        assertEquals(listOf(key), calls)
    }

    @Test
    fun lateReceiptCannotReplaceNewGenerationDraft() = runTest(dispatcher) {
        val vm = form()
        vm.submit(key, vm.fill())
        runCurrent()
        assertEquals(listOf(key), calls)
        sessions.value = session.copy(key = next)
        runCurrent()
        vm.edit(next, vm.state.value, "Fresh", "Another question")
        val fresh = vm.state.value
        reply.complete(SupportSubmitResult.Submitted(key, receipt))
        runCurrent()
        assertSame(fresh, vm.state.value)
        assertEquals("Fresh", fresh.subject)
        sessions.value = SessionState.SignedOut
        runCurrent()
        assertNull(vm.state.value.owner)
        assertFalse(vm.state.value.dirty)
    }
}
