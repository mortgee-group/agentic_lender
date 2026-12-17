package com.mortgee.al_mobile.ui.loan

import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.network.ApplicationStatusDto
import com.mortgee.al_mobile.data.network.ConversationMetadataDto
import com.mortgee.al_mobile.data.network.ConversationType
import com.mortgee.al_mobile.data.network.model.MessagingContactDto
import com.mortgee.al_mobile.data.network.model.MessagingContactsDto
import com.mortgee.al_mobile.data.repository.ConversationStartOutcome
import com.mortgee.al_mobile.data.repository.MessagingContactsRepository
import com.mortgee.al_mobile.data.repository.MessagingContactsResult
import com.mortgee.al_mobile.data.session.SessionAttempt
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionOwner
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.messaging.AuthorizedConversationSelection
import com.mortgee.al_mobile.ui.messaging.BorrowerConversationSelectionState
import com.mortgee.al_mobile.ui.messaging.BorrowerConversationSelectionViewModel
import com.mortgee.al_mobile.ui.messaging.ContactsStatus
import com.mortgee.al_mobile.ui.messaging.ConversationStartUiState
import com.mortgee.al_mobile.ui.messaging.ConversationStartViewModel
import com.mortgee.al_mobile.ui.messaging.MessagingContactsUiState
import com.mortgee.al_mobile.ui.messaging.MessagingContactsViewModel
import com.mortgee.al_mobile.ui.messaging.StartStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ContactsSelectionGateTest {
    private val dispatcher = StandardTestDispatcher()
    private val owner = SessionKey("borrower-a", 1L)
    private val otherAccount = SessionKey("borrower-b", 2L)
    private val nextGeneration = owner.copy(generation = 2L)
    private val applicationId = "application-001"
    private val broker = MessagingContactDto("b", "Broker", "broker", "BROKER")
    private val sessions = MutableStateFlow<SessionState>(
        SessionState.Authenticated(owner, owner.uid, "a@example.test", BackendRole.BORROWER),
    )

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun loaded() =
        MessagingContactsResult.Loaded(MessagingContactsDto(applicationId, listOf(broker)))

    private fun loadedStatus(
        statusOwner: SessionKey = owner,
        appIds: List<String> = listOf(applicationId),
    ) = ApplicationStatusUiState.Loaded(
        owner = statusOwner,
        rows = appIds.map { ApplicationStatusDto(applicationId = it, lifecycleStatus = "SUBMITTED") },
    )

    private fun metadata(conversationId: String) = ConversationMetadataDto(
        conversationId = conversationId,
        applicationId = applicationId,
        conversationType = ConversationType.BROKER.name,
        participantIds = listOf(owner.uid, "broker-1"),
        createdAt = "2026-01-01T00:00:00Z",
        updatedAt = "2026-01-01T00:00:00Z",
    )

    private class FakeSessionOwner(
        override val sessionState: MutableStateFlow<SessionState>,
    ) : SessionOwner {
        override suspend fun startSignInAttempt(): SessionAttempt? = null
        override suspend fun startRestoreAttempt(): SessionAttempt? = null
        override suspend fun commitSession(
            attempt: SessionAttempt,
            uid: String,
            email: String,
            role: BackendRole,
            displayName: String?,
            firstName: String?,
            lastName: String?,
            phoneNumber: String?,
            createdAt: String?,
            updatedAt: String?,
        ): Boolean = false
        override suspend fun invalidateSession(): Boolean = false
        override suspend fun signOut(): Boolean = false
        override suspend fun isAttemptCurrent(attempt: SessionAttempt): Boolean = false
        override suspend fun cancelAttempt(attempt: SessionAttempt) = Unit
    }

    @Test
    fun stalePriorCallbacksCannotCloseRetryOrMutateNewerSameIdentitySlot() = runTest(dispatcher) {
        val gate = ContactsSelectionGate()
        val calls = mutableListOf<Pair<SessionKey, String>>()
        val secondLoad = CompletableDeferred<MessagingContactsResult>()
        val retryLoad = CompletableDeferred<MessagingContactsResult>()
        var firstCancelled = false

        val vm = MessagingContactsViewModel(
            MessagingContactsRepository { key, id ->
                calls.add(key to id)
                when (calls.size) {
                    1 -> try {
                        awaitCancellation()
                    } finally {
                        firstCancelled = true
                    }
                    2 -> secondLoad.await()
                    else -> retryLoad.await()
                }
            },
            sessions,
        )

        val first = gate.open(owner, applicationId)
        assertTrue(gate.isCurrent(first))
        vm.open(first.owner, first.applicationId)
        runCurrent()
        assertEquals(listOf(owner to applicationId), calls)

        // Close first selection (cancels first load so same-key reopen can fetch).
        var vmCloseCount = 0
        assertTrue(
            gate.close(first) { key, id ->
                vmCloseCount++
                vm.close(key, id)
            },
        )
        runCurrent()
        assertTrue(firstCancelled)
        assertEquals(1, vmCloseCount)
        assertNull(gate.current)
        assertEquals(MessagingContactsUiState(status = ContactsStatus.Idle), vm.state.value)

        // Reopen SAME owner + applicationId -> must get a distinct reference token and fetch again.
        val second = gate.open(owner, applicationId)
        assertNotSame(first, second)
        assertNotSame(first.token, second.token)
        assertFalse(gate.isCurrent(first))
        assertTrue(gate.isCurrent(second))
        vm.open(second.owner, second.applicationId)
        runCurrent()
        assertEquals(listOf(owner to applicationId, owner to applicationId), calls)
        assertEquals(MessagingContactsUiState(owner, applicationId, ContactsStatus.Loading), vm.state.value)

        // Stale Close / Back / outside-dismiss / DisposableEffect disposal from first token cannot close or cancel second.
        assertFalse(
            gate.close(first) { key, id ->
                vmCloseCount++
                vm.close(key, id)
            },
        )
        runCurrent()
        assertEquals(1, vmCloseCount)
        assertSame(second, gate.current)
        assertEquals(MessagingContactsUiState(owner, applicationId, ContactsStatus.Loading), vm.state.value)

        // Second load fails transiently so retry is eligible on VM; stale first retry must still be blocked before VM.retry.
        secondLoad.complete(MessagingContactsResult.TransientFailure)
        runCurrent()
        assertTrue(vm.state.value.canRetry)

        var vmRetryCount = 0
        assertFalse(
            gate.retry(first, owner, isBorrower = true, statusOpenOwner = owner) { key, id ->
                vmRetryCount++
                vm.retry(key, id)
            },
        )
        runCurrent()
        assertEquals(0, vmRetryCount)
        assertEquals(2, calls.size)
        assertSame(second, gate.current)

        // Legitimate retry with current token succeeds.
        assertTrue(
            gate.retry(second, owner, isBorrower = true, statusOpenOwner = owner) { key, id ->
                vmRetryCount++
                vm.retry(key, id)
            },
        )
        runCurrent()
        assertEquals(1, vmRetryCount)
        assertEquals(3, calls.size)
        retryLoad.complete(loaded())
        runCurrent()
        assertEquals(ContactsStatus.Available(listOf(broker)), vm.state.value.status)
    }

    @Test
    fun legitimateCurrentCloseThenDisposeRunsVmCloseExactlyOnce() = runTest(dispatcher) {
        val gate = ContactsSelectionGate()
        var cancelled = false
        val vm = MessagingContactsViewModel(
            MessagingContactsRepository { _, _ ->
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            },
            sessions,
        )

        val selection = gate.open(owner, applicationId)
        vm.open(selection.owner, selection.applicationId)
        runCurrent()

        var closeCount = 0
        val onClose: (SessionKey, String) -> Unit = { key, id ->
            closeCount++
            vm.close(key, id)
        }

        // User taps Close / Back / outside-dismiss.
        assertTrue(gate.close(selection, onClose))
        // Duplicate Close or subsequent DisposableEffect onDispose must not call VM.close again.
        assertFalse(gate.close(selection, onClose))
        runCurrent()

        assertTrue(cancelled)
        assertEquals(1, closeCount)
        assertNull(gate.current)
        assertEquals(MessagingContactsUiState(status = ContactsStatus.Idle), vm.state.value)
    }

    @Test
    fun activeDisposalOnRouteLeaveReleasesOwnRequestOnce() = runTest(dispatcher) {
        val gate = ContactsSelectionGate()
        var cancelled = false
        val vm = MessagingContactsViewModel(
            MessagingContactsRepository { _, _ ->
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            },
            sessions,
        )

        val selection = gate.open(owner, applicationId)
        vm.open(selection.owner, selection.applicationId)
        runCurrent()

        var closeCount = 0
        assertTrue(
            gate.close(selection) { key, id ->
                closeCount++
                vm.close(key, id)
            },
        )
        runCurrent()

        assertTrue(cancelled)
        assertEquals(1, closeCount)
        assertNull(gate.current)
        assertEquals(MessagingContactsUiState(status = ContactsStatus.Idle), vm.state.value)
    }

    @Test
    fun mismatchedAccountRoleOrClosedStatusesInvalidatesActiveSelectionAndRetry() {
        val gate = ContactsSelectionGate()
        val selection = gate.open(owner, applicationId)

        assertSame(selection, gate.activeFor(owner, isBorrower = true, statusOpenOwner = owner))
        assertNull(gate.activeFor(otherAccount, isBorrower = true, statusOpenOwner = otherAccount))
        assertNull(gate.activeFor(nextGeneration, isBorrower = true, statusOpenOwner = nextGeneration))
        assertNull(gate.activeFor(owner, isBorrower = false, statusOpenOwner = owner))
        assertNull(gate.activeFor(owner, isBorrower = true, statusOpenOwner = null))

        var retryCount = 0
        assertFalse(
            gate.retry(selection, otherAccount, isBorrower = true, statusOpenOwner = otherAccount) { _, _ ->
                retryCount++
            },
        )
        assertFalse(
            gate.retry(selection, nextGeneration, isBorrower = true, statusOpenOwner = nextGeneration) { _, _ ->
                retryCount++
            },
        )
        assertFalse(
            gate.retry(selection, owner, isBorrower = false, statusOpenOwner = owner) { _, _ ->
                retryCount++
            },
        )
        assertFalse(
            gate.retry(selection, owner, isBorrower = true, statusOpenOwner = null) { _, _ ->
                retryCount++
            },
        )
        assertEquals(0, retryCount)

        // Active disposal on session switch still releases its own request once and clears slot.
        var closeCount = 0
        assertTrue(gate.close(selection) { _, _ -> closeCount++ })
        assertFalse(gate.close(selection) { _, _ -> closeCount++ })
        assertEquals(1, closeCount)
        assertNull(gate.current)
    }

    @Test
    fun immediateSynchronousConfirmedRetainsAttemptAndDeliversOnce() {
        val unconfined = UnconfinedTestDispatcher()
        Dispatchers.setMain(unconfined)
        runTest(unconfined) {
            val sessionOwner = FakeSessionOwner(sessions)
            val authenticated = sessions.value as SessionState.Authenticated
            val gate = ContactsSelectionGate()
            val bridge = ContactsConversationBridge()
            val selection = gate.open(owner, applicationId)
            val statusState = loadedStatus()

            val contactsVm = MessagingContactsViewModel(
                MessagingContactsRepository { _, _ -> loaded() },
                sessions,
            )
            contactsVm.open(owner, applicationId)

            var startCalls = 0
            val startVm = ConversationStartViewModel { _, _, _ ->
                startCalls++
                ConversationStartOutcome.Confirmed("conv-sync-1")
            }
            startVm.open(owner, applicationId)

            var metadataCalls = 0
            val selectionVm = BorrowerConversationSelectionViewModel(sessions) { _, id ->
                metadataCalls++
                Result.success(metadata(id))
            }

            assertTrue(
                bridge.startConversation(
                    selection = selection,
                    chosenType = ConversationType.BROKER,
                    gate = gate,
                    authenticatedState = authenticated,
                    sessionOwner = sessionOwner,
                    statusOpenOwner = owner,
                    statusState = statusState,
                    contactsState = contactsVm.state.value,
                    startViewModel = startVm,
                    selectionViewModel = selectionVm,
                ),
            )
            assertEquals(1, startCalls)
            assertTrue(startVm.state.value.status is StartStatus.Confirmed)

            // Duplicate start while Confirmed must not start again.
            assertFalse(
                bridge.startConversation(
                    selection = selection,
                    chosenType = ConversationType.BROKER,
                    gate = gate,
                    authenticatedState = authenticated,
                    sessionOwner = sessionOwner,
                    statusOpenOwner = owner,
                    statusState = statusState,
                    contactsState = contactsVm.state.value,
                    startViewModel = startVm,
                    selectionViewModel = selectionVm,
                ),
            )
            assertEquals(1, startCalls)

            // Retained attempt consumes the immediate Confirmed route exactly once.
            assertTrue(
                bridge.handleStartConfirmed(
                    selection = selection,
                    gate = gate,
                    authenticatedState = authenticated,
                    sessionOwner = sessionOwner,
                    statusOpenOwner = owner,
                    statusState = statusState,
                    contactsViewModel = contactsVm,
                    startViewModel = startVm,
                    selectionViewModel = selectionVm,
                ),
            )
            assertFalse(
                bridge.handleStartConfirmed(
                    selection = selection,
                    gate = gate,
                    authenticatedState = authenticated,
                    sessionOwner = sessionOwner,
                    statusOpenOwner = owner,
                    statusState = statusState,
                    contactsViewModel = contactsVm,
                    startViewModel = startVm,
                    selectionViewModel = selectionVm,
                ),
            )
            assertEquals(1, metadataCalls)

            val delivered = mutableListOf<AuthorizedConversationSelection>()
            assertTrue(
                bridge.handleAuthorized(
                    selection = selection,
                    gate = gate,
                    authenticatedState = authenticated,
                    sessionOwner = sessionOwner,
                    statusOpenOwner = owner,
                    statusState = statusState,
                    contactsState = contactsVm.state.value,
                    selectionViewModel = selectionVm,
                    onConversationAuthorized = delivered::add,
                ),
            )
            assertFalse(
                bridge.handleAuthorized(
                    selection = selection,
                    gate = gate,
                    authenticatedState = authenticated,
                    sessionOwner = sessionOwner,
                    statusOpenOwner = owner,
                    statusState = statusState,
                    contactsState = contactsVm.state.value,
                    selectionViewModel = selectionVm,
                    onConversationAuthorized = delivered::add,
                ),
            )
            assertFalse(
                bridge.startConversation(
                    selection = selection,
                    chosenType = ConversationType.BROKER,
                    gate = gate,
                    authenticatedState = authenticated,
                    sessionOwner = sessionOwner,
                    statusOpenOwner = owner,
                    statusState = statusState,
                    contactsState = contactsVm.state.value,
                    startViewModel = startVm,
                    selectionViewModel = selectionVm,
                ),
            )
            assertEquals(1, delivered.size)
            assertEquals("conv-sync-1", delivered.single().conversationId)
            assertTrue(bridge.isDeliveredFor(selection.token))
            assertEquals(1, startCalls)
        }
    }

    @Test
    fun deferredConfirmedRetainsAttemptAndDeliversOnce() = runTest(dispatcher) {
        val sessionOwner = FakeSessionOwner(sessions)
        val authenticated = sessions.value as SessionState.Authenticated
        val gate = ContactsSelectionGate()
        val bridge = ContactsConversationBridge()
        val selection = gate.open(owner, applicationId)
        val statusState = loadedStatus()

        val contactsVm = MessagingContactsViewModel(
            MessagingContactsRepository { _, _ -> loaded() },
            sessions,
        )
        contactsVm.open(owner, applicationId)
        runCurrent()

        val startDeferred = CompletableDeferred<ConversationStartOutcome>()
        var startCalls = 0
        val startVm = ConversationStartViewModel { _, _, _ ->
            startCalls++
            startDeferred.await()
        }
        startVm.open(owner, applicationId)

        val metadataDeferred = CompletableDeferred<Result<ConversationMetadataDto>>()
        var metadataCalls = 0
        val selectionVm = BorrowerConversationSelectionViewModel(sessions) { _, _ ->
            metadataCalls++
            metadataDeferred.await()
        }

        assertTrue(
            bridge.startConversation(
                selection = selection,
                chosenType = ConversationType.BROKER,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = statusState,
                contactsState = contactsVm.state.value,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        assertEquals(StartStatus.Starting, startVm.state.value.status)

        // Duplicate start while Starting is blocked.
        assertFalse(
            bridge.startConversation(
                selection = selection,
                chosenType = ConversationType.BROKER,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = statusState,
                contactsState = contactsVm.state.value,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        runCurrent()
        assertEquals(1, startCalls)

        startDeferred.complete(ConversationStartOutcome.Confirmed("conv-async-1"))
        runCurrent()
        assertTrue(startVm.state.value.status is StartStatus.Confirmed)

        // Duplicate start while Confirmed is blocked.
        assertFalse(
            bridge.startConversation(
                selection = selection,
                chosenType = ConversationType.BROKER,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = statusState,
                contactsState = contactsVm.state.value,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        assertEquals(1, startCalls)

        assertTrue(
            bridge.handleStartConfirmed(
                selection = selection,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = statusState,
                contactsViewModel = contactsVm,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        assertFalse(
            bridge.handleStartConfirmed(
                selection = selection,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = statusState,
                contactsViewModel = contactsVm,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        runCurrent()
        assertEquals(1, metadataCalls)

        metadataDeferred.complete(Result.success(metadata("conv-async-1")))
        runCurrent()

        val delivered = mutableListOf<AuthorizedConversationSelection>()
        assertTrue(
            bridge.handleAuthorized(
                selection = selection,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = statusState,
                contactsState = contactsVm.state.value,
                selectionViewModel = selectionVm,
                onConversationAuthorized = delivered::add,
            ),
        )
        assertFalse(
            bridge.handleAuthorized(
                selection = selection,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = statusState,
                contactsState = contactsVm.state.value,
                selectionViewModel = selectionVm,
                onConversationAuthorized = delivered::add,
            ),
        )
        assertEquals(1, delivered.size)
        assertEquals("conv-async-1", delivered.single().conversationId)
    }

    @Test
    fun removedApplicationRowOrLoadingStatusBlocksStartConsumeRetryAndAuthorized() = runTest(dispatcher) {
        val sessionOwner = FakeSessionOwner(sessions)
        val authenticated = sessions.value as SessionState.Authenticated
        val gate = ContactsSelectionGate()
        val bridge = ContactsConversationBridge()
        val selection = gate.open(owner, applicationId)
        val validStatus = loadedStatus()
        val loadingStatus = ApplicationStatusUiState.Loading(owner)
        val removedRowStatus = loadedStatus(appIds = listOf("other-app"))
        val wrongOwnerStatus = loadedStatus(statusOwner = otherAccount)

        val contactsVm = MessagingContactsViewModel(
            MessagingContactsRepository { _, _ -> loaded() },
            sessions,
        )
        contactsVm.open(owner, applicationId)
        runCurrent()

        var startCalls = 0
        val startVm = ConversationStartViewModel { _, _, _ ->
            startCalls++
            ConversationStartOutcome.Confirmed("conv-row-1")
        }
        startVm.open(owner, applicationId)

        var metadataCalls = 0
        val selectionVm = BorrowerConversationSelectionViewModel(sessions) { _, id ->
            metadataCalls++
            if (metadataCalls == 1) {
                Result.failure(RuntimeException("transient"))
            } else {
                Result.success(metadata(id))
            }
        }

        // Start blocked when status is Loading, missing the applicationId row, or wrong owner.
        for (invalidStatus in listOf(loadingStatus, removedRowStatus, wrongOwnerStatus)) {
            assertFalse(
                bridge.startConversation(
                    selection = selection,
                    chosenType = ConversationType.BROKER,
                    gate = gate,
                    authenticatedState = authenticated,
                    sessionOwner = sessionOwner,
                    statusOpenOwner = owner,
                    statusState = invalidStatus,
                    contactsState = contactsVm.state.value,
                    startViewModel = startVm,
                    selectionViewModel = selectionVm,
                ),
            )
        }
        runCurrent()
        assertEquals(0, startCalls)

        assertTrue(
            bridge.startConversation(
                selection = selection,
                chosenType = ConversationType.BROKER,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = validStatus,
                contactsState = contactsVm.state.value,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        runCurrent()
        assertEquals(1, startCalls)
        assertTrue(startVm.state.value.status is StartStatus.Confirmed)

        // Consume blocked when status is Loading or row removed.
        for (invalidStatus in listOf(loadingStatus, removedRowStatus)) {
            assertFalse(
                bridge.handleStartConfirmed(
                    selection = selection,
                    gate = gate,
                    authenticatedState = authenticated,
                    sessionOwner = sessionOwner,
                    statusOpenOwner = owner,
                    statusState = invalidStatus,
                    contactsViewModel = contactsVm,
                    startViewModel = startVm,
                    selectionViewModel = selectionVm,
                ),
            )
        }
        runCurrent()
        assertEquals(0, metadataCalls)
        assertTrue(startVm.state.value.status is StartStatus.Confirmed)

        assertTrue(
            bridge.handleStartConfirmed(
                selection = selection,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = validStatus,
                contactsViewModel = contactsVm,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        runCurrent()
        assertEquals(1, metadataCalls)
        assertEquals(BorrowerConversationSelectionState.Unconfirmed, selectionVm.state.value)

        // Retry blocked when status is Loading or row removed.
        for (invalidStatus in listOf(loadingStatus, removedRowStatus)) {
            assertFalse(
                bridge.retryVerification(
                    selection = selection,
                    gate = gate,
                    authenticatedState = authenticated,
                    sessionOwner = sessionOwner,
                    statusOpenOwner = owner,
                    statusState = invalidStatus,
                    contactsViewModel = contactsVm,
                    selectionViewModel = selectionVm,
                ),
            )
        }
        runCurrent()
        assertEquals(1, metadataCalls)

        assertTrue(
            bridge.retryVerification(
                selection = selection,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = validStatus,
                contactsViewModel = contactsVm,
                selectionViewModel = selectionVm,
            ),
        )
        runCurrent()
        assertEquals(2, metadataCalls)
        assertTrue(selectionVm.state.value is BorrowerConversationSelectionState.Authorized)

        // Authorized delivery blocked when status is Loading or row removed.
        val delivered = mutableListOf<AuthorizedConversationSelection>()
        for (invalidStatus in listOf(loadingStatus, removedRowStatus)) {
            assertFalse(
                bridge.handleAuthorized(
                    selection = selection,
                    gate = gate,
                    authenticatedState = authenticated,
                    sessionOwner = sessionOwner,
                    statusOpenOwner = owner,
                    statusState = invalidStatus,
                    contactsState = contactsVm.state.value,
                    selectionViewModel = selectionVm,
                    onConversationAuthorized = delivered::add,
                ),
            )
        }
        assertTrue(delivered.isEmpty())

        assertTrue(
            bridge.handleAuthorized(
                selection = selection,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = validStatus,
                contactsState = contactsVm.state.value,
                selectionViewModel = selectionVm,
                onConversationAuthorized = delivered::add,
            ),
        )
        assertEquals(1, delivered.size)
    }

    @Test
    fun staleOrReopenedSameAppTokenBlockedAcrossBridge() = runTest(dispatcher) {
        val sessionOwner = FakeSessionOwner(sessions)
        val authenticated = sessions.value as SessionState.Authenticated
        val gate = ContactsSelectionGate()
        val bridge = ContactsConversationBridge()
        val statusState = loadedStatus()

        val contactsVm = MessagingContactsViewModel(
            MessagingContactsRepository { _, _ -> loaded() },
            sessions,
        )
        var startCalls = 0
        val startVm = ConversationStartViewModel { _, _, _ ->
            startCalls++
            ConversationStartOutcome.Confirmed("conv-reopen-$startCalls")
        }
        var metadataCalls = 0
        val selectionVm = BorrowerConversationSelectionViewModel(sessions) { _, id ->
            metadataCalls++
            if (metadataCalls == 1) {
                Result.failure(RuntimeException("transient"))
            } else {
                Result.success(metadata(id))
            }
        }

        val first = gate.open(owner, applicationId)
        assertTrue(gate.close(first) { _, _ -> })
        val second = gate.open(owner, applicationId)
        assertNotSame(first.token, second.token)

        contactsVm.open(second.owner, second.applicationId)
        startVm.open(second.owner, second.applicationId)
        runCurrent()

        // Stale first token cannot start on the reopened same owner+applicationId slot.
        assertFalse(
            bridge.startConversation(
                selection = first,
                chosenType = ConversationType.BROKER,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = statusState,
                contactsState = contactsVm.state.value,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        assertEquals(0, startCalls)

        // Current second token starts and confirms.
        assertTrue(
            bridge.startConversation(
                selection = second,
                chosenType = ConversationType.BROKER,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = statusState,
                contactsState = contactsVm.state.value,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        runCurrent()
        assertEquals(1, startCalls)

        // Stale first token cannot consume second's confirmed route.
        assertFalse(
            bridge.handleStartConfirmed(
                selection = first,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = statusState,
                contactsViewModel = contactsVm,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        assertEquals(0, metadataCalls)

        assertTrue(
            bridge.handleStartConfirmed(
                selection = second,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = statusState,
                contactsViewModel = contactsVm,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        runCurrent()
        assertEquals(1, metadataCalls)
        assertEquals(BorrowerConversationSelectionState.Unconfirmed, selectionVm.state.value)

        // Stale first token cannot retry second's verification.
        assertFalse(
            bridge.retryVerification(
                selection = first,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = statusState,
                contactsViewModel = contactsVm,
                selectionViewModel = selectionVm,
            ),
        )
        assertEquals(1, metadataCalls)

        assertTrue(
            bridge.retryVerification(
                selection = second,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = statusState,
                contactsViewModel = contactsVm,
                selectionViewModel = selectionVm,
            ),
        )
        runCurrent()
        assertEquals(2, metadataCalls)

        // Stale first token cannot deliver second's authorized selection.
        val delivered = mutableListOf<AuthorizedConversationSelection>()
        assertFalse(
            bridge.handleAuthorized(
                selection = first,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = statusState,
                contactsState = contactsVm.state.value,
                selectionViewModel = selectionVm,
                onConversationAuthorized = delivered::add,
            ),
        )
        assertTrue(delivered.isEmpty())

        assertTrue(
            bridge.handleAuthorized(
                selection = second,
                gate = gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = statusState,
                contactsState = contactsVm.state.value,
                selectionViewModel = selectionVm,
                onConversationAuthorized = delivered::add,
            ),
        )
        assertEquals(1, delivered.size)
        assertEquals("conv-reopen-1", delivered.single().conversationId)
    }

    @Test
    fun configRemountPreservesRetainedSelectionTokenInFlightWorkAndTransientStatusReload() = runTest(dispatcher) {
        val sessionOwner = FakeSessionOwner(sessions)
        val authenticated = sessions.value as SessionState.Authenticated
        val lifecycleVm = BorrowerContactsLifecycleViewModel(sessions)
        val validStatus = loadedStatus()

        var contactsCalls = 0
        val contactsVm = MessagingContactsViewModel(
            MessagingContactsRepository { _, _ ->
                contactsCalls++
                loaded()
            },
            sessions,
        )

        val startDeferred = CompletableDeferred<ConversationStartOutcome>()
        var startCalls = 0
        val startVm = ConversationStartViewModel { _, _, _ ->
            startCalls++
            startDeferred.await()
        }

        val metadataDeferred = CompletableDeferred<Result<ConversationMetadataDto>>()
        var metadataCalls = 0
        val selectionVm = BorrowerConversationSelectionViewModel(sessions) { _, _ ->
            metadataCalls++
            metadataDeferred.await()
        }

        val selection = requireNotNull(lifecycleVm.openSelection(owner, applicationId))
        assertTrue(lifecycleVm.prepareSelection(selection, contactsVm, startVm, selectionVm))
        runCurrent()
        assertEquals(1, contactsCalls)
        assertEquals(ContactsStatus.Available(listOf(broker)), contactsVm.state.value.status)

        assertTrue(
            lifecycleVm.bridge.startConversation(
                selection = selection,
                chosenType = ConversationType.BROKER,
                gate = lifecycleVm.gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = validStatus,
                contactsState = contactsVm.state.value,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        runCurrent()
        assertEquals(1, startCalls)
        assertEquals(StartStatus.Starting, startVm.state.value.status)

        // Simulate same-owner configuration recreation while start is in-flight.
        lifecycleVm.syncHostScope(
            currentOwner = owner,
            isBorrower = true,
            isLoanFormOpen = false,
            statusOpenOwner = owner,
            statusState = validStatus,
            startViewModel = startVm,
            selectionViewModel = selectionVm,
        )
        assertFalse(lifecycleVm.prepareSelection(selection, contactsVm, startVm, selectionVm))
        runCurrent()
        assertSame(selection, lifecycleVm.gate.current)
        assertEquals(1, contactsCalls)
        assertEquals(1, startCalls)
        assertEquals(StartStatus.Starting, startVm.state.value.status)

        // Transient status reloads must not drop the retained selection or in-flight work.
        lifecycleVm.syncHostScope(
            currentOwner = owner,
            isBorrower = true,
            isLoanFormOpen = false,
            statusOpenOwner = owner,
            statusState = ApplicationStatusUiState.Loading(owner),
            startViewModel = startVm,
            selectionViewModel = selectionVm,
        )
        assertSame(selection, lifecycleVm.gate.current)
        lifecycleVm.syncHostScope(
            currentOwner = owner,
            isBorrower = true,
            isLoanFormOpen = false,
            statusOpenOwner = owner,
            statusState = ApplicationStatusUiState.Failed(owner),
            startViewModel = startVm,
            selectionViewModel = selectionVm,
        )
        assertSame(selection, lifecycleVm.gate.current)
        assertEquals(StartStatus.Starting, startVm.state.value.status)

        startDeferred.complete(ConversationStartOutcome.Confirmed("conv-remount-1"))
        runCurrent()
        assertTrue(startVm.state.value.status is StartStatus.Confirmed)

        assertTrue(
            lifecycleVm.bridge.handleStartConfirmed(
                selection = selection,
                gate = lifecycleVm.gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = validStatus,
                contactsViewModel = contactsVm,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        runCurrent()
        assertEquals(1, metadataCalls)
        assertEquals(BorrowerConversationSelectionState.Loading, selectionVm.state.value)

        // Second config remount while metadata verification is in-flight does not re-open or re-consume.
        assertFalse(lifecycleVm.prepareSelection(selection, contactsVm, startVm, selectionVm))
        assertFalse(
            lifecycleVm.bridge.handleStartConfirmed(
                selection = selection,
                gate = lifecycleVm.gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = validStatus,
                contactsViewModel = contactsVm,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        runCurrent()
        assertEquals(1, metadataCalls)
        assertEquals(BorrowerConversationSelectionState.Loading, selectionVm.state.value)

        metadataDeferred.complete(Result.success(metadata("conv-remount-1")))
        runCurrent()
        val delivered = mutableListOf<AuthorizedConversationSelection>()
        assertTrue(
            lifecycleVm.bridge.handleAuthorized(
                selection = selection,
                gate = lifecycleVm.gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = validStatus,
                contactsState = contactsVm.state.value,
                selectionViewModel = selectionVm,
                onConversationAuthorized = delivered::add,
            ),
        )
        assertEquals(1, delivered.size)
        assertEquals("conv-remount-1", delivered.single().conversationId)

        // Third config remount after delivery preserves guard and does not re-deliver.
        assertFalse(lifecycleVm.prepareSelection(selection, contactsVm, startVm, selectionVm))
        assertFalse(
            lifecycleVm.bridge.handleAuthorized(
                selection = selection,
                gate = lifecycleVm.gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = validStatus,
                contactsState = contactsVm.state.value,
                selectionViewModel = selectionVm,
                onConversationAuthorized = delivered::add,
            ),
        )
        assertEquals(1, delivered.size)
        assertTrue(lifecycleVm.bridge.isDeliveredFor(selection.token))

        // Known actual row removal invalidates the retained selection and clears attached state.
        lifecycleVm.syncHostScope(
            currentOwner = owner,
            isBorrower = true,
            isLoanFormOpen = false,
            statusOpenOwner = owner,
            statusState = loadedStatus(appIds = listOf("other-app")),
            startViewModel = startVm,
            selectionViewModel = selectionVm,
        )
        assertNull(lifecycleVm.gate.current)
        assertFalse(lifecycleVm.bridge.isDeliveredFor(selection.token))
        assertEquals(MessagingContactsUiState(status = ContactsStatus.Idle), contactsVm.state.value)
        assertEquals(ConversationStartUiState(), startVm.state.value)
        assertEquals(BorrowerConversationSelectionState.Idle, selectionVm.state.value)
    }

    @Test
    fun ownerLossAndSessionTransitionsWhileOffscreenClearRetainedStateOnce() = runTest(dispatcher) {
        val sessionOwner = FakeSessionOwner(sessions)
        val lifecycleVm = BorrowerContactsLifecycleViewModel(sessions)

        val contactsVm = MessagingContactsViewModel(
            MessagingContactsRepository { _, _ -> loaded() },
            sessions,
        )

        var startCancelled = false
        var startCall = 0
        val startVm = ConversationStartViewModel { _, _, _ ->
            startCall++
            if (startCall == 1) {
                try {
                    awaitCancellation()
                } finally {
                    startCancelled = true
                }
            } else {
                ConversationStartOutcome.Confirmed("conv-offscreen-$startCall")
            }
        }

        var metadataCancelled = false
        val selectionVm = BorrowerConversationSelectionViewModel(sessions) { _, _ ->
            try {
                awaitCancellation()
            } finally {
                metadataCancelled = true
            }
        }

        // 1) Sign-out while UI is unmounted cancels in-flight start and clears retained state once.
        val first = requireNotNull(lifecycleVm.openSelection(owner, applicationId))
        assertTrue(lifecycleVm.prepareSelection(first, contactsVm, startVm, selectionVm))
        runCurrent()
        assertTrue(
            lifecycleVm.bridge.startConversation(
                selection = first,
                chosenType = ConversationType.BROKER,
                gate = lifecycleVm.gate,
                authenticatedState = sessions.value as SessionState.Authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = loadedStatus(),
                contactsState = contactsVm.state.value,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        runCurrent()
        assertEquals(StartStatus.Starting, startVm.state.value.status)

        sessions.value = SessionState.SignedOut
        runCurrent()
        assertTrue(startCancelled)
        assertNull(lifecycleVm.gate.current)
        assertEquals(ConversationStartUiState(), startVm.state.value)
        assertEquals(BorrowerConversationSelectionState.Idle, selectionVm.state.value)
        assertNull(contactsVm.state.value.owner)
        assertFalse(lifecycleVm.closeSelection(first))

        // Further unauthenticated transitions remain no-ops.
        sessions.value = SessionState.Establishing("attempt-1")
        runCurrent()
        assertNull(lifecycleVm.gate.current)

        // 2) Account switch while offscreen cancels in-flight B1 metadata verification and clears state.
        sessions.value = SessionState.Authenticated(owner, owner.uid, "a@example.test", BackendRole.BORROWER)
        runCurrent()
        val second = requireNotNull(lifecycleVm.openSelection(owner, applicationId))
        assertTrue(lifecycleVm.prepareSelection(second, contactsVm, startVm, selectionVm))
        runCurrent()
        assertTrue(
            lifecycleVm.bridge.startConversation(
                selection = second,
                chosenType = ConversationType.BROKER,
                gate = lifecycleVm.gate,
                authenticatedState = sessions.value as SessionState.Authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = loadedStatus(),
                contactsState = contactsVm.state.value,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        runCurrent()
        assertTrue(
            lifecycleVm.bridge.handleStartConfirmed(
                selection = second,
                gate = lifecycleVm.gate,
                authenticatedState = sessions.value as SessionState.Authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = loadedStatus(),
                contactsViewModel = contactsVm,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        runCurrent()
        assertEquals(BorrowerConversationSelectionState.Loading, selectionVm.state.value)

        sessions.value = SessionState.Authenticated(otherAccount, otherAccount.uid, "b@example.test", BackendRole.BORROWER)
        runCurrent()
        assertTrue(metadataCancelled)
        assertNull(lifecycleVm.gate.current)
        assertEquals(ConversationStartUiState(), startVm.state.value)
        assertEquals(BorrowerConversationSelectionState.Idle, selectionVm.state.value)
        assertNull(contactsVm.state.value.owner)
        assertFalse(lifecycleVm.closeSelection(second))

        // 3) Generation bump while offscreen invalidates selection.
        val third = requireNotNull(lifecycleVm.openSelection(otherAccount, applicationId))
        assertTrue(lifecycleVm.prepareSelection(third, contactsVm, startVm, selectionVm))
        runCurrent()
        val bumpedOther = otherAccount.copy(generation = 3L)
        sessions.value = SessionState.Authenticated(bumpedOther, bumpedOther.uid, "b@example.test", BackendRole.BORROWER)
        runCurrent()
        assertNull(lifecycleVm.gate.current)
        assertEquals(ConversationStartUiState(), startVm.state.value)
        assertFalse(lifecycleVm.closeSelection(third))

        // 4) Non-borrower transition while offscreen invalidates selection.
        val fourth = requireNotNull(lifecycleVm.openSelection(bumpedOther, applicationId))
        assertTrue(lifecycleVm.prepareSelection(fourth, contactsVm, startVm, selectionVm))
        runCurrent()
        val brokerKey = bumpedOther.copy(generation = 4L)
        sessions.value = SessionState.Authenticated(brokerKey, brokerKey.uid, "b@example.test", BackendRole.BROKER)
        runCurrent()
        assertNull(lifecycleVm.gate.current)
        assertEquals(ConversationStartUiState(), startVm.state.value)
        assertFalse(lifecycleVm.closeSelection(fourth))
    }

    @Test
    fun explicitCloseRunsOnceAndStaleSameTargetCallbackCannotAffectReopenedSelection() = runTest(dispatcher) {
        val sessionOwner = FakeSessionOwner(sessions)
        val authenticated = sessions.value as SessionState.Authenticated
        val lifecycleVm = BorrowerContactsLifecycleViewModel(sessions)

        var contactsCalls = 0
        var firstCancelled = false
        val contactsVm = MessagingContactsViewModel(
            MessagingContactsRepository { _, _ ->
                contactsCalls++
                if (contactsCalls == 1) {
                    try {
                        awaitCancellation()
                    } finally {
                        firstCancelled = true
                    }
                } else {
                    loaded()
                }
            },
            sessions,
        )
        var startCalls = 0
        val startVm = ConversationStartViewModel { _, _, _ ->
            startCalls++
            ConversationStartOutcome.Confirmed("conv-stale-guard")
        }
        val selectionVm = BorrowerConversationSelectionViewModel(sessions) { _, id ->
            Result.success(metadata(id))
        }

        val first = requireNotNull(lifecycleVm.openSelection(owner, applicationId))
        assertTrue(lifecycleVm.prepareSelection(first, contactsVm, startVm, selectionVm))
        runCurrent()
        assertEquals(1, contactsCalls)

        // Explicit Back / Close runs cleanup exactly once.
        assertTrue(lifecycleVm.closeSelection(first))
        assertFalse(lifecycleVm.closeSelection(first))
        runCurrent()
        assertTrue(firstCancelled)
        assertNull(lifecycleVm.gate.current)
        assertEquals(MessagingContactsUiState(status = ContactsStatus.Idle), contactsVm.state.value)
        assertEquals(ConversationStartUiState(), startVm.state.value)

        // Reopen the exact same owner + applicationId.
        val second = requireNotNull(lifecycleVm.openSelection(owner, applicationId))
        assertNotSame(first.token, second.token)
        assertTrue(lifecycleVm.prepareSelection(second, contactsVm, startVm, selectionVm))
        runCurrent()
        assertEquals(2, contactsCalls)
        assertEquals(ContactsStatus.Available(listOf(broker)), contactsVm.state.value.status)

        // Stale callbacks from the closed first selection cannot close, re-prepare, retry, or start the reopened slot.
        assertFalse(lifecycleVm.closeSelection(first))
        assertFalse(lifecycleVm.prepareSelection(first, contactsVm, startVm, selectionVm))
        assertFalse(
            lifecycleVm.gate.retry(first, owner, isBorrower = true, statusOpenOwner = owner) { _, _ -> },
        )
        assertFalse(
            lifecycleVm.bridge.startConversation(
                selection = first,
                chosenType = ConversationType.BROKER,
                gate = lifecycleVm.gate,
                authenticatedState = authenticated,
                sessionOwner = sessionOwner,
                statusOpenOwner = owner,
                statusState = loadedStatus(),
                contactsState = contactsVm.state.value,
                startViewModel = startVm,
                selectionViewModel = selectionVm,
            ),
        )
        assertEquals(0, startCalls)
        assertSame(second, lifecycleVm.gate.current)
        assertEquals(owner, contactsVm.state.value.owner)
        assertEquals(applicationId, contactsVm.state.value.applicationId)
        assertEquals(owner, startVm.state.value.key)
        assertEquals(applicationId, startVm.state.value.appId)
    }
}
