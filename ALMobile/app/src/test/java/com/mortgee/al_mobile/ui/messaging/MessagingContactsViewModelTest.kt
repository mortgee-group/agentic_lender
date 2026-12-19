package com.mortgee.al_mobile.ui.messaging

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.model.MessagingContactDto
import com.mortgee.al_mobile.data.network.model.MessagingContactsDto
import com.mortgee.al_mobile.data.repository.MessagingContactsRepository
import com.mortgee.al_mobile.data.repository.MessagingContactsResult
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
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
class MessagingContactsViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val key = SessionKey("borrower", 1L)
    private val session = SessionState.Authenticated(key, key.uid, "a@example.test", BackendRole.BORROWER)
    private val sessions = MutableStateFlow<SessionState>(session)
    private val id = "application /1"
    private val broker = MessagingContactDto("b", "Broker", "broker", "BROKER")
    private val officer = MessagingContactDto("u", "Officer", "underwriter", "UNDERWRITER")
    private val unknown = MessagingContactDto("x", "Other", "future", "NEW_TYPE")
    private val calls = mutableListOf<Pair<SessionKey, String>>()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun loaded(vararg rows: MessagingContactDto) =
        MessagingContactsResult.Loaded(MessagingContactsDto(id, rows.toList()))

    private fun viewModel(reply: suspend () -> MessagingContactsResult) =
        MessagingContactsViewModel(
            MessagingContactsRepository { owner, applicationId ->
                calls.add(owner to applicationId)
                reply()
            },
            sessions,
        )

    @Test
    fun duplicateEntryLoadsExactIdOnceAndPreservesOnlyKnownPairsInServerOrder() = runTest(dispatcher) {
        val response = loaded(officer, unknown, broker.copy(conversationType = "UNDERWRITER"), broker)
        val pending = CompletableDeferred<MessagingContactsResult>()
        val vm = viewModel { pending.await() }
        vm.open(key, id)
        assertEquals(MessagingContactsUiState(key, id, ContactsStatus.Loading), vm.state.value)
        runCurrent()
        vm.open(key, id)
        vm.retry(key, id)
        runCurrent()
        pending.complete(response)
        runCurrent()
        assertEquals(listOf(key to id), calls)
        assertEquals(ContactsStatus.Available(listOf(officer, broker)), vm.state.value.status)
        assertEquals(4, response.data.contacts.size)
        assertFalse(vm.state.value.canRetry)
    }

    @Test
    fun emptyUnsupportedDeniedAndSessionErrorsAreDistinctAndNotRetryable() = runTest(dispatcher) {
        val cases = listOf(
            loaded() to ContactsStatus.Empty,
            loaded(unknown) to ContactsStatus.Unsupported,
            loaded(broker.copy(role = "borrower")) to ContactsStatus.Unsupported,
            MessagingContactsResult.Unavailable to ContactsStatus.Unavailable,
            MessagingContactsResult.SignInRequired to ContactsStatus.SignInRequired,
            MessagingContactsResult.Stale to ContactsStatus.Stale,
        )
        for ((result, expected) in cases) {
            val vm = viewModel { result }
            vm.open(key, id)
            runCurrent()
            assertEquals(expected, vm.state.value.status)
            assertFalse(vm.state.value.canRetry)
            vm.retry(key, id)
            runCurrent()
        }
        assertEquals(cases.size, calls.size)
    }

    @Test
    fun transientFailureRequiresExplicitSameTargetRetry() = runTest(dispatcher) {
        val vm = viewModel {
            if (calls.size == 1) MessagingContactsResult.TransientFailure else loaded(broker)
        }
        vm.open(key, id)
        runCurrent()
        assertTrue(vm.state.value.canRetry)
        vm.open(key, id)
        vm.retry(key, "other")
        vm.retry(key.copy(generation = 2L), id)
        runCurrent()
        assertEquals(1, calls.size)
        vm.retry(key, id)
        vm.retry(key, id)
        runCurrent()
        assertEquals(listOf(key to id, key to id), calls)
        assertEquals(ContactsStatus.Available(listOf(broker)), vm.state.value.status)
    }

    @Test
    fun changingApplicationCancelsOldRequestAndRejectsLateReply() = runTest(dispatcher) {
        var cancelled = false
        val pending = CompletableDeferred<MessagingContactsResult>()
        val vm = viewModel {
            if (calls.size == 1) {
                try {
                    awaitCancellation()
                } catch (_: CancellationException) {
                    cancelled = true
                    loaded(broker)
                }
            } else pending.await()
        }
        vm.open(key, id)
        runCurrent()
        vm.open(key, "other")
        vm.close(key, id)
        runCurrent()
        assertTrue(cancelled)
        assertEquals(MessagingContactsUiState(key, "other", ContactsStatus.Loading), vm.state.value)
        pending.complete(MessagingContactsResult.Loaded(MessagingContactsDto("other", listOf(officer))))
        runCurrent()
        assertEquals(ContactsStatus.Available(listOf(officer)), vm.state.value.status)
        vm.close(key, "other")
        assertEquals(MessagingContactsUiState(), vm.state.value)
    }

    @Test
    fun signOutCancelsPendingWorkAndClearsOwnership() = runTest(dispatcher) {
        var cancelled = false
        val vm = viewModel {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        vm.open(key, id)
        runCurrent()
        sessions.value = SessionState.SignedOut
        runCurrent()
        assertTrue(cancelled)
        assertEquals(MessagingContactsUiState(status = ContactsStatus.SignInRequired), vm.state.value)
        vm.open(key, id)
        runCurrent()
        assertEquals(1, calls.size)
    }

    @Test
    fun newGenerationClearsContactsAndOldCallbacksCannotReplaceCurrentState() = runTest(dispatcher) {
        val vm = viewModel { loaded(broker) }
        vm.open(key, id)
        runCurrent()
        val next = key.copy(generation = 2L)
        sessions.value = session.copy(key = next)
        runCurrent()
        assertEquals(MessagingContactsUiState(status = ContactsStatus.Stale), vm.state.value)
        vm.open(next, id)
        vm.open(key, id)
        runCurrent()
        assertEquals(listOf(key to id, next to id), calls)
        assertEquals(next, vm.state.value.owner)
        assertEquals(ContactsStatus.Available(listOf(broker)), vm.state.value.status)
    }

    @Test
    fun staffSessionCannotFetchBorrowerContacts() = runTest(dispatcher) {
        sessions.value = session.copy(role = BackendRole.BROKER)
        val vm = viewModel { loaded(broker) }
        vm.open(key, id)
        runCurrent()
        assertTrue(calls.isEmpty())
        assertEquals(ContactsStatus.Stale, vm.state.value.status)
    }

    @Test
    fun wrongApplicationResponseNeverDisplaysContacts() = runTest(dispatcher) {
        val vm = viewModel { loaded(broker) }
        vm.open(key, "other")
        runCurrent()
        assertEquals(ContactsStatus.Unavailable, vm.state.value.status)
    }
}
